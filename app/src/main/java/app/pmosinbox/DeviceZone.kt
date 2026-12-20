package app.pmosinbox

import java.net.HttpURLConnection
import java.util.TimeZone

/**
 * The device's time zone name, sent to the paired laptop with every request so reminders and times follow the owner
 * when he travels (Switchboard 1.3). Only the IANA zone name (for example "Asia/Kuala_Lumpur") is sent, never a
 * location: Android sets the zone itself from the network when the phone lands, and the laptop keeps only the name
 * and the time it was reported.
 */
object DeviceZone {
    const val HEADER = "X-Switchboard-TZ"
    private val ZONE = Regex("^[A-Za-z][A-Za-z0-9_+\\-]{0,30}(/[A-Za-z0-9_+\\-]{1,30}){0,2}$")

    /** The current zone id, or null when it is not a plain IANA name. Read on each call: Android resets the
     *  default zone in running apps when the phone's zone changes. */
    fun current(): String? = TimeZone.getDefault().id.takeIf { ZONE.matches(it) }

    /** This build's versionName and versionCode ("1.9.1 (30)"), sent with every request from 1.9.1 so CoS reads
     *  which Switchboard each device runs before it asks the owner to update (rt-a32bc52d3de3). */
    const val VERSION_HEADER = "X-Switchboard-Version"

    fun version(name: String = BuildConfig.VERSION_NAME, code: Int = BuildConfig.VERSION_CODE): String = "$name ($code)"

    fun addTo(conn: HttpURLConnection) {
        current()?.let { conn.setRequestProperty(HEADER, it) }
        conn.setRequestProperty(VERSION_HEADER, version())
    }
}
