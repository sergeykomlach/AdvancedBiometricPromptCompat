package dev.skomlach.common.translate

import android.os.Build
import android.os.SystemClock
import android.webkit.WebView
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.network.NetworkApi
import org.json.JSONException
import org.json.JSONObject
import java.net.HttpURLConnection
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

internal class ChromeUserAgentVersion(
    private val downloadMetadata: () -> String? = ::downloadChromeStableMetadata,
    private val webViewVersion: () -> String? = ::readWebViewVersion,
    private val executor: Executor = ExecutorHelper.backgroundExecutor,
    private val nowMillis: () -> Long = SystemClock::elapsedRealtime
) {
    @Volatile private var remoteMajor: String? = null
    @Volatile private var webViewMajor: String? = null
    private var refreshInProgress = false
    private var nextRefreshAt = 0L

    val major: String get() = remoteMajor ?: webViewMajor ?: BUNDLED_MAJOR

    @Synchronized
    fun refreshIfDue() {
        if (refreshInProgress || nowMillis() < nextRefreshAt) return
        refreshInProgress = true
        try {
            executor.execute(::refresh)
        } catch (_: RejectedExecutionException) {
            refreshInProgress = false
            nextRefreshAt = nowMillis() + RETRY_INTERVAL_MS
        }
    }

    private fun refresh() {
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
            } else if (remoteMajor == null) {
                webViewMajor = parseMajor(webViewVersion()) ?: webViewMajor
            }
        } finally {
            synchronized(this) {
                nextRefreshAt = nowMillis() + interval
                refreshInProgress = false
            }
        }
    }

    private companion object {
        const val BUNDLED_MAJOR = "159"
        const val REFRESH_INTERVAL_MS = 24 * 60 * 60 * 1000L
        const val RETRY_INTERVAL_MS = 15 * 60 * 1000L
        val versionPattern = Regex("""([1-9][0-9]{0,3})(?:\.[0-9]+){3}""")

        fun parseMajor(version: String?): String? = version?.let {
            versionPattern.matchEntire(it)?.groupValues?.get(1)
        }
    }
}

private const val CHROME_STABLE_RELEASES_URL =
    "https://versionhistory.googleapis.com/v1/chrome/platforms/win/channels/stable/versions/all/releases" +
        "?filter=endtime%3Dnone%2Cfraction%3E0&order_by=version%20desc&page_size=1"

private fun downloadChromeStableMetadata(): String? = try {
    WebFetchDeadline.run { deadline ->
        val connection = NetworkApi.createConnection(CHROME_STABLE_RELEASES_URL, minOf(2_000, deadline.remainingMillis()))
        try {
            deadline.attach(connection)
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "AdvancedBiometricPromptCompat")
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return@run null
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
        WebFetchDeadline.run { WebView.getCurrentWebViewPackage()?.versionName }
    } catch (_: RuntimeException) {
        null
    } catch (_: LinkageError) {
        null
    }
}
