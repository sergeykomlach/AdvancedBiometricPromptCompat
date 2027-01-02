/*
 *  Copyright (c) 2023 Sergey Komlach aka Salat-Cx65; Original project https://github.com/Salat-Cx65/AdvancedBiometricPromptCompat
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

package dev.skomlach.common.translate

import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import androidx.annotation.StringRes
import androidx.annotation.WorkerThread
import androidx.core.content.edit
import androidx.core.os.ConfigurationCompat
import androidx.core.os.LocaleListCompat
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.logging.LogCat
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.network.LibraryNetworkPolicy
import dev.skomlach.common.network.NetworkApi
import dev.skomlach.common.storage.SharedPreferenceProvider
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/** Return the original (which is never cached as a translation) if any instruction is missing. */
internal fun translateCompleteMessage(
    text: String,
    primary: (String) -> String?,
    fallback: (String) -> String?
): String = buildString {
    text.split('.').forEachIndexed { index, part ->
        if (index > 0) append('.')
        val sentence = part.trim()
        if (sentence.isEmpty()) {
            append(part)
        } else {
            val translated = primary(sentence)?.takeIf { it.isNotBlank() }
                ?: fallback(sentence)?.takeIf { it.isNotBlank() }
                ?: return text
            append(part.takeWhile { it.isWhitespace() })
            append(translated.trim())
            append(part.takeLastWhile { it.isWhitespace() })
        }
    }
}

/** Reject the entire response when even one source fragment loses its translation. */
internal fun translatedSegments(segments: JSONArray): String? = buildString {
    for (index in 0 until segments.length()) {
        val segment = segments.optJSONArray(index) ?: return null
        val translated = segment.opt(0) as? String ?: return null
        if (translated.isBlank()) {
            val source = segment.opt(1) as? String ?: return null
            if (source.isNotBlank()) return null
            append(source)
        } else {
            append(translated)
        }
    }
}.takeUnless { it.isBlank() }

private const val MAX_MESSAGE_LENGTH = 4096
private val formatToken = Regex("""%(?:%|n|(?:[1-9][0-9]?[$])?[sSdDf])""")

internal fun safeTranslation(source: String, translated: String): Boolean {
    if (source.length !in 1..MAX_MESSAGE_LENGTH || translated.length !in 1..MAX_MESSAGE_LENGTH ||
        translated.isBlank()) return false
    fun tokens(text: String): List<String>? {
        val result = mutableListOf<String>()
        var index = text.indexOf('%')
        while (index >= 0) {
            val token = formatToken.matchAt(text, index) ?: return null
            result.add(token.value)
            index = text.indexOf('%', token.range.last + 1)
        }
        return result
    }
    val expected = tokens(source) ?: return false
    return expected == tokens(translated)
}

internal fun translationEndpoint(url: String): Boolean = try {
    val uri = java.net.URI(url)
    uri.scheme == "https" && uri.rawUserInfo == null && uri.port in listOf(-1, 443) &&
        uri.rawFragment == null && when (uri.host) {
            "translate.googleapis.com" -> uri.rawPath == "/translate_a/single"
            "clients5.google.com" -> uri.rawPath == "/translate_a/t"
            else -> false
        }
} catch (_: java.net.URISyntaxException) {
    false
}

object LocalizationHelper {
    // A source string can be shared by unrelated resources. Only explicitly requested
    // non-prompt IDs may ever use the web cache, even when the English text is identical.
    private val onlineResources = java.util.Collections.newSetFromMap(ConcurrentHashMap<Int, Boolean>())
    private val chromeVersion = ChromeUserAgentVersion()

    val agents: Array<String>
        get() = chromeVersion.agents

    // V3 could persist partial instructions with no completeness marker.
    private const val PREF_NAME = "LocalizationHelperV4"

    @Volatile
    private var lastKnownAppLocaleTag: String = AndroidContext.appLocale.toLanguageTag()

    private val localizedContextCache = ConcurrentHashMap<String, Context>()
    private val resourceStringCache = ConcurrentHashMap<String, String>()

    private val diskTranslationsCache =
        ConcurrentHashMap<String, MutableMap<String, String>>()
    private val pendingDiskLoads = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val translationDispatcher = Dispatchers.IO.limitedParallelism(2)

