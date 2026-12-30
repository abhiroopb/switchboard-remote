package app.pmosinbox

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/**
 * The ways out of Switchboard to Gmail: its website in the phone's browser, and the app's inbox (rt-cf19fb9d5169). Abhi, Thu Dec 24
 * 2026: "Clicking open in Gmail just takes me to the Gmail app and not the actual email". The Gmail app opens one message
 * only for apps Google signed, so a mail.google.com link handed to it, or to Android to choose, ends at its inbox.
 * The email itself shows in its card (MailPane) or in MailActivity, and these are second steps.
 */
object GmailSite {
    const val NO_BROWSER = "No browser on this phone to open it."

    /** Opens `url` in a browser, never the Gmail app. False: not a Gmail address, or no browser took it. */
    fun open(activity: Activity, url: String): Boolean {
        val safe = MailLogic.safeLink(url)
        if (safe.isEmpty()) return false
        return try {
            val pkg = browser(activity) ?: return false
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safe)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(pkg))
            true
        } catch (e: Exception) { false }
    }

    /** Only an app that calls itself a browser, the default one first (security review, 1.9.1). */
    fun browser(activity: Activity): String? {
        val pm = activity.packageManager
        val browsers = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER), 0)
            .map { it.activityInfo.packageName }
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/")).addCategory(Intent.CATEGORY_BROWSABLE)
        val default = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        return MailLogic.browser(browsers, default)
    }

    /** The Gmail app's own front door, in this profile: its inbox. No email's address goes with it. */
    private fun app(activity: Activity): Intent? = activity.packageManager.getLaunchIntentForPackage(NudgesLogic.GMAIL_APP)
    fun hasApp(activity: Activity): Boolean = app(activity) != null
    fun openApp(activity: Activity): Boolean = try { app(activity)?.let { activity.startActivity(it); true } ?: false } catch (e: Exception) { false }
}
