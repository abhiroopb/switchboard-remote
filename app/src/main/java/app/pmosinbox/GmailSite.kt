package app.pmosinbox

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/**
 * The one way out of Switchboard to Gmail (rt-3f4f377b341a). Abhi, Wed Dec 30 2026: "Have "Open in Gmail" just open the Gmail app
 * (don't show 2 options) and then make sure it actually opens the real email". The Gmail app can't: on his phone (Thu Dec 31 2026) it
 * opened its inbox for every address of an email it was given. So he picked Gmail's website in Brave for the one button. Brave gets
 * the address by name, and a phone without it uses its own browser, never the Gmail app. The email itself always shows in its card.
 */
object GmailSite {
    const val NONE = "Gmail didn't open on this phone."

    const val BRAVE = "com.brave.browser"

    /** The email at `url` in Brave, else in the phone's browser. False: not a Gmail address, or nothing took it. */
    fun open(activity: Activity, url: String): Boolean {
        val safe = MailLogic.safeLink(url)
        if (safe.isEmpty()) return false
        fun go(pkg: String): Boolean = try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safe)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
        } catch (e: Exception) { false }
        return go(BRAVE) || browser(activity)?.let(::go) == true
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
}