    private val translationMemoryCache = ConcurrentHashMap<String, String>()

    private fun ensureLocaleState(): Locale {
        val current = AndroidContext.appLocale
        if (current.toLanguageTag() == lastKnownAppLocaleTag) return current
        return synchronized(this) {
            val latest = AndroidContext.appLocale
            val latestTag = latest.toLanguageTag()
            if (latestTag != lastKnownAppLocaleTag) {
                clearCaches()
                lastKnownAppLocaleTag = latestTag
            }
            latest
        }
    }

    fun clearCaches() {
        localizedContextCache.clear()
        resourceStringCache.clear()
        translationMemoryCache.clear()
    }

    private fun translationPairKey(fromLang: Locale, toLang: Locale): String {
        return fromLang.language + ">>" + toLang.language
    }

    private fun translationEntryKey(fromLang: Locale, toLang: Locale, text: String): String {
        return buildString(text.length + 32) {
            append(fromLang.language)
            append(">>")
            append(toLang.language)
            append("::")
            append(text)
        }
    }

    /** Synchronous fetch for worker callers. Returns null on the main thread. */
    @WorkerThread
    fun fetchFromWeb(url: String): String? = WebFetchDeadline.run { deadline ->
        if (LibraryNetworkPolicy.networkEnabled) {
            fetchFromWebWithRedirects(url, deadline)
        } else {
            null
        }
    }

    /** Fetches without blocking the caller and stops waiting when the caller cancels. */
    suspend fun fetchFromWebAsync(url: String): String? =
        runInterruptible(Dispatchers.IO) { fetchFromWeb(url) }

