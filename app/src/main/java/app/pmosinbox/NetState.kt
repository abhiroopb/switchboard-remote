package app.pmosinbox

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.PowerManager
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Whether the phone has a network of its own, and whether battery saver is on (rt-3394c3667ffb). One per app process,
 * shared by the background watch, the open app's feeds, the phone feed and the outbox. The rules are in NetPolicy.
 *
 * One network callback for the process, for networks with internet that are not a VPN: with Tailscale on, the default
 * network is the VPN, which looks up with no signal underneath. Android reports each network as it comes, as its
 * capabilities change (validated, suspended), and as it goes; nothing here polls or holds a timer.
 */
class NetState private constructor(private val app: Context) {

    companion object {
        @Volatile private var one: NetState? = null

        fun get(context: Context): NetState = one ?: synchronized(this) {
            one ?: NetState(context.applicationContext).also { one = it; it.start() }
        }
    }

    private val links = ConcurrentHashMap<Network, NetPolicy.Link>()
    @Volatile private var known = false
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val monitor = Object()

    private fun link(c: NetworkCapabilities) = NetPolicy.Link(
        internet = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
        validated = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        suspended = Build.VERSION.SDK_INT >= 28 && !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED),
    )

    @Suppress("DEPRECATION")   // allNetworks: the one call that lists every network on API 26 to 36
    private fun start() {
        val cm = try { app.getSystemService(ConnectivityManager::class.java) } catch (e: Exception) { null } ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                links[network] = link(caps)
                changed()
            }
            override fun onLost(network: Network) {
                links.remove(network)
                vouched = false   // the network the laptop answered on may be the one that went
                changed()
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        try {
            cm.registerNetworkCallback(request, cb)
            // What is up now, so "no network at all" is known at once. Only networks the callback also tracks (not
            // restricted), and never over what the callback already reported (code review).
            cm.allNetworks.forEach { n ->
                val c = cm.getNetworkCapabilities(n)
                if (c != null && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)) links.putIfAbsent(n, link(c))
            }
            known = true
        } catch (e: Exception) {
            links.clear()
            known = false   // nothing known: NetPolicy.online says online, so Switchboard works as before
        }
    }

    private fun changed() {
        synchronized(monitor) { monitor.notifyAll() }
        listeners.forEach { try { it() } catch (e: Exception) { } }
    }

    /**
     * The laptop answered (code review): the phone is online whatever Android's own check says, until a network goes.
     * A Wi-Fi Android never validates (a hotel login it half-finished, a network that blocks Google's check) can still
     * reach the laptop over Tailscale, and must not leave Switchboard waiting for a network it already has.
     */
    fun reached() {
        if (vouched) return
        vouched = true
        changed()
    }

    @Volatile private var vouched = false

    /** True when the phone has a validated, unsuspended network of its own, the laptop answered since the last network
     *  went, or nothing could be read. */
    fun online(): Boolean = NetPolicy.online(links.values, known, vouched)

    /** The networks usable now, to tell a network that came back from a signal or bandwidth update on the same one. */
    fun usable(): Set<Network> = links.filterValues(NetPolicy::usable).keys.toSet()

    /** True when battery saver is on. */
    fun saver(): Boolean = try {
        app.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
    } catch (e: Exception) {
        false
    }

    /** Runs on Android's network thread at every change (a network came, went, or was validated). Keep it short. */
    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }

    /** Blocks until the phone is online or `ms` has passed. Returns whether it is online. */
    fun awaitOnline(ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        synchronized(monitor) {
            while (!online()) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) break
                monitor.wait(left)
            }
        }
        return online()
    }
}
