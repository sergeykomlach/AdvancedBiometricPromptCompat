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

package dev.skomlach.common.network

import android.net.TrafficStats
import android.net.Network
import dev.skomlach.common.misc.ExecutorHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import java.io.EOFException
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.ByteBuffer
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

object NetworkApi {
    fun isWebUrl(u: String): Boolean {
        var url = u
        if (url.isEmpty()) return false
        url = url.lowercase(Locale.ROOT)
        //Fix java.lang.RuntimeException: utext_close failed: U_REGEX_STACK_OVERFLOW
        val slash = url.indexOf("/")
        if (slash > 0 && slash < url.indexOf("?")) {
            url = url.substring(0, url.indexOf("?"))
        }
        return (url.startsWith("http://") || url.startsWith("https://")) && android.util.Patterns.WEB_URL.matcher(
            url
        ).matches()
    }

    /** Shared automatically checked Internet state, also used by hasInternet/listeners. */
    val networkState: StateFlow<NetworkState>
        get() = Connection.networkState

    /** Reads current OS route metadata synchronously. Internet reachability is measured separately. */
    fun refreshNetworkState(): NetworkState = Connection.refreshAndGetState()

    /** Raw Android route metadata, independent of the active Internet verdict. */
    val osNetworkState: StateFlow<NetworkState> get() = Connection.osNetworkState

    /** Optional app-wide override for networks restricting the default public check hosts. */
    fun setInternetCheckEndpoints(endpoints: List<String>) {
        setInternetCheckEndpoints(endpoints, trustCustomServerTime = false)
    }

    /**
     * Set the connectivity probes and optionally trust all listed HTTPS servers for time.
     * Enable only for hosts whose Date headers you trust. Built-in hosts remain trusted
     * while selected. No additional requests are made to obtain time.
     */
    @Synchronized
    fun setInternetCheckEndpoints(endpoints: List<String>, trustCustomServerTime: Boolean) {
        val changed = InternetProbeConfiguration.setEndpoints(endpoints, trustCustomServerTime)
        Connection.internetCheckConfigurationChanged(changed)
    }

    /** Raw OS state for a selected Network. Missing route metadata is read before returning. */
    fun networkStateFor(network: Network): StateFlow<NetworkState> = Connection.stateForNetwork(network)

    private data class RoutedCheck(val states: StateFlow<NetworkState>, val checker: NetworkReachability)
    private val networkChecks = LinkedHashMap<Network, RoutedCheck>()
    private val probeReads = NetworkProbeReads(CoroutineScope(SupervisorJob() + Dispatchers.IO), 4)

    private fun checkerFor(network: Network): RoutedCheck {
        val states = Connection.stateForNetwork(network)
        return synchronized(networkChecks) {
            val current = networkChecks[network]?.takeIf { it.states === states }
            val routed = current ?: RoutedCheck(states, NetworkReachability(states, {
                val refreshed = Connection.stateForNetwork(network)
                if (refreshed === states) refreshed.value else states.value
            }, ExecutorHelper.scope)).also { networkChecks[network] = it }
            if (networkChecks.size > 16) networkChecks.remove(networkChecks.keys.first())
            routed
        }
    }

    private val reachability by lazy {
        NetworkReachability(Connection.osNetworkState, Connection::refreshAndGetOsState, ExecutorHelper.scope)
    }

    /**
     * Opt-in endpoint check, separate from OS connectivity and authentication policy.
     * Reuse a probe instance for request deduplication/cache reuse. The application's probe
     * must provide non-blocking start/cancel methods and use its normal HTTP/TLS policy.
     * HTTP 401/403/5xx remain REACHABLE with their status code; callers handle authorization.
     * The timeout includes reading network policy, waiting for Android listeners, and refreshing
     * route metadata. Cancelling the last waiter,
     * a timeout with no remaining waiters, or a route change cancels the underlying probe.
     */
    suspend fun probeReachability(
        endpoint: String,
        probe: EndpointProbe,
        timeoutMillis: Long = 5_000L,
        cacheMillis: Long = 10_000L
    ): ReachabilityResult = probeReachabilityOnRoute(endpoint, probe, null, timeoutMillis, cacheMillis)

    /**
     * Check an explicitly routed request. The probe must use this same Network for sockets
     * and DNS; the library neither binds the process nor bypasses its VPN automatically.
     * A Network obtained from Android is unusable after its onLost event.
     */
    suspend fun probeReachability(
        endpoint: String,
        probe: EndpointProbe,
        network: Network,
        timeoutMillis: Long = 5_000L,
        cacheMillis: Long = 10_000L
    ): ReachabilityResult = probeReachabilityOnRoute(endpoint, probe, network, timeoutMillis, cacheMillis)

    private suspend fun probeReachabilityOnRoute(
        endpoint: String,
        probe: EndpointProbe,
        network: Network?,
        timeoutMillis: Long,
        cacheMillis: Long
    ): ReachabilityResult {
        require(timeoutMillis in 1..60_000L) { "Probe timeout must be between 1 and 60000 ms" }
        var routedState: StateFlow<NetworkState>? = null
        return checkReachabilityWithinDeadline(
            timeoutMillis, Connection::awaitNetworkListeners,
            networkState = { if (network == null) Connection.osNetworkState.value else routedState?.value },
            isNetworkEnabled = { probeReads.await { LibraryNetworkPolicy.networkEnabled } },
            requestedNetworkId = network?.networkHandle
        ) {
            val checker: NetworkReachability
            val route: NetworkState
            if (network == null) {
                checker = reachability
                route = probeReads.await(Connection::refreshAndGetOsState)
            } else {
                val routed = probeReads.await { checkerFor(network) }
                routedState = routed.states
                checker = routed.checker
                route = routed.states.value
            }
            // The shared probe keeps its configured timeout. This caller stops waiting at its own deadline.
            checker.check(endpoint, probe, timeoutMillis, cacheMillis, route)
        }
    }

