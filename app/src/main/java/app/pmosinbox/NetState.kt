package app.pmosinbox

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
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

        /** Seeded networks the callback has not confirmed by then are dropped (code review: one lost in between). */
        private const val SEED_CONFIRM_MS = 10_000L
    }

    private val links = ConcurrentHashMap<Network, NetPolicy.Link>()
    /** Networks known only from the start-up list, not yet reported by the callback. */
    private val seedOnly = ConcurrentHashMap.newKeySet<Network>()
    @Volatile private var known = false
    /** The laptop answered on the networks up now (see reached). */
    @Volatile private var vouched = false
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val monitor = Object()

    private fun link(c: NetworkCapabilities) = NetPolicy.Link(
        internet = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
        validated = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        suspended = Build.VERSION.SDK_INT >= 28 && !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED),
    )

    /** The networks the callback's request matches: not restricted and trusted (code review). The VCN capability is
     *  not in the public SDK; a seeded network the callback never confirms is dropped after SEED_CONFIRM_MS anyway. */
    private fun tracked(c: NetworkCapabilities): Boolean =
        !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED) &&
            c.hasCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED)

    @Suppress("DEPRECATION")   // allNetworks: the one call that lists every network on API 26 to 36
    private fun start() {
        val cm = try { app.getSystemService(ConnectivityManager::class.java) } catch (e: Exception) { null } ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                seedOnly.remove(network)
                val now = link(caps)
                val before = links.put(network, now)
                // A network that lost Android's check or was suspended (a lift, a tunnel) takes back the laptop's word:
                // the answer it gave came before that. One that was never validated keeps it (code review).
                if (before != null && ((before.validated && !now.validated) || (!before.suspended && now.suspended))) unvouch()
                changed()
            }
            override fun onLost(network: Network) {
                seedOnly.remove(network)
                links.remove(network)
                unvouch()   // the network the laptop answered on may be the one that went
                changed()
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        try {
            cm.registerNetworkCallback(request, cb)
            // What is up now, so "no network at all" is known at once. Only networks the callback also tracks, never
            // over what it already reported, and dropped unless it confirms them within SEED_CONFIRM_MS (code review).
            cm.allNetworks.forEach { n ->
                val c = cm.getNetworkCapabilities(n)
                if (c != null && tracked(c)) {
                    // Marked first, so a callback that lands in between always confirms it (code review).
                    seedOnly.add(n)
                    if (links.putIfAbsent(n, link(c)) != null) seedOnly.remove(n)
                }
            }
            known = true
            if (seedOnly.isNotEmpty()) Handler(Looper.getMainLooper()).postDelayed({
                val stale = seedOnly.toList()
                if (stale.isNotEmpty()) {
                    stale.forEach { links.remove(it); seedOnly.remove(it) }
                    changed()
                }
            }, SEED_CONFIRM_MS)
        } catch (e: Exception) {
            links.clear()
            seedOnly.clear()
            known = false   // nothing known: NetPolicy.online says online, so Switchboard works as before
        }
    }

    private fun changed() {
        synchronized(monitor) { monitor.notifyAll() }
        listeners.forEach { try { it() } catch (e: Exception) { } }
    }

    /**
     * The laptop answered (code review): a Wi-Fi Android never validates (a hotel login it half-finished, a network
     * that blocks Google's check) can still reach the laptop over Tailscale, and must not leave Switchboard waiting for
     * a network it already has. It counts until a network goes, loses Android's check or is suspended, and only while a
     * network is up at all (NetPolicy.online).
     */
    fun reached() {
        if (vouched) return
        // An answer to a request sent before a network lost its check or went must not undo that (code review).
        if (android.os.SystemClock.elapsedRealtime() - unvouchedAt < NetPolicy.IN_FLIGHT_MS) return
        vouched = true
        changed()
    }

    @Volatile private var unvouchedAt = -NetPolicy.IN_FLIGHT_MS

    private fun unvouch() {
        vouched = false
        unvouchedAt = android.os.SystemClock.elapsedRealtime()
    }

    /** True when the phone has a validated, unsuspended network of its own, the laptop answered on the networks up
     *  now, or nothing could be read. */
    fun online(): Boolean = NetPolicy.online(links.values, known, vouched)

    /** A network is up that Android has not validated: worth one try now and then, since it may still reach the laptop. */
    fun maybe(): Boolean = known && links.values.any(NetPolicy::present)

    /** The networks usable now, to tell a network that came back from a signal or bandwidth update on the same one. */
    fun usable(): Set<Network> = links.filterValues(NetPolicy::usable).keys.toSet()

    /** True when battery saver is on. */
    fun saver(): Boolean = try {
        app.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
    } catch (e: Exception) {
        false
    }

    /** Runs on Android's network thread at every change (a network came, went, or was validated). Keep it short. */
    fun listen(l: () -> Unit) { listeners.addIfAbsent(l) }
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
