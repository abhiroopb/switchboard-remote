package app.pmosinbox

/**
 * The four notification channels (Switchboard 2.0.0, rt-624f8eaf02a3), each with its own row in Android's settings. The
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
    URGENT("urgent2", "urgent", "Urgent", "Approvals and things that can't wait.", 4, listOf(0, 400, 200, 400), "urgent"),
    NEEDS("needs2", "needs_you", "Needs you", "A worker or CoS needs your answer.", 4, folded = "need you"),
    BRIEFINGS("briefings2", "briefings", "Briefings", "The morning and evening briefing.", 3, folded = "briefings"),
    QUIET("quiet2", "quiet", "Quiet", "Finished tasks and news. No sound.", 2, folded = "finished");

    val group: String get() = "app.pmosinbox.$word"
    /** The fold's own notification id. 10 and 11 were the two folds before 2.0.0. */
    val foldId: Int get() = 10 + ordinal

    /** An answer may be needed, so a tap with no card opens the Inbox. */
    val asks: Boolean get() = this == URGENT || this == NEEDS

    companion object {
        /** The channels before 2.0.0, removed on update. */
        val OLD = listOf("asks", "done")

        /** The laptop's word, or for a laptop that sends none (or one this app doesn't know), the push's priority. */
        fun of(word: String, priority: String): PushChannel =
            values().firstOrNull { it.word == word } ?: if (priority == "high") NEEDS else QUIET
    }
}
