package dev.skomlach.common.translate

import androidx.core.content.edit
import dev.skomlach.common.network.TrustedTimeProvider
import android.os.Build
import android.os.SystemClock
import android.webkit.WebView
import androidx.annotation.WorkerThread
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.network.NetworkApi
import dev.skomlach.common.storage.SharedPreferenceProvider
import org.json.JSONException
import org.json.JSONObject
import java.net.HttpURLConnection
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

internal class ChromeUserAgentVersion(
    private val downloadMetadata: () -> String? = ::downloadChromeStableMetadata,
    private val webViewVersion: () -> String? = ::readWebViewVersion,
    private val executor: Executor = ExecutorHelper.backgroundExecutor,
    private val nowMillis: () -> Long = SystemClock::elapsedRealtime,
    private val wallClockMillis: () -> Long = TrustedTimeProvider::nowMillis
) {
    @Volatile private var remoteMajor: String? = null
    @Volatile private var webViewMajor: String? = null
    private var cacheRead = false
    private var inFlight: CountDownLatch? = null
    private var nextRefreshAt = 0L

    val major: String get() = remoteMajor ?: webViewMajor ?: BUNDLED_MAJOR

    val agents: Array<String>
        get() {
            val engine = "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/${major}.0.0.0 Safari/537.36"
            return arrayOf(
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) $engine",
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) $engine",
                "Mozilla/5.0 (X11; Linux x86_64) $engine"
            )
        }

    /** Only a cold cache can delay a request. Redirects and retries reuse the chosen header. */
    @WorkerThread
    fun agentForRequest(remainingMillis: Int): String {
        val refresh = refreshIfDue()
        if (remoteMajor == null && refresh != null) {
            try {
                refresh.await(minOf(remainingMillis, METADATA_TIMEOUT_MS).toLong(), TimeUnit.MILLISECONDS)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw interrupted
            }
        }
        return agents.random()
    }

    @Synchronized
    private fun refreshIfDue(): CountDownLatch? {
        if (!cacheRead) {
            cacheRead = true
            restoreCache()
        }
        inFlight?.let { return it }
        if (nowMillis() < nextRefreshAt) return null
        val pending = CountDownLatch(1)
        inFlight = pending
        try {
            executor.execute { refresh(pending) }
        } catch (_: RejectedExecutionException) {
            inFlight = null
            nextRefreshAt = nowMillis() + RETRY_INTERVAL_MS
            return null
        }
        return pending
    }

    private fun restoreCache() {
        try {
            val cache = SharedPreferenceProvider.getPreferences(CACHE_NAME)
            val cached = cache.getInt(KEY_MAJOR, 0)
            val savedAt = cache.getLong(KEY_UPDATED_AT, 0L)
            if (cached !in 1..9999 || savedAt <= 0) return
            remoteMajor = cached.toString()
            // Persist wall time across reboots, then use monotonic time within this process.
            val age = wallClockMillis() - savedAt
            if (age in 0 until REFRESH_INTERVAL_MS) {
                nextRefreshAt = nowMillis() + (REFRESH_INTERVAL_MS - age)
            }
        } catch (_: RuntimeException) {
            // Inaccessible or malformed preferences are a cache miss.
        }
    }

    private fun refresh(pending: CountDownLatch) {
        var interval = RETRY_INTERVAL_MS
        try {
            val latest = downloadMetadata()?.let { metadata ->
                try {
                    val release = JSONObject(metadata).optJSONArray("releases")?.optJSONObject(0)
                    parseMajor(release?.opt("version") as? String)
                } catch (_: JSONException) {
                    null
                }
            }
            if (latest != null) {
                remoteMajor = latest
                interval = REFRESH_INTERVAL_MS
                try {
                    SharedPreferenceProvider.getPreferences(CACHE_NAME).edit {
                        putInt(KEY_MAJOR, latest.toInt())
                        putLong(KEY_UPDATED_AT, wallClockMillis())
                    }
                } catch (_: RuntimeException) {
                    // Keep the verified in-memory value even if the disk cache is unavailable.
                }
            } else if (remoteMajor == null) {
                webViewMajor = parseMajor(webViewVersion()) ?: webViewMajor
            }
        } finally {
            synchronized(this) {
                nextRefreshAt = nowMillis() + interval
                inFlight = null
                pending.countDown()
            }
        }
    }

    private companion object {
        const val BUNDLED_MAJOR = "159"
        const val CACHE_NAME = "ChromeUserAgentVersion"
        const val KEY_MAJOR = "major"
        const val KEY_UPDATED_AT = "updated_at"
        const val REFRESH_INTERVAL_MS = 24 * 60 * 60 * 1000L
        const val RETRY_INTERVAL_MS = 15 * 60 * 1000L
        val versionPattern = Regex("""([1-9][0-9]{0,3})(?:\.[0-9]+){3}""")

        fun parseMajor(version: String?): String? = version?.let {
            versionPattern.matchEntire(it)?.groupValues?.get(1)
        }
    }
}

private const val METADATA_TIMEOUT_MS = 2_000
private const val CHROME_STABLE_RELEASES_URL =
    "https://versionhistory.googleapis.com/v1/chrome/platforms/win/channels/stable/versions/all/releases" +
        "?filter=endtime%3Dnone%2Cfraction%3E0&order_by=version%20desc&page_size=1"

private fun downloadChromeStableMetadata(): String? = try {
    WebFetchDeadline.runMetadata { deadline ->
        val connection = NetworkApi.createConnection(CHROME_STABLE_RELEASES_URL, minOf(METADATA_TIMEOUT_MS, deadline.remainingMillis()))
        try {
            deadline.attach(connection)
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "AdvancedBiometricPromptCompat")
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return@runMetadata null
            connection.inputStream.use { input ->
                BoundedWebResponse.readUtf8(input, maxBytes = 4 * 1024) { deadline.remainingMillis() }
            }
        } finally {
            deadline.disconnect(connection)
        }
    }
} catch (_: Exception) {
    null
}

private fun readWebViewVersion(): String? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
    return try {
        // This reads package metadata without loading the WebView provider into the process.
        WebFetchDeadline.runMetadata { WebView.getCurrentWebViewPackage()?.versionName }
    } catch (_: RuntimeException) {
        null
    } catch (_: LinkageError) {
        null
    }
}
