/*
 *  Copyright (c) 2025 Sergey Komlach aka Salat-Cx65; Original project https://github.com/Salat-Cx65/AdvancedBiometricPromptCompat
 *  All rights reserved.
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */
package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.os.SystemClock
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.util.Base64
import android.util.Pair
import dev.skomlach.common.storage.editProtected
import dev.skomlach.common.storage.runProtectedStorageMaintenance
import dev.skomlach.biometric.compat.custom.SoftwareBiometricEnrollmentVisibility
import dev.skomlach.common.storage.ProtectedStorageUnavailableException
import dev.skomlach.biometric.custom.face.tf.BuildConfig
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.logging.LogCat
import dev.skomlach.common.misc.HexUtils
import dev.skomlach.common.storage.SharedPreferenceProvider.getProtectedPreferences
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt

internal class FaceTemplateCapacityException : IllegalStateException("Face template limit reached")

private const val INTEL_GPU_EMBEDDING_TOLERANCE = 0.0001f

internal fun intelMatchNeedsCpu(
    distance: Float,
    nextDistance: Float,
    maximumDistance: Float,
    mismatchGrace: Float
): Boolean =
    abs(distance - maximumDistance) <= INTEL_GPU_EMBEDDING_TOLERANCE ||
        abs(distance - (maximumDistance + mismatchGrace)) <= INTEL_GPU_EMBEDDING_TOLERANCE ||
        nextDistance - distance <= 2 * INTEL_GPU_EMBEDDING_TOLERANCE

internal fun faceEmbeddingDistance(first: FloatArray, second: FloatArray): Float {
    var squared = 0f
    for (i in first.indices) {
        val delta = first[i] - second[i]
        squared += delta * delta
    }
    return sqrt(squared.toDouble()).toFloat()
}

