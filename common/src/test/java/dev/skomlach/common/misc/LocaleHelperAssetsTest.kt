package dev.skomlach.common.misc

import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 29, 33, 35])
class LocaleHelperAssetsTest {
    @Test fun attachingTwiceLeavesTheHostsAssetsReadable() {
        val application = RuntimeEnvironment.getApplication()
        val assets = application.assets
        repeat(2) { LocaleHelper.onAttach(application) }
        assertSame(assets, application.assets)
        assets.open("devices/THIRD_PARTY_NOTICES.md").use { assertTrue(it.read() >= 0) }
    }
}