    private fun fetchFromWebWithRedirects(
        url: String,
        deadline: WebFetchDeadline,
        userAgent: String? = null,
        redirectCount: Int = 0,
        retryCount: Int = 0,
        translation: Boolean = false
    ): String? {
        if (translation && (!LibraryNetworkPolicy.onlineTranslationEnabled || !translationEndpoint(url))) return null
        if (redirectCount > 5) {
            LogCat.logError("Too many web redirects")
            return null
        }
        val maxRetries = 3
        var urlConnection: HttpURLConnection? = null
        try {
            urlConnection = NetworkApi.createConnection(url, minOf(5_000, deadline.remainingMillis()))
            deadline.attach(urlConnection)
            urlConnection.requestMethod = "GET"
            urlConnection.instanceFollowRedirects = false

            val requestAgent = userAgent ?: chromeVersion.agentForRequest(deadline.remainingMillis())
            deadline.remainingMillis()
            urlConnection.setRequestProperty("User-Agent", requestAgent)
            urlConnection.connect()

            val responseCode = urlConnection.responseCode
            if (responseCode == 429 && retryCount < maxRetries) {
                val delay = webRetryDelayMillis(urlConnection.getHeaderField("Retry-After"), retryCount)
                deadline.disconnect(urlConnection)
                urlConnection = null
                if (delay >= deadline.remainingMillis()) return null

                LogCat.log("LocalizationHelper: 429 Too Many Requests. Retrying in $delay ms... (Attempt ${retryCount + 1})")

                try {
                    Thread.sleep(delay)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
                return fetchFromWebWithRedirects(url, deadline, requestAgent, redirectCount, retryCount + 1, translation)
            } else if (
                responseCode == HttpURLConnection.HTTP_MOVED_TEMP ||
                responseCode == HttpURLConnection.HTTP_MOVED_PERM ||
                responseCode == HttpURLConnection.HTTP_SEE_OTHER ||
                responseCode == 307 ||
                responseCode == 308
            ) {
                val location = urlConnection.getHeaderField("Location") ?: return null

                val target = when {
                    location.startsWith("//") -> "${urlConnection.url.protocol}:$location"
                    NetworkApi.isWebUrl(location) -> location
                    else -> NetworkApi.resolveUrl(urlConnection.url.toString(), location)
                }

                if (translation) return null // A translation endpoint must answer directly.
                if (!NetworkApi.isWebUrl(target)) {
                    LogCat.logError("Blocked non-web redirect")
                    return null
                }
                if (urlConnection.url.protocol.equals("https", ignoreCase = true) &&
                    !target.startsWith("https://", ignoreCase = true)
                ) {
                    LogCat.logError("Blocked HTTPS downgrade redirect")
                    return null
                }

                LogCat.log("Following web redirect")
                deadline.disconnect(urlConnection)
                urlConnection = null
                return fetchFromWebWithRedirects(target, deadline, requestAgent, redirectCount + 1)
            }

            if (responseCode == HttpURLConnection.HTTP_OK) {
                urlConnection.inputStream.use { inputStream ->
                    val limit = if (translation) 64 * 1024 else BoundedWebResponse.MAX_BYTES
                    return BoundedWebResponse.readUtf8(inputStream, limit) { deadline.remainingMillis() }.also {
                        if (it == null) LogCat.logError("Blocked oversized web response")
                    }
                }
            } else {
                LogCat.logError("Web request returned HTTP $responseCode")
            }
        } catch (e: Throwable) {
            logFailure(e)
        } finally {
            urlConnection?.let(deadline::disconnect)
        }
        return null
    }

    fun prefetch(context: Context, vararg formatArgs: Any?) {
        // Reading the app locale can require Binder calls. Use one snapshot for the batch.
        val currentLocale = ensureLocaleState()
        val tag = currentLocale.toLanguageTag()
        for (resId in formatArgs) {
            if (tag != lastKnownAppLocaleTag) return
            try {
                val translated = getTranslatedStringFromResources(context, resId as Int, currentLocale)
                if (translated.isNullOrEmpty() && LibraryNetworkPolicy.onlineTranslationEnabled &&
                    !context.resources.getResourceEntryName(resId).startsWith("biometriccompat_")) {
                    val source = getStringForLocaleCached(context, resId, Locale.US)
                    if (source.length !in 1..MAX_MESSAGE_LENGTH) continue
                    onlineResources.add(resId)
                    ExecutorHelper.scope.launch(translationDispatcher) {
                        if (tag != lastKnownAppLocaleTag || read(resId, Locale.US, currentLocale, source) != null) return@launch
                        val result = translate(source, Locale.US, currentLocale)
                        if (result.isNotEmpty() && result != source) {
                            store(Locale.US, currentLocale, source, result)
                        }
                    }
                }
            } catch (e: Throwable) {
                logFailure(e)
            }
        }
    }

    fun getLocalizedString(context: Context, @StringRes resId: Int): String {
        val currentLocale = ensureLocaleState()
        return try {
            val source = getStringForLocaleCached(context, resId, Locale.US)
            getTranslatedStringFromResources(context, resId, currentLocale)?.takeIf { it.isNotBlank() }
                ?: read(resId, Locale.US, currentLocale, source)?.takeIf { it.isNotBlank() }
                ?: source
        } catch (e: Throwable) {
            logFailure(e)
            context.getString(resId)
        }
    }

    fun getLocalizedString(
        context: Context,
        @StringRes resId: Int,
        vararg formatArgs: Any?
    ): String {
        val currentLocale = ensureLocaleState()
        return try {
            val translated = getTranslatedStringFromResources(context, resId, currentLocale)
                ?.takeIf { it.isNotBlank() }
            if (translated != null) {
                String.format(currentLocale, translated, *formatArgs)
            } else {
                val source = getStringForLocaleCached(context, resId, Locale.US)
                val localized = read(resId, Locale.US, currentLocale, source)?.takeIf { it.isNotBlank() }
                try {
                    if (localized != null) String.format(currentLocale, localized, *formatArgs)
                    else String.format(Locale.US, source, *formatArgs)
                } catch (e: IllegalArgumentException) {
                    logFailure(e)
                    String.format(Locale.US, source, *formatArgs)
                }
            }
        } catch (e: Throwable) {
            logFailure(e)
            context.getString(resId, *formatArgs)
        }
    }

    private fun read(
        resId: Int,
        fromLang: Locale,
        toLang: Locale,
        text: String
    ): String? {
        if (resId !in onlineResources || !LibraryNetworkPolicy.onlineTranslationEnabled) return null
        if (fromLang.language == toLang.language) return text

        val memKey = translationEntryKey(fromLang, toLang, text)
        if (translationMemoryCache.containsKey(memKey)) {
            return translationMemoryCache[memKey]
        }

        val pairKey = translationPairKey(fromLang, toLang)
        val translations = diskTranslationsCache[pairKey] ?: if (Looper.myLooper() == Looper.getMainLooper()) {
            if (pendingDiskLoads.add(pairKey)) {
                ExecutorHelper.scope.launch(translationDispatcher) {
                    try {
                        getOrLoadTranslationsMap(pairKey)
                    } finally {
                        pendingDiskLoads.remove(pairKey)
                    }
                }
            }
            return null
        } else getOrLoadTranslationsMap(pairKey)

        val value = translations[text]?.trim()?.ifEmpty { null }
        translationMemoryCache[memKey] = value ?: return null
        return value
    }

    private fun getOrLoadTranslationsMap(pairKey: String): MutableMap<String, String> {
        return diskTranslationsCache.getOrPut(pairKey) {
            val pref = SharedPreferenceProvider.getPreferences(PREF_NAME)
            val set = pref.getStringSet(pairKey, emptySet()).orEmpty()

            val result = ConcurrentHashMap<String, String>(set.size * 2)
            for (item in set) {
                try {
                    val json = JSONObject(item)
                    val keys = json.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val value = json.optString(key)
                        if (safeTranslation(key, value)) result[key] = value
                    }
                } catch (e: Throwable) {
                    logFailure(e)
                }
            }
            result
        }
    }

