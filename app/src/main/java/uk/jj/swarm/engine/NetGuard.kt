package uk.jj.swarm.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import uk.jj.swarm.Prefs
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Swarm 1.5.5: in Strict mode, searching, saved searches, RSS feeds, the hidden page loader and the built-in browser
 * wait for a VPN too, like downloads always have.
 */
object WebGate {
    /** Thrown inside a web request that Strict mode doesn't allow right now. */
    class Blocked(why: String) : IOException(why)

    /** Why web requests can't go out right now, or null when they can. */
    fun reason(): String? = try { if (Prefs.vpnMode == 2 && !Net.vpn) "Strict mode is on and no VPN is connected" else null } catch (e: Throwable) { null }

    /** "Searching is paused: …" and the like, for messages. */
    fun message(what: String): String? = reason()?.let { "$what paused: ${it.replaceFirstChar { c -> c.lowercase() }}. Connect your VPN and try again." }

    /** For OkHttp: refuses a request that Strict mode doesn't allow. */
    val interceptor = okhttp3.Interceptor { chain -> reason()?.let { throw Blocked(it) }; chain.proceed(chain.request()) }
}

/**
 * Swarm 1.5.5: spots a "VPN" that doesn't hide your IP address. Ad blockers, firewalls and traffic monitors use
 * Android's VPN slot too, but your traffic still leaves from your own address. Swarm notes the internet provider it
 * sees without a VPN (one look-up at ipinfo.io when the network changes) and, when a VPN connects, looks once more
 * through the VPN. If the address or provider is the same, the VPN is treated as no VPN and a notification says why.
 */
object VpnCheck {
    /** 0 not checked yet, 1 hides your address, 2 doesn't hide it, 3 couldn't tell. */
    @Volatile var state = 0; internal set
    val leaky: Boolean get() = state == 2
    @Volatile private var lastKey: String? = null
    @Volatile private var ctx: Context? = null
    private const val ID = 7702

    private val plain: OkHttpClient by lazy { OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).proxy(Proxy.NO_PROXY).build() }

    fun attach(c: Context) { ctx = c.applicationContext }

    /** Called by [Net] on every network change. [vpnRaw] is true when any VPN-type app is on. */
    fun seen(cm: ConnectivityManager, vpnRaw: Boolean, n: Network?, connected: Boolean) {
        val key = if (n == null || !connected) "none" else "$vpnRaw/$n"
        if (key == lastKey) return
        lastKey = key
        if (!vpnRaw) { state = 0; cancel() }
        if (n == null || !connected) return
        if (Prefs.vpnMode == 0) return
        if (vpnRaw) state = 0
        thread(name = "swarm-vpn-check", isDaemon = true) {
            try { if (vpnRaw) checkVpn(cm, n) else baseline(cm, n) } catch (e: Throwable) { if (vpnRaw) state = 3 }
        }
    }

    private class Seen(val ip: String, val org: String)

    private fun lookUp(n: Network): Seen? {
        val c = plain.newBuilder().socketFactory(n.socketFactory).dns(object : okhttp3.Dns { override fun lookup(hostname: String) = n.getAllByName(hostname).toList() }).build()
        val body = c.newCall(Request.Builder().url("https://ipinfo.io/json").build()).execute().use { if (it.isSuccessful) it.body?.string() else null } ?: return null
        val o = JSONObject(body)
        val ip = o.optString("ip"); if (ip.isBlank()) return null
        return Seen(ip, o.optString("org").trim().substringBefore(' ').uppercase())
    }

    private fun kind(cm: ConnectivityManager, n: Network): String? {
        val caps = cm.getNetworkCapabilities(n) ?: return null
        return when { caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"; caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"; caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "eth"; else -> null }
    }

    private fun baseline(cm: ConnectivityManager, n: Network) {
        val k = kind(cm, n) ?: return
        val s = lookUp(n) ?: return
        Prefs.setQuiet("ipSeen_$k", "${s.ip}|${s.org}|${System.currentTimeMillis()}")
    }

    private fun checkVpn(cm: ConnectivityManager, vpnNet: Network) {
        val under = try {
            @Suppress("DEPRECATION") cm.allNetworks.filter { it != vpnNet }.mapNotNull { m -> cm.getNetworkCapabilities(m)?.let { m to it } }
                .filter { (_, c) -> !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }
                .sortedByDescending { (_, c) -> if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) 2 else if (c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) 1 else 0 }
                .firstOrNull()?.first
        } catch (e: Exception) { null }
        val k = under?.let { kind(cm, it) }
        val before = k?.let { Prefs.getS("ipSeen_$it", "") }?.split('|')?.takeIf { it.size == 3 && (it[2].toLongOrNull() ?: 0) > System.currentTimeMillis() - 30L * 86400000 }
        val now = lookUp(vpnNet)
        state = when {
            now == null || before == null -> 3
            now.ip == before[0] || (now.org.isNotBlank() && now.org == before[1]) -> 2
            else -> 1
        }
        Net.refresh()
        if (state == 2) ctx?.let { Notify.alert(it, ID, "Your VPN app isn't hiding your IP address",
            "It may be an ad blocker, firewall or traffic monitor rather than a VPN. Other people in a swarm would still see your own address, so Swarm is treating it as no VPN.") }
    }

    private fun cancel() { try { ctx?.getSystemService(android.app.NotificationManager::class.java)?.cancel(ID) } catch (e: Exception) { } }
}

/** Swarm 1.5.5: plain (http) web addresses that leave the home network can be read by the Wi-Fi provider or ISP. */
object PlainHttp {
    fun risky(url: String): Boolean {
        val u = url.trim()
        if (!u.startsWith("http://", true)) return false
        val host = try { android.net.Uri.parse(u).host?.lowercase() } catch (e: Exception) { null } ?: return true
        return !isLocal(host)
    }

    fun isLocal(host: String): Boolean {
        if (host == "localhost" || host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".home.arpa")) return true
        val p = host.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4 || host.count { it == '.' } != 3) return false
        return p[0] == 10 || p[0] == 127 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31) || (p[0] == 169 && p[1] == 254)
    }

    fun httpsWorks(url: String): String? {
        val s = "https://" + url.trim().substring(7)
        return try {
            uk.jj.swarm.search.Http.client.newCall(Request.Builder().url(s).header("User-Agent", uk.jj.swarm.search.Http.UA).build()).execute().use { if (it.code in 200..499) s else null }
        } catch (e: Exception) { null }
    }

    const val WARNING = "This address starts with http://, so it isn't encrypted. Your Wi-Fi provider or internet provider can see what you search for through it (or your VPN company, with a VPN on). Use https:// if the site has it."
}
