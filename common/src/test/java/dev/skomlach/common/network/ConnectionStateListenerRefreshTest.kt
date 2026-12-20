package dev.skomlach.common.network

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import dev.skomlach.common.contextprovider.AndroidContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class ConnectionStateListenerRefreshTest {
    @Test
    @Config(sdk = [29, 30])
    fun allNetworksRequestIncludesVpnAndRestrictedRoutes() {
        val request = allNetworksRequest()
        assertFalse(request.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
        assertFalse(request.hasCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED))
        assertFalse(request.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED))
        assertFalse(request.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
    }

    @Test
    fun explicitRefreshOnMainReturnsTheNewBoundRouteBeforeCallbacks() {
        val manager = AndroidContext.appContext.getSystemService(ConnectivityManager::class.java)
        val shadow = shadowOf(manager)
        shadow.setActiveNetworkInfo(null)
        val listener = ConnectionStateListener()
        listener.startListeners()
        try {
            assertSame(Looper.getMainLooper(), Looper.myLooper())
            assertFalse(listener.hasNetworkTransport())
            val vpn = ShadowNetwork.newInstance(33)
            val caps = ShadowNetworkCapabilities.newInstance()
            shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            shadow.setNetworkCapabilities(vpn, caps)
            manager.bindProcessToNetwork(vpn)

            val refreshed = listener.refreshForCaller()

            assertEquals(vpn.networkHandle, refreshed.networkId)
            assertTrue(refreshed.isVpn)
            assertTrue(listener.hasNetworkTransport())
            manager.bindProcessToNetwork(null)
            assertFalse(listener.hasNetworkTransport())
        } finally {
            manager.bindProcessToNetwork(null)
            listener.stopListeners()
        }
    }

    @Test
    fun explicitNetworkStateOnMainSeedsMissingMetadataBeforeReturning() {
        val manager = AndroidContext.appContext.getSystemService(ConnectivityManager::class.java)
        val wifi = ShadowNetwork.newInstance(44)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
        shadowOf(manager).setNetworkCapabilities(wifi, caps)
        val listener = ConnectionStateListener()
        listener.startListeners()
        try {
            assertSame(Looper.getMainLooper(), Looper.myLooper())
            val snapshot = listener.stateFor(wifi).value
            assertEquals(wifi.networkHandle, snapshot.networkId)
            assertEquals(NetworkAvailability.LOCAL_ONLY, snapshot.availability)
            assertEquals(setOf(NetworkCapabilities.TRANSPORT_WIFI), snapshot.transports)
        } finally {
            listener.stopListeners()
        }
    }
}
