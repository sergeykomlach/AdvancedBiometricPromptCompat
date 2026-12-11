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
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.util.Base64
import android.util.Pair
import dev.skomlach.common.storage.editProtected
import dev.skomlach.biometric.compat.custom.SoftwareBiometricEnrollmentVisibility
import dev.skomlach.common.storage.ProtectedStorageUnavailableException
import dev.skomlach.biometric.custom.face.tf.BuildConfig
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.logging.LogCat
import dev.skomlach.common.storage.SharedPreferenceProvider.getProtectedPreferences
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

internal class FaceTemplateCapacityException : IllegalStateException("Face template limit reached")

class TFLiteObjectDetectionAPIModel private constructor() : SimilarityClassifier {
    companion object {
        internal const val STORAGE_NAME = "tf_storage_v2"
        private const val OUTPUT_SIZE = 192
        private const val IMAGE_MEAN = 128.0f
        private const val IMAGE_STD = 128.0f
        private const val MODEL_INIT_TIMEOUT_MS = 3_000L
        private const val MAX_REGISTERED_TEMPLATES = 32
        private const val MAX_EXTRA_ARRAYS = 4
        private const val MAX_DEBUG_CROP_BASE64_CHARS = 512 * 1024
        private const val MAX_TEMPLATE_NAME_LENGTH = 80
        private val templateStorageLock = Any()

        internal fun deleteStoredTemplates(name: String?) {
            synchronized(templateStorageLock) {
                val prefs = getProtectedPreferences(STORAGE_NAME)
                val templates = if (name == null && !BuildConfig.DEBUG) JSONObject() else {
                    val stored = prefs.getString(REGISTERED_TEMPLATES_PREF_KEY, null)
                    if (name == null) runCatching { JSONObject(stored ?: "{}") }.getOrDefault(JSONObject())
                    else JSONObject(stored ?: "{}")
                }
                val removed = if (name == null) {
                    prefs.editProtected { clear() }
                    templates.keys().asSequence().mapNotNull(templates::optJSONObject).toList()
                } else {
                    val entry = templates.remove(name) as? JSONObject
                    prefs.editProtected { putString(REGISTERED_TEMPLATES_PREF_KEY, templates.toString()) }
                    listOfNotNull(entry)
                }
                if (BuildConfig.DEBUG) removed.forEach { rec ->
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
        ): SimilarityClassifier = createModel(assetManager, modelFilename, inputSize, isQuantized) { model ->
            FaceTfRuntime(openCpu = { Interpreter(model, options) })
        }

        internal fun createManaged(
            assetManager: AssetManager,
            modelFilename: String,
            inputSize: Int,
            isQuantized: Boolean,
            selection: TfBackendSelection,
            cpuThreads: Int?
        ): TFLiteObjectDetectionAPIModel = createModel(assetManager, modelFilename, inputSize, isQuantized) { model ->
            TfLiteBackendHelper.openInterpreter(model, selection, cpuThreads)
        }

        private fun createModel(
            assetManager: AssetManager,
            modelFilename: String,
            inputSize: Int,
            isQuantized: Boolean,
            open: (MappedByteBuffer) -> FaceTfRuntime<Interpreter>
        ): TFLiteObjectDetectionAPIModel {
            val model = TFLiteObjectDetectionAPIModel()
            model.inputSize = inputSize
            model.isModelQuantized = isQuantized
            val numBytesPerChannel = if (isQuantized) 1 else 4
            model.imgData =
                ByteBuffer.allocateDirect(inputSize * inputSize * 3 * numBytesPerChannel)
            model.imgData.order(ByteOrder.nativeOrder())
            model.intValues = IntArray(inputSize * inputSize)
            model.embeddings = Array(1) { FloatArray(OUTPUT_SIZE) }
            model.outputMap[0] = model.embeddings
            model.startModelInitialization { open(loadModelFile(assetManager, modelFilename)) }
            return model
        }
    }

    private val templateCache = FaceTemplateCache(
        { getProtectedPreferences(STORAGE_NAME).getString(REGISTERED_TEMPLATES_PREF_KEY, null) },
        ::decodeTemplates
    )
    private val registered: HashMap<String?, SimilarityClassifier.Recognition?>
        get() = templateCache.snapshot()

    private fun decodeTemplates(jsonString: String?): HashMap<String?, SimilarityClassifier.Recognition?> {
        val map = HashMap<String?, SimilarityClassifier.Recognition?>()
        try {
            val jsonObjectRoot = if (jsonString == null) JSONObject() else JSONObject(jsonString)
            val keys = jsonObjectRoot.keys()
            while (keys.hasNext() && map.size < MAX_REGISTERED_TEMPLATES) {
                val name = keys.next()
                try {
                    val jsonObject = jsonObjectRoot.getJSONObject(name)
                    val recognition = json2recognition(jsonObject)
                    map[name] = recognition
                } catch (e: Throwable) {
                    LogCat.logException(e)
                }
            }
        } catch (error: ProtectedStorageUnavailableException) {
            throw error
        } catch (e: Throwable) {
            LogCat.logException(e)
        }
        LogCat.log(javaClass.simpleName, "registered: size ${map.size}")
        return map
    }

    private var isModelQuantized = false
    private var inputSize = 0
    private var intValues: IntArray = IntArray(0)
    private var embeddings: Array<FloatArray> = emptyArray()
    private var imgData: ByteBuffer = ByteBuffer.allocate(0)
    @Volatile private var tfLite: FaceTfRuntime<Interpreter>? = null
    private val interpreterLock = Any()
    private var closed = false
    private val outputMap: MutableMap<Int, Any> = HashMap(1)
    private val initLatch = CountDownLatch(1)

    @Volatile
    private var initializationError: Throwable? = null

    private fun startModelInitialization(open: () -> FaceTfRuntime<Interpreter>) {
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

    @Throws(JSONException::class)
    private fun json2recognition(jsonObject: JSONObject): SimilarityClassifier.Recognition {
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
        if (jsonObject.has("extra")) {
            val top = jsonObject.getJSONArray("extra")
            if (top.length() > MAX_EXTRA_ARRAYS) {
                throw JSONException("Too many embedding arrays")
            }
            val array = arrayOfNulls<FloatArray>(top.length())
            for (i in 0 until top.length()) {
                val inner = top.getJSONArray(i)
                if (inner.length() != OUTPUT_SIZE) {
                    throw JSONException("Unexpected embedding size")
                }
                val innerArray = FloatArray(inner.length())
                for (j in 0 until inner.length()) {
                    val value = inner.getDouble(j).toFloat()
                    if (!value.isFinite()) {
                        throw JSONException("Invalid embedding value")
                    }
                    innerArray[j] = value
                }
                array[i] = innerArray
            }
            recognition.extra = array
        }
        if (jsonObject.has("crop")) {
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
        val extra = rec.extra as? Array<FloatArray>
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

        if (BuildConfig.DEBUG) rec.crop?.let { crop ->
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
        deleteStoredTemplates(name)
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
            val sharedPreferences = getProtectedPreferences(STORAGE_NAME)
            val jsonString = sharedPreferences.getString(REGISTERED_TEMPLATES_PREF_KEY, null)
            val jsonObjectRoot = if (jsonString == null) JSONObject() else JSONObject(jsonString)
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
            sharedPreferences.editProtected {
                putString(REGISTERED_TEMPLATES_PREF_KEY, jsonObjectRoot.toString())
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

    @Synchronized private fun findNearest(emb: FloatArray): Pair<String, Float>? {
        var ret: Pair<String, Float>? = null
        for ((name, recognition) in registered.entries) {
            val knownEmb = (recognition?.extra as? Array<FloatArray>)?.firstOrNull()
            if (knownEmb != null && name != null && SoftwareBiometricEnrollmentVisibility.isVisible(name)) {
                var distance = 0f
                for (i in emb.indices) {
                    val diff = emb[i] - knownEmb[i]
                    distance += diff * diff
                }
                distance = sqrt(distance.toDouble()).toFloat()
                if (ret == null || distance < ret.second) {
                    ret = Pair(name, distance)
                }
            }
        }
        return ret
    }

    @Synchronized override fun recognizeImage(
        bitmap: Bitmap,
        storeExtra: Boolean
    ): MutableList<SimilarityClassifier.Recognition> {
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
                    imgData.putFloat((((pixelValue shr 16) and 0xFF) - IMAGE_MEAN) / IMAGE_STD)
                    imgData.putFloat((((pixelValue shr 8) and 0xFF) - IMAGE_MEAN) / IMAGE_STD)
                    imgData.putFloat(((pixelValue and 0xFF) - IMAGE_MEAN) / IMAGE_STD)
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
        FaceTfInference.call {
            runtime.run { interpreter ->
                imgData.rewind()
                embeddings[0].fill(0f)
                interpreter.runForMultipleInputsOutputs(arrayOf<Any>(imgData), outputMap)
            }
        }

        var distance = Float.MAX_VALUE
        var recognitionId = "unknown"
        var label: String? = "face"

        val nearest = findNearest(embeddings[0])
        if (nearest != null) {
            recognitionId = nearest.first
            label = nearest.first
            distance = nearest.second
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

    @Synchronized fun close() {
        val interpreter = synchronized(interpreterLock) {
            closed = true
            tfLite.also { tfLite = null }
        }
        try {
            if (interpreter != null) FaceTfInference.call { interpreter.close() }
        } catch (t: Throwable) {
            LogCat.logException(t)
        }
    }
}
