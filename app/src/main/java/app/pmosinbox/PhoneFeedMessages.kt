package app.pmosinbox

import android.app.Notification
import android.os.Bundle

/**
 * When the messages on one chat notification were sent (Switchboard 2.0.1, rt-13b5e627af48). One notification can hold
 * several, and the record gets the words of the newest only, so the times show when one was never recorded. Only the times
 * are read here: never who sent a message or what it says.
 */
object PhoneFeedMessages {
    /** The time of each message, or null when the app lists none, leaves a time out, or Android gave no answer. */
    fun times(extras: Bundle?): List<Long>? = try {
        @Suppress("DEPRECATION")
        extras?.getParcelableArray(Notification.EXTRA_MESSAGES)?.filterIsInstance<Bundle>()?.map { it.getLong("time") }
            ?.takeIf { all -> all.isNotEmpty() && all.all { it > 0L } }
    } catch (e: Exception) { null }
}