class TFLiteObjectDetectionAPIModel private constructor(
    private val embeddingSpace: FaceEmbeddingSpace,
    private val maximumDistance: Float = 0f,
    private val mismatchGrace: Float = 0f
) : SimilarityClassifier {
    private constructor() : this(FaceEmbeddingSpace.LEGACY)

    companion object {
        internal const val STORAGE_NAME = "tf_storage_v2"
        internal const val INTEL_STORAGE_NAME = "tf_storage_intel_0095_v1"
        internal const val INTEL_INPUT_SIZE = INTEL_FACE_ALIGNMENT_SIZE
        internal const val INTEL_MODEL_ASSET = "tf_bio/intel0095_float32.tflite"
        private const val INTEL_MODEL_SHA256 = "0dd1addf3b165e61b1f1a1a957eeeaf1b9ce0c33472d48faa52b92a4fc9a83a0"
        private const val MODEL_INIT_TIMEOUT_MS = 3_000L
        private const val MAX_REGISTERED_TEMPLATES = 32
        private const val MAX_DEBUG_CROP_BASE64_CHARS = 512 * 1024
        private const val MAX_TEMPLATE_NAME_LENGTH = 80
        private const val PENDING_LEGACY_CLEANUP = "legacy_cleanup_ids"
        private val templateStorageLock = Any()

        internal fun hasLegacyStoredTemplates(): Boolean =
            hasLegacyFaceEnrollmentState(getProtectedPreferences(STORAGE_NAME)
                .getString(REGISTERED_TEMPLATES_PREF_KEY, null))

        internal fun deleteStoredTemplates(name: String?) = deleteStoredTemplates(name, FaceEmbeddingSpace.LEGACY)

        internal fun deleteIntelStoredTemplates(name: String?) = deleteStoredTemplates(name, FaceEmbeddingSpace.INTEL)

        /** Called after setup publishes its exact IDs, and on later snapshots after an interruption. */
        internal fun hasPendingLegacyCleanup(): Boolean =
            getProtectedPreferences(INTEL_STORAGE_NAME).contains(PENDING_LEGACY_CLEANUP)

        internal fun retireLegacyTemplates() {
            runProtectedStorageMaintenance({ LogCat.logError("FaceTF", "Legacy template cleanup deferred") }) {
                synchronized(templateStorageLock) {
                    val intel = getProtectedPreferences(INTEL_STORAGE_NAME)
                    val pending = intel.getStringSet(PENDING_LEGACY_CLEANUP, null) ?: return@synchronized
                    val ids = try {
                        readIntelFaceEnrollmentIds(intel.getString(REGISTERED_TEMPLATES_PREF_KEY, null))
                    } catch (_: Exception) {
                        // An incomplete or unreadable replacement never authorizes deletion.
                        return@synchronized
                    }
                    if (pending.none { it in ids && SoftwareBiometricEnrollmentVisibility.isVisible(it) }) {
                        return@synchronized
                    }
                    // Remove templates first. Interruption leaves an idempotent cleanup to retry.
                    deleteStoredTemplates(null, FaceEmbeddingSpace.LEGACY, templatesOnly = true)
                    intel.editProtected { remove(PENDING_LEGACY_CLEANUP) }
                }
            }
        }

        private fun deleteStoredTemplates(name: String?, space: FaceEmbeddingSpace, templatesOnly: Boolean = false) {
            synchronized(templateStorageLock) {
                val prefs = getProtectedPreferences(space.storageName)
                val cleanLegacyDebugCrops = space == FaceEmbeddingSpace.LEGACY && BuildConfig.DEBUG
                val templates = if (name == null && !cleanLegacyDebugCrops) JSONObject() else {
                    val stored = prefs.getString(REGISTERED_TEMPLATES_PREF_KEY, null)
                    if (name == null) runCatching { JSONObject(stored ?: "{}") }.getOrDefault(JSONObject())
                    else parseFaceTemplates(stored)
                }
                val removed = if (name == null) {
                    prefs.editProtected {
                        if (space == FaceEmbeddingSpace.LEGACY && !templatesOnly) clear()
                        else {
                            remove(REGISTERED_TEMPLATES_PREF_KEY)
                            if (space == FaceEmbeddingSpace.INTEL) remove(PENDING_LEGACY_CLEANUP)
                        }
                    }
                    templates.keys().asSequence().mapNotNull(templates::optJSONObject).toList()
                } else {
                    val entry = templates.remove(name) as? JSONObject
                    val pending = if (space == FaceEmbeddingSpace.INTEL)
                        prefs.getStringSet(PENDING_LEGACY_CLEANUP, null) else null
                    prefs.editProtected {
                        putString(REGISTERED_TEMPLATES_PREF_KEY, templates.toString())
                        if (pending != null && name in pending) {
                            if (pending.size == 1) remove(PENDING_LEGACY_CLEANUP)
                            else putStringSet(PENDING_LEGACY_CLEANUP, pending - name)
                        }
                    }
                    listOfNotNull(entry)
                }
                if (cleanLegacyDebugCrops) removed.forEach { rec ->
                    val title = rec.optString("title")
                    val id = rec.optString("id")
                    if (title.isNotBlank() && id.isNotBlank()) {
                        ImageUtils.deleteBitmap(AndroidContext.appContext, "$title-$id.png")
                    }
                }
            }
        }

        @Throws(IOException::class)
        private fun loadModelFile(assets: AssetManager, modelFilename: String): MappedByteBuffer {
            assets.openFd(modelFilename).use { fileDescriptor ->
                FileInputStream(fileDescriptor.fileDescriptor).use { inputStream ->
                    val fileChannel = inputStream.channel
                    val startOffset = fileDescriptor.startOffset
                    val declaredLength = fileDescriptor.declaredLength
                    return fileChannel.map(
                        FileChannel.MapMode.READ_ONLY,
                        startOffset,
                        declaredLength
                    )
                }
            }
        }

        @Throws(IOException::class)
        fun create(
            assetManager: AssetManager,
            modelFilename: String,
            inputSize: Int,
            isQuantized: Boolean,
            options: Interpreter.Options?
        ): SimilarityClassifier = createModel(assetManager, modelFilename, inputSize, isQuantized,
            FaceEmbeddingSpace.LEGACY) { model ->
            FaceTfRuntime(openCpu = { openCpu(model, options, FaceEmbeddingSpace.LEGACY) })
        }

        internal fun createIntelManaged(
            assetManager: AssetManager,
            cacheDir: File,
            selection: TfBackendSelection,
            cpuThreads: Int?,
            maximumDistance: Float,
            mismatchGrace: Float
        ): TFLiteObjectDetectionAPIModel = createModel(assetManager, INTEL_MODEL_ASSET, INTEL_INPUT_SIZE, false,
            FaceEmbeddingSpace.INTEL, maximumDistance, mismatchGrace) { model ->
            val digest = MessageDigest.getInstance("SHA-256").apply { update(model.asReadOnlyBuffer()) }
            check(HexUtils.bytesToHex(digest.digest()).equals(INTEL_MODEL_SHA256, ignoreCase = true)) {
                "Unexpected Intel face embedding model"
            }
            val threads = TfLiteBackendHelper.cpuThreadCount(selection, cpuThreads)
            val openCpu = {
                openCpu(model, Interpreter.Options().setNumThreads(threads), FaceEmbeddingSpace.INTEL)
            }
            FaceTfRuntime(
                openCpu = openCpu,
                gpuWorker = FaceTfRecognitionGpu,
                openGpu = if (selection.backend == TfBackend.GPU) {
                    { openVerifiedGpu(assetManager, cacheDir, model, openCpu) }
                } else null,
                onGpuFailure = { LogCat.logException(it) }
            )
        }

        private fun createModel(
            assetManager: AssetManager,
            modelFilename: String,
            inputSize: Int,
            isQuantized: Boolean,
            embeddingSpace: FaceEmbeddingSpace,
            maximumDistance: Float = 0f,
            mismatchGrace: Float = 0f,
            open: (MappedByteBuffer) -> FaceTfRuntime<EmbeddingModel>
        ): TFLiteObjectDetectionAPIModel {
            val model = TFLiteObjectDetectionAPIModel(embeddingSpace, maximumDistance, mismatchGrace)
            model.inputSize = inputSize
            model.isModelQuantized = isQuantized
            val numBytesPerChannel = if (isQuantized) 1 else 4
            model.imgData =
                ByteBuffer.allocateDirect(inputSize * inputSize * 3 * numBytesPerChannel)
            model.imgData.order(ByteOrder.nativeOrder())
            model.intValues = IntArray(inputSize * inputSize)
            model.embeddings = Array(1) { FloatArray(embeddingSpace.dimensions) }
            model.startModelInitialization { open(loadModelFile(assetManager, modelFilename)) }
            return model
        }

        private fun openCpu(
            model: ByteBuffer,
            options: Interpreter.Options?,
            space: FaceEmbeddingSpace
        ): EmbeddingModel {
            val buffer = model.asReadOnlyBuffer().order(ByteOrder.nativeOrder())
            val interpreter = Interpreter(buffer, options)
            try {
                if (space == FaceEmbeddingSpace.INTEL) {
                    check(interpreter.inputTensorCount == 1 && interpreter.outputTensorCount == 1) {
                        "Unexpected number of Intel FaceTF tensors"
                    }
                    val input = interpreter.getInputTensor(0)
                    val output = interpreter.getOutputTensor(0)
                    check(input.dataType() == DataType.FLOAT32 && output.dataType() == DataType.FLOAT32 &&
                        input.shape().contentEquals(intArrayOf(1, INTEL_INPUT_SIZE, INTEL_INPUT_SIZE, 3)) &&
                        output.shape().contentEquals(intArrayOf(1, space.dimensions))) {
                        "Unexpected Intel FaceTF tensor type or shape"
                    }
                }
            } catch (failure: Throwable) {
                runCatching { interpreter.close() }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            }
            return object : EmbeddingModel {
                override fun infer(input: ByteBuffer, output: Array<FloatArray>): Boolean {
                    input.rewind()
                    output[0].fill(0f)
                    interpreter.run(input, output)
                    return space == FaceEmbeddingSpace.LEGACY || space.prepareEmbedding(output[0])
                }

                override fun close() = interpreter.close()
            }
        }

        private fun openVerifiedGpu(
            assets: AssetManager,
            cacheDir: File,
            model: ByteBuffer,
            openCpu: () -> EmbeddingModel
        ): EmbeddingModel {
            val space = FaceEmbeddingSpace.INTEL
            val compiled = IntelFaceGpuModel.open(assets, cacheDir, model)
            val gpu = object : EmbeddingModel {
                private val values = FloatArray(INTEL_INPUT_SIZE * INTEL_INPUT_SIZE * 3)

                override fun infer(input: ByteBuffer, output: Array<FloatArray>): Boolean =
                    withFaceGpuBuffers(input, values, compiled::infer) { embedding ->
                        check(space.prepareEmbedding(embedding)) { "Invalid Intel GPU embedding" }
                        embedding.copyInto(output[0])
                        true
                    }

                override fun close() = compiled.close()
            }
            try {
                val inputCount = INTEL_INPUT_SIZE * INTEL_INPUT_SIZE * 3
                val input = ByteBuffer.allocateDirect(inputCount * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
                val reference = Array(1) { FloatArray(space.dimensions) }
                val candidate = Array(1) { FloatArray(space.dimensions) }
                openCpu().use { cpu ->
                    for (seed in 0..1) {
                        input.clear()
                        repeat(inputCount) { index ->
                            val channel = (index * (41 + seed * 12) + index / 127 + seed * 79) and 255
                            input.putFloat(space.normalizeChannel(channel))
                        }
                        check(cpu.infer(input, reference))
                        gpu.infer(input, candidate)
                        check(faceEmbeddingDistance(reference[0], candidate[0]) <= INTEL_GPU_EMBEDDING_TOLERANCE) {
                            "Intel GPU embedding differs from CPU"
                        }
                    }
                }
                return gpu
            } catch (failure: Throwable) {
                runCatching { gpu.close() }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            }
        }
    }

    private interface EmbeddingModel : AutoCloseable {
        fun infer(input: ByteBuffer, output: Array<FloatArray>): Boolean
    }

    private val templateCache = FaceTemplateCache(
        { getProtectedPreferences(embeddingSpace.storageName).getString(REGISTERED_TEMPLATES_PREF_KEY, null) },
        ::decodeTemplates
    )
    private val registered: HashMap<String?, SimilarityClassifier.Recognition?>
        get() = templateCache.snapshot()

    private fun decodeTemplates(jsonString: String?): HashMap<String?, SimilarityClassifier.Recognition?> {
        val map = HashMap<String?, SimilarityClassifier.Recognition?>()
        try {
            val jsonObjectRoot = parseFaceTemplates(jsonString)
            val keys = jsonObjectRoot.keys()
            while (keys.hasNext() && map.size < MAX_REGISTERED_TEMPLATES) {
                val name = keys.next()
                try {
                    if (embeddingSpace == FaceEmbeddingSpace.INTEL) require(name.isNotBlank())
                    val jsonObject = jsonObjectRoot.getJSONObject(name)
                    val recognition = json2recognition(jsonObject)
                    map[name] = recognition
                } catch (_: Exception) {
                    if (embeddingSpace == FaceEmbeddingSpace.INTEL) {
                        throw ProtectedStorageUnavailableException("Invalid Intel face profile")
                    }
                    LogCat.logError("FaceTF", "Unreadable legacy template")
                }
            }
        } catch (error: ProtectedStorageUnavailableException) {
            throw error
        } catch (_: JSONException) {
            throw ProtectedStorageUnavailableException("Invalid face profile storage")
        }
        LogCat.log(javaClass.simpleName, "registered: size ${map.size}")
        return map
    }

    private var isModelQuantized = false
    private var inputSize = 0
    private var intValues: IntArray = IntArray(0)
    private var embeddings: Array<FloatArray> = emptyArray()
    private var imgData: ByteBuffer = ByteBuffer.allocate(0)
    @Volatile private var tfLite: FaceTfRuntime<EmbeddingModel>? = null
    private val interpreterLock = Any()
    private var closed = false
    private val initLatch = CountDownLatch(1)

    @Volatile
    private var initializationError: Throwable? = null

    private fun startModelInitialization(open: () -> FaceTfRuntime<EmbeddingModel>) {
        FaceTfInference.execute {
            try {
                synchronized(interpreterLock) { if (closed) return@execute }
                val interpreter = open()
                synchronized(interpreterLock) {
                    if (closed) interpreter.close() else tfLite = interpreter
                }
            } catch (t: Throwable) {
                initializationError = t
                LogCat.logException(t)
            } finally {
                initLatch.countDown()
            }
        }
    }

    fun waitUntilReady(timeoutMs: Long = MODEL_INIT_TIMEOUT_MS): Boolean {
        return try {
            initLatch.await(timeoutMs, TimeUnit.MILLISECONDS) &&
                    tfLite != null &&
                    initializationError == null
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    internal fun activeBackend(): TfBackend? = tfLite?.backend

    @Throws(JSONException::class)
    private fun json2recognition(jsonObject: JSONObject): SimilarityClassifier.Recognition {
        if (embeddingSpace == FaceEmbeddingSpace.INTEL) requireIntelFaceProfileMetadata(jsonObject)
        val id = jsonObject.getString("id")
        val title = jsonObject.getString("title")
        val distance = jsonObject.getDouble("distance").toFloat()
        val rect = jsonObject.getJSONObject("location")

        val location = RectF(
            rect.getDouble("left").toFloat(),
            rect.getDouble("top").toFloat(),
            rect.getDouble("right").toFloat(),
            rect.getDouble("bottom").toFloat()
        )

        val recognition = SimilarityClassifier.Recognition(id, title, distance, location)
        recognition.extra = embeddingSpace.readEmbeddings(jsonObject)
        if (embeddingSpace == FaceEmbeddingSpace.LEGACY && jsonObject.has("crop")) {
            val base64Bitmap = jsonObject.getString("crop")
            if (base64Bitmap.length > MAX_DEBUG_CROP_BASE64_CHARS) {
                throw JSONException("Debug crop is too large")
            }
            val bytes = Base64.decode(base64Bitmap, Base64.DEFAULT)
            recognition.crop = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
        return recognition
    }

    @Throws(JSONException::class)
    private fun recognition2json(rec: SimilarityClassifier.Recognition): JSONObject {
        val jsonObject = JSONObject()
        jsonObject.put("id", rec.id)
        val rect = JSONObject()
        rect.put("top", rec.getLocation().top.toDouble())
        rect.put("left", rec.getLocation().left.toDouble())
        rect.put("bottom", rec.getLocation().bottom.toDouble())
        rect.put("right", rec.getLocation().right.toDouble())
        jsonObject.put("location", rect)
        jsonObject.put("distance", rec.distance?.toDouble())
        val rawExtra = rec.extra as? Array<FloatArray>
        val extra = if (embeddingSpace == FaceEmbeddingSpace.INTEL) {
            require(rawExtra != null && rawExtra.isNotEmpty() && rawExtra.size <= MAX_FACE_EMBEDDING_ARRAYS) {
                "An Intel FaceTF enrollment requires valid embeddings"
            }
            jsonObject.put(FACE_EMBEDDING_MODEL_KEY, embeddingSpace.modelId)
            Array(rawExtra.size) { index ->
                rawExtra[index].copyOf().also {
                    require(embeddingSpace.prepareEmbedding(it)) { "Invalid Intel FaceTF enrollment embedding" }
                }
            }
        } else rawExtra
        if (extra != null) {
            val topArray = JSONArray()
            for (i in extra.indices) {
                val innerArray = JSONArray()
                for (j in extra[i].indices) {
                    innerArray.put(extra[i][j].toDouble())
                }
                topArray.put(innerArray)
            }
            jsonObject.put("extra", topArray)
        }
        jsonObject.put("title", rec.title)
        if (embeddingSpace == FaceEmbeddingSpace.INTEL) requireIntelFaceProfileMetadata(jsonObject)

        if (embeddingSpace == FaceEmbeddingSpace.LEGACY && BuildConfig.DEBUG) rec.crop?.let { crop ->
            val byteArrayOutputStream = ByteArrayOutputStream()
            crop.compress(Bitmap.CompressFormat.PNG, 100, byteArrayOutputStream)
            jsonObject.put(
                "crop",
                Base64.encodeToString(byteArrayOutputStream.toByteArray(), Base64.DEFAULT)
            )
        }
        return jsonObject
    }

    @Synchronized override fun registeredCount(): Int = registered.size
    @Synchronized override fun hasRegistered(): Boolean = getEnrolls().isNotEmpty()
    @Synchronized override fun getEnrolls(): Set<String> = registered.keys.filterNotNull()
        .filterTo(LinkedHashSet(), SoftwareBiometricEnrollmentVisibility::isVisible)

    @Synchronized override fun delete(name: String?) {
        deleteStoredTemplates(name, embeddingSpace)
    }

    @Synchronized override fun register(name: String, rec: SimilarityClassifier.Recognition) {
        check(saveTemplate(name, rec, replaceExisting = name.isNotBlank()))
    }

    @Synchronized internal fun registerNew(name: String, rec: SimilarityClassifier.Recognition): Boolean =
        saveTemplate(name, rec, replaceExisting = false)

    private fun saveTemplate(
        name: String,
        rec: SimilarityClassifier.Recognition,
        replaceExisting: Boolean
    ): Boolean {
        synchronized(templateStorageLock) {
            val safeName = sanitizeName(name)
            val sharedPreferences = getProtectedPreferences(embeddingSpace.storageName)
            val jsonString = sharedPreferences.getString(REGISTERED_TEMPLATES_PREF_KEY, null)
            val jsonObjectRoot = parseFaceTemplates(jsonString)
            if (!replaceExisting && jsonObjectRoot.has(safeName)) return false
            val size = jsonObjectRoot.length()
            val canRegister = when {
                size < MAX_REGISTERED_TEMPLATES -> true
                size == MAX_REGISTERED_TEMPLATES -> jsonObjectRoot.has(safeName)
                // Preserve older excess records for explicit deletion. Only an already
                // recognized ID can be replaced while the stored set remains over capacity.
                else -> safeName in registered
            }
            if (!canRegister) throw FaceTemplateCapacityException()
            jsonObjectRoot.put(safeName, recognition2json(rec))
            // Only a staged setup has a subsequent publication event. A raw model write
            // or an update of a previously published ID cannot authorize a migration.
            val retireLegacy = embeddingSpace == FaceEmbeddingSpace.INTEL &&
                !SoftwareBiometricEnrollmentVisibility.isVisible(safeName) && try {
                    getProtectedPreferences(STORAGE_NAME).contains(REGISTERED_TEMPLATES_PREF_KEY)
                } catch (_: ProtectedStorageUnavailableException) {
                    true // Retry cleanup after the old store becomes readable.
                }
            sharedPreferences.editProtected {
                putString(REGISTERED_TEMPLATES_PREF_KEY, jsonObjectRoot.toString())
                if (retireLegacy) {
                    putStringSet(PENDING_LEGACY_CLEANUP,
                        sharedPreferences.getStringSet(PENDING_LEGACY_CLEANUP, null).orEmpty() + safeName)
                }
            }
            return true
        }
    }

    private fun sanitizeName(name: String): String {
        return name
            .trim()
            .replace(Regex("[^A-Za-z0-9_.-]"), "_")
            .take(MAX_TEMPLATE_NAME_LENGTH)
            .ifBlank(::newFaceEnrollmentId)
    }

    private data class FaceMatch(val id: String, val distance: Float, val nextDistance: Float)

    private fun findNearest(
        emb: FloatArray,
        templates: Map<String?, SimilarityClassifier.Recognition?>
    ): FaceMatch? {
        var nearestId: String? = null
        var nearestDistance = Float.POSITIVE_INFINITY
        var nextDistance = Float.POSITIVE_INFINITY
        for ((name, recognition) in templates) {
            val knownEmb = (recognition?.extra as? Array<FloatArray>)?.firstOrNull()
            if (knownEmb != null && name != null && SoftwareBiometricEnrollmentVisibility.isVisible(name)) {
                val distance = faceEmbeddingDistance(emb, knownEmb)
                if (nearestId == null || distance < nearestDistance ||
                    (embeddingSpace == FaceEmbeddingSpace.INTEL && distance == nearestDistance && name < nearestId)) {
                    nextDistance = nearestDistance
                    nearestId = name
                    nearestDistance = distance
                } else {
                    nextDistance = minOf(nextDistance, distance)
                }
            }
        }
        return nearestId?.let { FaceMatch(it, nearestDistance, nextDistance) }
    }

    override fun recognizeImage(
        bitmap: Bitmap,
        storeExtra: Boolean
    ): MutableList<SimilarityClassifier.Recognition> = recognizeFrame(bitmap, storeExtra, null)

    @JvmSynthetic
    @Synchronized internal fun recognizeFrame(
        bitmap: Bitmap,
        storeExtra: Boolean,
        timing: FaceTfFrameTiming?
    ): MutableList<SimilarityClassifier.Recognition> {
        val started = if (timing != null) SystemClock.elapsedRealtimeNanos() else 0L
        if (bitmap.width != inputSize || bitmap.height != inputSize) {
            return mutableListOf()
        }
        bitmap.getPixels(
            intValues,
            0,
            bitmap.width,
            0,
            0,
            bitmap.width,
            bitmap.height
        )

        imgData.rewind()
        for (i in 0 until inputSize) {
            for (j in 0 until inputSize) {
                val pixelValue = intValues[i * inputSize + j]
                if (isModelQuantized) {
                    imgData.put(((pixelValue shr 16) and 0xFF).toByte())
                    imgData.put(((pixelValue shr 8) and 0xFF).toByte())
                    imgData.put((pixelValue and 0xFF).toByte())
                } else {
                    imgData.putFloat(embeddingSpace.normalizeChannel((pixelValue shr 16) and 0xFF))
                    imgData.putFloat(embeddingSpace.normalizeChannel((pixelValue shr 8) and 0xFF))
                    imgData.putFloat(embeddingSpace.normalizeChannel(pixelValue and 0xFF))
                }
            }
        }

        if (!waitUntilReady()) {
            LogCat.logError(javaClass.simpleName, "Interpreter is not ready")
            return mutableListOf()
        }
        val runtime = tfLite ?: run {
            LogCat.logError(javaClass.simpleName, "Interpreter is not initialized")
            return mutableListOf<SimilarityClassifier.Recognition>()
        }
        val infer = { model: EmbeddingModel -> model.infer(imgData, embeddings) }
        val inference = FaceTfInference.call {
            if (storeExtra || timing?.backend == TfBackend.CPU) FaceTfResult(runtime.runCpu(infer), TfBackend.CPU)
            else runtime.evaluate(infer)
        }
        if (!inference.value) return mutableListOf()

        var distance = Float.MAX_VALUE
        var recognitionId = "unknown"
        var label: String? = "face"

        // Enrollment checks continuity against its first frame. Avoid decrypting and
        // matching every prior Intel profile on every enrollment frame.
        val templates = if (storeExtra && embeddingSpace == FaceEmbeddingSpace.INTEL) emptyMap() else registered
        var nearest = findNearest(embeddings[0], templates)
        if (inference.backend == TfBackend.GPU && nearest != null &&
            intelMatchNeedsCpu(nearest.distance, nearest.nextDistance, maximumDistance, mismatchGrace)) {
            if (!FaceTfInference.call { runtime.runCpu(infer) }) return mutableListOf()
            nearest = findNearest(embeddings[0], templates)
        } else if (!storeExtra) {
            timing?.recognition(inference.backend, SystemClock.elapsedRealtimeNanos() - started)
        }
        if (nearest != null) {
            recognitionId = nearest.id
            label = nearest.id
            distance = nearest.distance
            LogCat.log(javaClass.simpleName, "nearest match found")
        }

        val recognitions = ArrayList<SimilarityClassifier.Recognition>(1)
        val rec = SimilarityClassifier.Recognition(recognitionId, label, distance, RectF())
        if (storeExtra) {
            rec.extra = embeddings.map { it.copyOf() }.toTypedArray()
        }
        recognitions.add(rec)
        return recognitions
    }

    @Synchronized internal fun clearCaptureData() {
        clearFaceInput(intValues, imgData)
        embeddings.forEach { it.fill(0f) }
        templateCache.clear()?.values?.forEach { recognition ->
            (recognition?.extra as? Array<*>)?.forEach { (it as? FloatArray)?.fill(0f) }
        }
    }

    @Synchronized fun close() {
        val interpreter = synchronized(interpreterLock) {
            closed = true
            tfLite.also { tfLite = null }
        }
        try {
            if (interpreter != null) FaceTfInference.call { interpreter.close() }
        } catch (t: Throwable) {
            LogCat.logException(t)
        } finally {
            clearCaptureData()
        }
    }
}
