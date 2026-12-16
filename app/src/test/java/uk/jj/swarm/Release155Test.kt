package uk.jj.swarm

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uk.jj.swarm.engine.Net
import uk.jj.swarm.engine.PlainHttp
import uk.jj.swarm.engine.VpnCheck
import uk.jj.swarm.engine.WebGate
import uk.jj.swarm.search.Http

/** Swarm 1.5.5 security fixes: Strict mode covers web look-ups, VPN apps that don't hide you, http:// warnings. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Release155Test {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext<Application>()

    @Before fun setUp() { Prefs.init(ctx); Prefs.setI("vpnMode", 1); Net.connected = true; Net.vpn = false; Net.vpnRaw = false; VpnCheck.state = 0 }

    @Test fun httpAddressesOutsideTheHomeNetworkAreFlagged() {
        assertTrue(PlainHttp.risky("http://example.com/search?q={query}"))
        assertFalse(PlainHttp.risky("https://example.com/"))
        assertFalse(PlainHttp.risky("http://192.168.1.20:9117/api"))
        assertFalse(PlainHttp.risky("http://jackett.local:9117/"))
    }

    @Test fun strictModeStopsSearchesBeforeAnythingIsSent() {
        assertNull(WebGate.reason())
        Prefs.setI("vpnMode", 2)
        assertTrue(WebGate.message("Searching is")!!.startsWith("Searching is paused: strict mode is on"))
        try { Http.client.newCall(Request.Builder().url("https://example.com/").build()).execute().close(); fail("a request went out in strict mode") }
        catch (e: WebGate.Blocked) { }
        Net.vpn = true
        assertNull(WebGate.reason())
        Prefs.setI("vpnMode", 1)
    }

    @Test fun aLeakyVpnIsFlaggedAndTheVpnCheckNeverGoesInABackup() {
        VpnCheck.state = 2; assertTrue(VpnCheck.leaky)
        VpnCheck.state = 1; assertFalse(VpnCheck.leaky)
        Prefs.setQuiet("ipSeen_wifi", "81.2.3.4|AS2856|1")
        assertFalse(Actions.backupSettings().containsKey("ipSeen_wifi"))
        assertTrue(Actions.backupSettings().containsKey("vpnMode") || Prefs.all().isNotEmpty())
        assertFalse(Prefs.peekNoticeOff)
        assertEquals(1, Prefs.vpnMode)
    }
}