    /**
     * Cached measured Internet availability. Once manifest policy is resolved and the shared
     * monitor is initialized, repeated reads perform no Android service/DNS/socket I/O.
     * A failed policy lookup is retried on later reads. Callbacks and watchdogs update the verdict.
     * Wake, route changes and ongoing checks retain the last confirmed result.
     * Two failed/stalled checks confirm offline; one successful check confirms online.
     * Before the first conclusive verdict the Boolean result is false (CHECKING).
     */
    fun hasInternet(): Boolean {
        return Connection.isConnection
    }

    /** Refreshes OS route metadata and returns the latest confirmed Internet verdict. */
    fun refreshConnectionState(): Boolean {
        return Connection.refreshAndGetConnection()
    }

    /** Reads current route availability, including local-only, captive and blocked networks. */
    fun hasNetworkTransport(): Boolean {
        return Connection.hasNetworkTransport()
    }

    @Throws(Exception::class)
    fun createConnection(link: String?, timeout: Int): HttpURLConnection {
        require(!link.isNullOrBlank()) { "URL is empty" }
        val url = URL(link).toURI().normalize().toURL()
        require(url.protocol.equals("http", ignoreCase = true) ||
            url.protocol.equals("https", ignoreCase = true)
        ) {
            "Only HTTP(S) URLs are supported"
        }
        if (!LibraryNetworkPolicy.networkEnabled) throw IOException("Library network access is disabled")
        val conn = if (url.protocol.equals(
                "https",
                ignoreCase = true
            )
        ) url.openConnection() as HttpsURLConnection else url.openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = timeout
        conn.readTimeout = timeout
        TrafficStats.setThreadStatsTag(Thread.currentThread().id.toInt())
        return conn
    }

    @Throws(IOException::class)
    fun fastCopy(src: InputStream, dest: OutputStream) {
        if (src is FileInputStream && dest is FileOutputStream) {
            val inChannel = src.channel
            val size = inChannel.size()
            val outChannel = dest.channel
            var position: Long = 0
            while (position < size) {
                val transferred = inChannel.transferTo(position, size - position, outChannel)
                if (transferred == 0L) break
                position += transferred
            }
            if (position == size) return
            // A zero transfer can mean an unsupported fast path or a file that shrank.
            // Positional reads preserve the source cursor, as transferTo does.
            val bytes = ByteArray(minOf(size - position, MAX_COPY_BUFFER_SIZE.toLong()).toInt())
            while (position < size) {
                val length = minOf(size - position, bytes.size.toLong()).toInt()
                val count = inChannel.read(ByteBuffer.wrap(bytes, 0, length), position)
                if (count <= 0) throw EOFException("Source file stopped before the end of the copy")
                dest.write(bytes, 0, count)
                position += count
            }
            return
        }
        val size = src.available().takeIf { it > 0 } ?: 0
        val buffer = ByteArray(size.coerceIn(MIN_COPY_BUFFER_SIZE, MAX_COPY_BUFFER_SIZE))
        var bytesRead: Int
        while (src.read(buffer).also { bytesRead = it } != -1) {
            if (bytesRead == 0) {
                val next = src.read()
                if (next == -1) return
                dest.write(next)
            } else {
                dest.write(buffer, 0, bytesRead)
            }
        }
    }

    fun resolveUrl(baseUrl: String?, relativeUrl: String): String {
        try {
            return URI(baseUrl).resolve(relativeUrl).toString()
        } catch (ignore: Throwable) {
        }
        return relativeUrl
    }

    private const val MIN_COPY_BUFFER_SIZE = 8 * 1024
    private const val MAX_COPY_BUFFER_SIZE = 64 * 1024
}

internal suspend fun checkReachabilityWithinDeadline(
    timeoutMillis: Long,
    awaitNetworkListeners: suspend () -> Boolean,
    networkState: () -> NetworkState?,
    isNetworkEnabled: suspend () -> Boolean = { true },
    requestedNetworkId: Long? = null,
    check: suspend () -> ReachabilityResult
): ReachabilityResult {
    var timeoutStatus = ReachabilityStatus.UNKNOWN
    return withTimeoutOrNull(timeoutMillis) {
        if (!isNetworkEnabled()) return@withTimeoutOrNull ReachabilityResult(ReachabilityStatus.BLOCKED, NetworkState())
        if (!awaitNetworkListeners()) return@withTimeoutOrNull null
        timeoutStatus = ReachabilityStatus.TIMED_OUT
        check()
    } ?: ReachabilityResult(timeoutStatus, networkState() ?: NetworkState(networkId = requestedNetworkId))
}

/** A caller can stop waiting for Binder while the occupied slot stays reserved until Binder returns. */
internal class NetworkProbeReads(private val scope: CoroutineScope, parallelism: Int) {
    private val slots = Semaphore(parallelism)

    suspend fun <T> await(read: () -> T): T {
        slots.acquire()
        val worker = scope.async { read() }
        worker.invokeOnCompletion { slots.release() }
        return try {
            worker.await()
        } finally {
            worker.cancel()
        }
    }
}
