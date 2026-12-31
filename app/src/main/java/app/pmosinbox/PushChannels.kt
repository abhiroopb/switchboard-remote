package app.pmosinbox

/**
 * The five notification channels (Switchboard 2.0.0, rt-624f8eaf02a3), each with its own row in Android's settings. The
 * laptop names one on every push and keeps its own quiet hours. The ids are new, since Android never lets an app raise
 * the sound of a channel it already made. Pure, so it is unit tested; InboxWatchService makes the channels from it.
 */
enum class PushChannel(
    val id: String,
    /** The laptop's word for it, in an event's `channel`. */
    val word: String,
    val title: String,
    val about: String,
    /** Android's importance: 4 pops up with sound, 3 sounds, 2 is silent. */
    val importance: Int,
    /** The buzz, in ms off and on, or empty for Android's own. */
    val buzz: List<Long> = emptyList(),
    /** How its fold counts: "3 need you". */
    val folded: String,
) {
    /** The only one that may pass Do Not Disturb (the owner's pick, Dec 22 2026). Android leaves that switch to him:
     *  Settings opens it (SettingsActivity.wakeRow), and the app never asks for it. What counts is the laptop's
     *  push-channels.json. */
    WAKE("wake2", "wake", "Wake me", "Home alarms, travel you must act on now, money or an account at risk, and CoS or the laptop down.", 4,
        listOf(0, 600, 200, 600, 200, 600), "to act on now"),
    URGENT("urgent2", "urgent", "Urgent", "Approvals and things that can't wait.", 4, listOf(0, 400, 200, 400), "urgent"),
    NEEDS("needs2", "needs_you", "Needs you", "A worker or CoS needs your answer.", 4, folded = "need you"),
    BRIEFINGS("briefings2", "briefings", "Briefings", "The morning and evening briefing.", 3, folded = "briefings"),
    QUIET("quiet2", "quiet", "Quiet", "Finished tasks and news. No sound.", 2, folded = "finished"),
    /** Build 40: a worker or CoS stopped on a permission prompt at the laptop. Its own sound (res/raw/prompt.wav) and buzz, and Do Not
     *  Disturb holds it back like the others. Its alerts never fold: each is taken down when its prompt closes (PromptAlerts). */
    PROMPTS("prompts1", "prompt", "Permission prompts", "Work has stopped until a prompt at the laptop is answered.", 4,
        listOf(0, 150, 100, 150, 100, 150), "prompts");

    val group: String get() = "app.pmosinbox.$word"
    /** The fold's own notification id. 10 and 11 were the two folds before 2.0.0. */
    val foldId: Int get() = 10 + ordinal

    /** An answer may be needed, so a tap with no card opens the Inbox. */
    val asks: Boolean get() = this == WAKE || this == URGENT || this == NEEDS || this == PROMPTS

    companion object {
        /** The channels before 2.0.0, removed on update. */
        val OLD = listOf("asks", "done")

        /** Settings' "Test buzz": what the test says, and what to check when it doesn't sound. */
        const val TEST_TITLE = "Test from Switchboard"
        fun testBody(c: PushChannel): String =
            if (c == QUIET) "${c.title} makes no sound, so this only shows here." else "This is how ${c.title} sounds and buzzes."

        /** Why a test can be silent, or "" when nothing on the phone holds it back. `level` is the channel's importance as
         *  the owner left it in Android's settings. */
        fun testNote(c: PushChannel, allowed: Boolean, level: Int, dnd: Boolean, silent: Boolean,
                     passes: Boolean = false): String = when {
            !allowed -> "Notifications are off for Switchboard. Tap Notifications above to turn them on."
            level == 0 -> "${c.title} is off in Android's settings. Tap Notifications above to turn it on."
            c == QUIET -> ""
            level < 3 -> "${c.title} is set to silent in Android's settings. Tap Notifications above to change it."
            // Android calls the phone silent whenever Do Not Disturb is on, so that isn't asked here.
            dnd -> if (passes) "Do Not Disturb is on, and ${c.title} gets through it." else "Do Not Disturb is on, so it won't sound."
            silent -> "The phone is on silent, so it won't sound."
            else -> ""
        }

        /** The line under Settings' "Wake me through Do Not Disturb". */
        fun wakeLine(passes: Boolean): String =
            if (passes) "On. Only Wake me alerts get through: home alarms, travel, money or an account at risk, and CoS or the laptop down."
            else "Off. Tap, then turn on Override Do Not Disturb. Only Wake me alerts will get through."

        /** The laptop's word, or for a laptop that sends none (or one this app doesn't know), the push's priority. */
        fun of(word: String, priority: String): PushChannel =
            values().firstOrNull { it.word == word } ?: if (priority == "high") NEEDS else QUIET
    }
}
