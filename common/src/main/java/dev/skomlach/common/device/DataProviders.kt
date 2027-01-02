/*
 *  Copyright (c) 2026 Sergey Komlach aka Salat-Cx65; Original project https://github.com/Salat-Cx65/AdvancedBiometricPromptCompat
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

package dev.skomlach.common.device

import dev.skomlach.common.network.TrustedTimeProvider
import android.os.Build
import android.util.JsonReader
import android.util.JsonToken
import dev.skomlach.common.BuildConfig
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.logging.LogCat
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.misc.HexUtils
import dev.skomlach.common.network.LibraryNetworkPolicy
import dev.skomlach.common.network.NetworkApi
import dev.skomlach.common.translate.BoundedWebResponse
import dev.skomlach.common.translate.LocalizationHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.io.DataInputStream
import java.io.File
import java.io.StringReader
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

object DataProviders {
    internal const val CACHE_FORMAT_VERSION = 2

    internal fun extractFileNameFromUrl(urlStr: String?): String {
        require(!urlStr.isNullOrBlank()) { "Invalid device dataset URL" }

        val uri = try {
            URI(urlStr)
        } catch (_: URISyntaxException) {
            // URISyntaxException contains the original input, including its query.
            throw IllegalArgumentException("Invalid device dataset URL")
        }

        val parameters = uri.rawQuery?.split('&')?.associate { parameter ->
            val parts = parameter.split('=', limit = 2)
            val key = URLDecoder.decode(parts[0], "UTF-8")
            val value = URLDecoder.decode(parts.getOrElse(1) { "" }, "UTF-8")
            key to value
        }
        val queryName = parameters?.get("filename") ?: parameters?.get("file") ?: parameters?.get("name")
        val fileName = queryName?.takeIf { it.isNotBlank() }
            ?: uri.path?.trimEnd('/')?.substringAfterLast('/')
        require(!fileName.isNullOrBlank()) { "Device dataset URL has no file name" }
        return sanitizeCacheFileName(fileName, urlStr)
    }

    private fun catalogueNameOrNull(url: String): String? = try {
        extractFileNameFromUrl(url)
    } catch (_: IllegalArgumentException) {
        LogCat.logError("Invalid device dataset URL")
        null
    }

    internal fun sanitizeCacheFileName(rawName: String?, fallbackSeed: String = "cache"): String {
        val lastSegment = rawName
            ?.substringAfterLast("/")
            ?.substringAfterLast("\\")
            ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
            ?.trim('.', '_')
            ?.take(MAX_CACHE_FILE_NAME_LENGTH)
        if (!lastSegment.isNullOrBlank()) return lastSegment
        return "cache_${Integer.toHexString(fallbackSeed.hashCode())}.json"
    }

    private val cacheLoads = HashMap<String, Deferred<Boolean>>()
    private val refreshDispatcher = Dispatchers.IO.limitedParallelism(2)
    private val cachePublicationLock = Any()
    // Same order as the assets hashed by common/build.gradle. Keep a single slot per URL.
    private val catalogueHeaders by lazy {
        DeviceInfoManager.catalogueUrls.zip(BuildConfig.DEVICE_CATALOGUE_REVISION.split(':'))
            .associate { (url, revision) -> url to "$revision\n" }
    }

    fun checkCache(url: String) {
        ExecutorHelper.scope.launch { checkCacheAwaited(url) }
    }

    internal suspend fun checkCacheAwaited(url: String): Boolean {
        val fileName = catalogueNameOrNull(url) ?: return false
        if (!LibraryNetworkPolicy.deviceDatasetRefreshEnabled) return false
        val pending = synchronized(cacheLoads) {
            cacheLoads[url] ?: ExecutorHelper.scope.async(refreshDispatcher, start = CoroutineStart.LAZY) {
                refreshCache(url, fileName)
            }.also { request ->
                cacheLoads[url] = request
                request.invokeOnCompletion {
                    synchronized(cacheLoads) {
                        if (cacheLoads[url] === request) cacheLoads.remove(url)
                    }
                }
                request.start()
            }
        }
        return pending.await()
    }

    private suspend fun refreshCache(url: String, fileName: String): Boolean {
        try {
            if (readCache(url, fileName, requireFresh = true) != null) return true
            // CHECKING is unknown, not a confirmed offline result. Suspend without blocking
            // a worker until the first verdict; no success timestamp is written on a skip.
            if (!DeviceCacheRefresh.awaitInternet(NetworkApi.networkState)) return false
            val data = LocalizationHelper.fetchFromWeb(url) ?: return false
            return saveToCache(url, data)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogCat.logError("Device dataset refresh failed: ${e.javaClass.simpleName}")
            return false
        }
    }

    internal fun catalogueCacheRevision(urls: List<String>): String = urls.joinToString(
        separator = "|", prefix = BuildConfig.DEVICE_CATALOGUE_REVISION + "|"
    ) { url ->
        try {
            val file = cacheFile(url)
            if (file.isFile) "${file.lastModified()}:${file.length()}" else "-"
        } catch (_: Exception) {
            "-"
        }
    }

    fun getOrCacheJSON(url: String): String? = findInCacheOrAsset(url) { it }

    internal fun <T> findInCacheOrAsset(
        url: String,
        acceptCached: (T) -> Boolean = { true },
        assetKeys: List<String> = emptyList(),
        find: (String) -> T?
    ): T? {
        val fileName = catalogueNameOrNull(url) ?: return null
        try {
            readCache(url, fileName)?.let { cached ->
                find(cached)?.takeIf(acceptCached)?.let { return it }
            }
        } catch (error: Exception) {
            LogCat.logError("Device dataset cache lookup failed: ${error.javaClass.simpleName}")
        }
        if (assetKeys.isNotEmpty()) {
            try {
                val candidates = DeviceCatalogueIndex.candidates(AndroidContext.appContext.assets, fileName, assetKeys)
                if (candidates != null) return find(candidates)
            } catch (error: Exception) {
                // Missing or malformed optional index. Use the complete bundled catalogue below.
                LogCat.log("Device index unavailable: ${error.javaClass.simpleName}")
            }
        }
        try {
            return AndroidContext.appContext.assets.open("devices/$fileName").use { stream ->
                BoundedWebResponse.readUtf8(stream)?.let(find)
            }
        } catch (error: Exception) {
            LogCat.logError("Bundled device dataset lookup failed: ${error.javaClass.simpleName}")
        }
        return null
    }

    private fun readCache(url: String, name: String, requireFresh: Boolean = false): String? {
        try {
            val file = cacheFile(url)
            if (!file.isFile) return null
            if (requireFresh) {
                val now = TrustedTimeProvider.serverTimeMillisOrNull() ?: return null
                if (now - file.lastModified() !in 0 until
                    TimeUnit.DAYS.toMillis(DeviceInfoManager.OUTDATE_TIME_DAYS_FILES)) return null
            }
            val data = DataInputStream(file.inputStream()).use { stream ->
                catalogueHeaders[url]?.let { header ->
                    val actual = ByteArray(header.length)
                    stream.readFully(actual)
                    if (actual.toString(StandardCharsets.US_ASCII) != header) return null
                }
                BoundedWebResponse.readUtf8(stream)
            } ?: return null
            return data.takeIf { isUsableCatalogue(name, it) }
        } catch (error: Exception) {
            LogCat.logError("Device dataset cache read failed: ${error.javaClass.simpleName}")
        }
        return null
    }

    private fun cacheFile(url: String): File {
        // Basename-only files from older builds cannot be attributed to a source URL.
        val directory = File(AndroidContext.appContext.cacheDir.canonicalFile, "device-datasets-v$CACHE_FORMAT_VERSION")
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(StandardCharsets.UTF_8))
        val file = File(directory, "${HexUtils.bytesToHex(digest)}.json")
        check(file.canonicalFile == file) { "Unsafe device dataset cache path" }
        return file
    }

    internal fun saveToCache(url: String, data: String): Boolean {
        val name = catalogueNameOrNull(url) ?: return false
        if (!isUsableCatalogue(name, data)) return false
        return try {
            val file = cacheFile(url)
            val directory = checkNotNull(file.parentFile)
            if (!directory.isDirectory && !directory.mkdir() && !directory.isDirectory) return false
            val temporary = File.createTempFile("device-dataset-", ".tmp", directory)
            try {
                // Publish the bundle identity together with the payload. Custom URLs stay plain JSON.
                temporary.bufferedWriter(StandardCharsets.UTF_8).use { writer ->
                    catalogueHeaders[url]?.let { writer.write(it) }
                    writer.write(data)
                }
                // An undated file can supply data offline but cannot certify freshness.
                if (!temporary.setLastModified(TrustedTimeProvider.serverTimeMillisOrNull() ?: 0L)) return false
                // Some filesystems reject concurrent replacement of the same path.
                // Keep validation and the large writes outside this short publication step.
                synchronized(cachePublicationLock) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        Files.move(temporary.toPath(), file.toPath(),
                            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                        true
                    } else temporary.renameTo(file)
                }
            } finally {
                temporary.delete()
            }
        } catch (e: Exception) {
            // JSON exceptions may contain the downloaded response, not just an error code.
            LogCat.logError("Device dataset cache write failed: ${e.javaClass.simpleName}")
            false
        }
    }

    private const val MAX_CACHE_FILE_NAME_LENGTH = 128
}

internal fun isUsableCatalogue(name: String, data: String): Boolean = try {
    JsonReader(StringReader(data)).use { reader ->
        val usable = when (name) {
            "by_model.json" -> {
                var found = false
                reader.beginObject()
                while (reader.hasNext()) {
                    val model = reader.nextName()
                    val hasName = reader.hasNamedDevice("name")
                    found = found || (model.isNotBlank() && hasName)
                }
                reader.endObject()
                found
            }
            "devices.json" -> reader.hasNamedDevice("name", requireBrand = true, sensorSection = { it == "specs" })
            "specifications.json" -> reader.hasNamedDevice("phone_name", sensorSection = { it != "_metadata" })
            else -> {
                // The public cache also accepts other JSON files supplied by consuming apps.
                val root = reader.peek()
                reader.skipValue()
                root == JsonToken.BEGIN_ARRAY || root == JsonToken.BEGIN_OBJECT
            }
        }
        usable && reader.peek() == JsonToken.END_DOCUMENT
    }
} catch (_: Exception) {
    false
}

private fun JsonReader.hasNamedDevice(
    nameField: String,
    requireBrand: Boolean = false,
    sensorSection: ((String) -> Boolean)? = null
): Boolean {
    var found = false
    beginArray()
    while (hasNext()) {
        var hasName = false
        var hasBrand = false
        var hasSensors = sensorSection == null
        beginObject()
        while (hasNext()) {
            val field = nextName()
            when {
                field == nameField && peek() == JsonToken.STRING -> hasName = nextString().isNotBlank()
                requireBrand && field == "brand" && peek() == JsonToken.STRING -> hasBrand = nextString().isNotBlank()
                sensorSection?.invoke(field) == true && peek() == JsonToken.BEGIN_OBJECT -> {
                    beginObject()
                    while (hasNext()) {
                        val key = nextName()
                        if (key.equals("sensors", ignoreCase = true) && peek() == JsonToken.STRING) {
                            val sensors = nextString()
                            hasSensors = hasSensors || (sensors.isNotBlank() && !sensors.equals("Not found", ignoreCase = true))
                        } else {
                            skipValue()
                        }
                    }
                    endObject()
                }
                else -> skipValue()
            }
        }
        endObject()
        found = found || (hasName && hasSensors && (!requireBrand || hasBrand))
    }
    endArray()
    return found
}