    private fun store(
        fromLang: Locale,
        toLang: Locale,
        text: String,
        result: String
    ) {
        if (fromLang.language == toLang.language) return
        if (text == result || !safeTranslation(text, result)) return

        val pairKey = translationPairKey(fromLang, toLang)

        synchronized(pairKey.intern()) {
            val map = getOrLoadTranslationsMap(pairKey)
            val oldValue = map[text]
            if (oldValue == result) {
                translationMemoryCache[translationEntryKey(fromLang, toLang, text)] = result
                return
            }

            map[text] = result
            translationMemoryCache[translationEntryKey(fromLang, toLang, text)] = result

            try {
                val pref = SharedPreferenceProvider.getPreferences(PREF_NAME)
                val set = HashSet<String>(pref.getStringSet(pairKey, emptySet()) ?: emptySet())

                var existingJsonToRemove: String? = null
                for (item in set) {
                    try {
                        val json = JSONObject(item)
                        if (json.has(text)) {
                            existingJsonToRemove = item
                            break
                        }
                    } catch (_: Throwable) {
                    }
                }
                if (existingJsonToRemove != null) {
                    set.remove(existingJsonToRemove)
                }

                set.add(JSONObject().apply {
                    put(text, result)
                }.toString())

                pref.edit { putStringSet(pairKey, set) }
            } catch (e: Throwable) {
                logFailure(e)
            }
        }
    }

    private fun translate(text: String, fromLang: Locale, toLang: Locale): String =
        translateCompleteMessage(text,
            { translateUseGoogleApi(it, fromLang, toLang) },
            { translateUseFallbackApi(it, fromLang, toLang) })

    //https://translate.googleapis.com/translate_a/single?client=gtx&sl=en&tl=fr&dt=t&q=father&ie=UTF-8&oe=UTF-8
    //https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=en&tl=fr&dt=t&q=father
    private fun translateUseGoogleApi(t: String, fromLang: Locale, toLang: Locale): String? {
        if (t.isNotEmpty() && LibraryNetworkPolicy.onlineTranslationEnabled && NetworkApi.hasInternet()) {
            try {
                var text = t
                for (i in 1..Int.MAX_VALUE) {
                    if (text.contains("%$i$")) {
                        text = text.replace("%$i$", "%$i%")
                    } else {
                        break
                    }
                }

                val encode: String = URLEncoder.encode(text.replace("\n", " \\n "), "UTF-8")
                val sb = StringBuilder()
                sb.append("https://translate.googleapis.com/translate_a/single?client=gtx&sl=")
                sb.append(fromLang.language)
                sb.append("&tl=")
                sb.append(toLang.language)
                sb.append("&dt=t&q=")
                sb.append(encode).append("&ie=UTF-8&oe=UTF-8")

                val data = WebFetchDeadline.run { deadline ->
                    fetchFromWebWithRedirects(sb.toString(), deadline, translation = true)
                } ?: return null

                var s = translatedSegments(JSONArray(data).getJSONArray(0)) ?: return null

                for (i in 1..Int.MAX_VALUE) {
                    if (s.contains("%$i%")) {
                        s = s
                            .replace("%$i%", "%$i$")
                            .replace("%$i\$S", "%$i\$s")
                            .replace("%$i\$D", "%$i\$d")
                    } else {
                        break
                    }
                }

                return s
                    .replace(" \\ n ", "\n")
                    .replace("\\ n", "\n")
                    .replace("  ", " ")
                    .trim()
                    .ifEmpty { null }
            } catch (e: Throwable) {
                logFailure(e)
            }
        }
        return null
    }

