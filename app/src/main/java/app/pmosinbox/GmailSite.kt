package app.pmosinbox

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/**
 * The one way out of Switchboard to Gmail (rt-3f4f377b341a). Abhi, Wed Dec 30 2026: "Have "Open in Gmail" just open the Gmail app
 * (don't show 2 options) and then make sure it actually opens the real email". The email's own address goes to the Gmail app by
 * name, so no list of apps shows. Which addresses the app follows to one email is the app's own choice: it documents no way in to a
 * message, a thread or a draft for other apps, and it opens its inbox for an address it doesn't follow (the build 40 note has the
 * check). A phone without the app gets the email on Gmail's website. The email itself always shows in its card.
 */
object GmailSite {
    const val NONE = "Gmail didn't open on this phone."

    /** The Gmail app at `url`, else its front door, else the browser. False: not a Gmail address, or nothing took it. */
    fun open(activity: Activity, url: String): Boolean {
        val safe = MailLogic.safeLink(url)
        if (safe.isEmpty()) return false
        fun go(intent: Intent?): Boolean = try { if (intent == null) false else { activity.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } } catch (e: Exception) { false }
        fun view(pkg: String) = Intent(Intent.ACTION_VIEW, Uri.parse(safe)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(pkg)
        return go(view(NudgesLogic.GMAIL_APP)) || go(activity.packageManager.getLaunchIntentForPackage(NudgesLogic.GMAIL_APP)) || go(browser(activity)?.let(::view))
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