    private fun translateUseFallbackApi(t: String, fromLang: Locale, toLang: Locale): String? {
        if (t.isNotEmpty() && LibraryNetworkPolicy.onlineTranslationEnabled && NetworkApi.hasInternet()) {
            try {
                var text = t
                for (i in 1..Int.MAX_VALUE) {
                    if (text.contains("%$i$")) {
                        text = text.replace("%$i$", "%$i%")
                    } else {
                        break
                    }
                }

                val encode: String = URLEncoder.encode(text.replace("\n", " \\n "), "UTF-8")
                val sb = StringBuilder()
                sb.append("https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=")
                sb.append(fromLang.language)
                sb.append("&tl=")
                sb.append(toLang.language)
                sb.append("&dt=t&q=")
                sb.append(encode).append("&ie=UTF-8&oe=UTF-8")

                val data = WebFetchDeadline.run { deadline ->
                    fetchFromWebWithRedirects(sb.toString(), deadline, translation = true)
                } ?: return null

                var s = JSONArray(data).opt(0) as? String ?: return null

                for (i in 1..Int.MAX_VALUE) {
                    if (s.contains("%$i%")) {
                        s = s
                            .replace("%$i%", "%$i$")
                            .replace("%$i\$S", "%$i\$s")
                            .replace("%$i\$D", "%$i\$d")
                    } else {
                        break
                    }
                }

                return s
                    .replace(" \\ n ", "\n")
                    .replace("\\ n", "\n")
                    .replace("  ", " ")
                    .trim()
                    .ifEmpty { null }
            } catch (e: Throwable) {
                logFailure(e)
            }
        }
        return null
    }

    private fun logFailure(error: Throwable) {
        // Throwable messages can include source text, a query URL, or a server response.
        LogCat.logError("LocalizationHelper failed: ${error.javaClass.simpleName}")
    }

    private fun getTranslatedStringFromResources(
        currentContext: Context,
        id: Int,
        currentLocale: Locale
    ): String? {
        val stringInCurrentLocale = getStringForLocaleCached(currentContext, id, currentLocale)

        if (Locale.US.language == currentLocale.language) {
            return stringInCurrentLocale
        }

        val authorsOriginalString = getStringForLocaleCached(currentContext, id, Locale.US)
        return stringInCurrentLocale.takeIf { it != authorsOriginalString }
    }

    private fun getLocalizedContext(baseContext: Context, locale: Locale): Context {
        val localeTag = locale.toLanguageTag()
        return localizedContextCache.getOrPut(localeTag) {
            val appContext = baseContext.applicationContext ?: baseContext
            val res = appContext.resources
            val config = Configuration(res.configuration)
            ConfigurationCompat.setLocales(config, LocaleListCompat.create(locale))
            appContext.createConfigurationContext(config)
        }
    }

    private fun getStringForLocaleCached(
        currentContext: Context,
        id: Int,
        locale: Locale
    ): String {
        val key = "$id|${locale.toLanguageTag()}"
        return resourceStringCache.getOrPut(key) {
            getStringForLocale(currentContext, id, locale)
        }
    }

    private fun getStringForLocale(
        currentContext: Context,
        id: Int,
        locale: Locale
    ): String {
        return getLocalizedContext(currentContext, locale).getString(id)
    }
}
