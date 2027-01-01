package app.pmosinbox

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Messages that say they didn't send, and alerts of prompts that closed (build 40, rt-5400e1978211). Invented items. */
class UnsentTest {
    private val now = 1_797_000_000_000L
    private val hour = 3_600_000L
    private fun src(n: String) = java.io.File("src/main/java/app/pmosinbox/$n").readText().replace("\r\n", "\n")
    private fun item(state: String = OutboxLogic.NOT_SENT, at: Long = now - 7 * hour, note: String = "", tookAt: Long = 0) = OutboxLogic.Item(
        "abcdef0123456789", "cos", "/api/cos/send", JSONObject().put("text", "The garden gate is still open tonight").put("client_id", "abcdef0123456789"),
        "Message to CoS", "text", at, state, note, tookAt = tookAt)

    @Test fun onlyErrorsMeansAskFirst() {
        val last = OutboxLogic.MAX_ANSWERED_TRIES - 1
        for (code in listOf(502, 503, 429, 404, 403)) assertTrue("$code", (OutboxLogic.outcome(code, "", "", "", last) as OutboxLogic.Outcome.NotSent).unsure)
        assertFalse("a card that changed is a real no", (OutboxLogic.outcome(409, "gone", "", "", 0) as OutboxLogic.Outcome.NotSent).unsure)
        assertFalse((OutboxLogic.outcome(400, "", "Empty.", "", 0) as OutboxLogic.Outcome.NotSent).unsure)
        // It never claims the message didn't arrive when it can't know.
        val why = (OutboxLogic.outcome(502, "", "", "", last) as OutboxLogic.Outcome.NotSent).why
        assertTrue(why.contains("can't tell if this arrived") && why.contains("502"))
        val run = src("Outbox.kt").substringAfter("private fun run(").substringBefore("private fun sendOne(")
        assertTrue(run.contains("result.unsure) ask(item)") && run.indexOf("result.unsure) ask(item)") < run.indexOf("OutboxLogic.NOT_SENT; item.doneAt = now"))
    }

    @Test fun theLaptopsWordOnAnId() {
        (OutboxLogic.known(200, true, "ob1", now - hour) as OutboxLogic.Known.Yes).let { assertEquals("ob1", it.id); assertEquals(now - hour, it.at) }
        assertEquals(OutboxLogic.Known.No, OutboxLogic.known(200, false, "", 0))
        // An older laptop, an odd answer, no answer: nothing is claimed either way.
        for (k in listOf(OutboxLogic.known(404, null, "", 0), OutboxLogic.known(200, null, "", 0), OutboxLogic.known(200, "yes", "", 0), OutboxLogic.known(502, true, "", 0)))
            assertEquals(OutboxLogic.Known.Unsaid, k)
    }

    /** Build 40 asked by id alone: his first words had arrived, he edited the held message, and a yes dropped the edit. */
    @Test fun anEditIsNeverLostWhenItsFirstWordsHadArrived() {
        assertEquals(OutboxLogic.Known.Other, OutboxLogic.known(200, false, "", 0, other = true))
        assertTrue("a yes is for these very words", OutboxLogic.known(200, true, "ob1", 0) is OutboxLogic.Known.Yes)
        assertEquals("a laptop that goes by the id alone has said nothing about his edit", OutboxLogic.Known.Unsaid, OutboxLogic.known(200, true, "ob1", 0, same = false))
        assertEquals("its no still counts", OutboxLogic.Known.No, OutboxLogic.known(200, false, "", 0, same = false))
        assertEquals("too old for Send again, so the line never offers it", OutboxLogic.EDITED_STUCK, OutboxLogic.editNote("/api/cos/send", old = true))
        assertEquals(OutboxLogic.EDITED, OutboxLogic.editNote("/api/cos/send"))
        // The same hashes as inbox_server._words_hash (test_phone_console.py pins the first).
        fun hash(field: String, words: String) = OutboxLogic.wordsHash(JSONObject().put(field, words))
        assertEquals("56ff715f6727c9e1", hash("text", " Book  the\ntable "))
        assertEquals("56ff715f6727c9e1", hash("brief", "Book\u00a0the\u0085table"))
        assertEquals("bbae4fd722b924e9", hash("text", "Caf\u00e9 \u2026 done"))
        assertEquals("a button has no words", "e3b0c44298fc1c14", OutboxLogic.wordsHash(JSONObject().put("action", "x")))
        val box = src("Outbox.kt")
        assertTrue(box.substringAfter("private fun ask(").substringBefore("private fun enc(").let { it.contains("val words = OutboxLogic.wordsHash(item.body)") && it.contains("j.optString(\"words\") == words") })
        assertTrue("an edit made since the question stays", box.contains("if (words != null && item.text != words) return false"))
        // His tap sends it as a message of its own, with its pictures. Only a plain message: an answer or a new worker would act twice.
        val old = item(note = OutboxLogic.EDITED).copy(images = listOf("abcdef0123456789-0.jpg"), tries = 4)
        val new = OutboxLogic.fresh(old, "0011223344556677", now)
        assertEquals(listOf("0011223344556677", "0011223344556677", old.text, OutboxLogic.QUEUED, "", now), listOf(new.id, new.body.optString("client_id"), new.text, new.state, new.note, new.createdAt))
        assertEquals(old.images to 0, new.images to new.tries)
        assertEquals("the old one is untouched", "abcdef0123456789", old.body.optString("client_id"))
        assertTrue(OutboxLogic.asNew("/api/cos/send") && OutboxLogic.asNew("/api/session/send"))
        for (p in listOf("/api/inbox/answer", "/api/workers/new", TodayApi.ACTION)) { assertFalse(p, OutboxLogic.asNew(p)); assertEquals(OutboxLogic.EDITED_STUCK, OutboxLogic.editNote(p)) }
        for (f in listOf("DraftsActivity.kt", "TodayTab.kt")) assertFalse("$f asks first too", src(f).contains("outbox.retryLive("))
    }

    @Test fun oneMessageWithNoAnswerDoesNotEndTheRound() {
        val yes = OutboxLogic.Known.Yes("ob", now)
        fun round(vararg said: OutboxLogic.Known): List<Int> {
            val asked = mutableListOf<Int>()
            OutboxLogic.round(said.indices.toList(), { asked.add(it); said[it] }) { _, _ -> }
            return asked
        }
        val silent = OutboxLogic.Known.Silent
        assertEquals("one with no answer, or one the laptop can't tell, costs only itself", listOf(0, 1, 2, 3), round(silent, yes, OutboxLogic.Known.Unsaid, yes))
        assertEquals("a laptop that is gone is left alone", listOf(0, 1, 2), round(silent, silent, silent, yes, yes))
        assertEquals("busy is no silence", 5, round(*Array(5) { OutboxLogic.Known.Unsaid }).size)
        assertEquals("only in a row", 6, round(silent, silent, yes, silent, silent, yes).size)
        val taken = mutableListOf<OutboxLogic.Known>()
        OutboxLogic.round(listOf(silent, yes), { it }) { _, k -> taken.add(k) }
        assertEquals("each answer is acted on", listOf(silent, yes), taken)
        assertTrue(src("Outbox.kt").substringAfter("private fun askUnsent(").substringBefore("/** \"Send again\"").contains("OutboxLogic.round("))
    }

    @Test fun oneTheLaptopHasNeverGoesAgain() {
        val box = src("Outbox.kt")
        val again = box.substringAfter("fun sendAgain(").substringBefore("/** Try again by his tap")
        assertTrue("one that never went has nothing to ask about", again.contains("if (item.state != OutboxLogic.NOT_SENT) return retryLive(api, id, say)"))
        val lost = again.substringAfter("return retryLive(api, id, say)")
        assertTrue("asked before it is sent", lost.indexOf("ask(item)") in 0 until minOf(lost.indexOf("retryLive("), lost.indexOf("sendAsNew(")))
        assertTrue("a second quick tap never says that it wasn't sent", lost.contains("say(if (sendAsNew(id)) \"\" else \"It has gone already.\")"))
        assertTrue(again.contains("if (k is OutboxLogic.Known.Yes) { arrived(id, k.id, k.at); say(OutboxLogic.ALREADY) }\n"))
        // The question itself posts nothing, and a retry keeps its client id.
        assertFalse(box.substringAfter("private fun ask(").substringBefore("private fun enc(").contains("post"))
        val retry = box.substringAfter("fun retry(").substringBefore("return true")
        assertFalse(retry.contains("newClientId"))
        // Marked sent only from Not sent: never one that is on its way.
        assertTrue(box.substringAfter("fun arrived(").contains("it.state == OutboxLogic.NOT_SENT } ?: return false"))
    }

    @Test fun askedWhenTheLaptopIsBackAndOnlyWhileItKeepsTheId() {
        assertTrue(OutboxLogic.askAbout(item(), now))
        assertFalse(OutboxLogic.askAbout(item(state = OutboxLogic.QUEUED), now))
        assertFalse(OutboxLogic.askAbout(item(at = now - 7 * 24 * hour), now))
        val kick = src("Outbox.kt").substringAfter("fun kick(").substringBefore("RUNNER.execute")
        assertTrue("before it gives up for want of anything waiting", kick.indexOf("askUnsent()") in 0 until kick.indexOf("waitingCount() == 0"))
    }

    @Test fun itSitsAtItsOwnTime() {
        val turns = listOf(now - 9 * hour, now - 8 * hour, 0L, now - 6 * hour, now - hour)
        assertEquals("under the older ones, over the newer", 3, OutboxLogic.place(now - 7 * hour, turns))
        assertEquals(0, OutboxLogic.place(now - 10 * hour, turns))
        assertEquals("the newest message of all", 5, OutboxLogic.place(now, turns))
        assertEquals(0, OutboxLogic.place(now, emptyList()))
        assertTrue(OutboxLogic.atItsTime(item()))
        assertTrue(OutboxLogic.atItsTime(item(state = OutboxLogic.SENT, tookAt = now - 7 * hour)))
        assertFalse("one still waiting stays at the end", OutboxLogic.atItsTime(item(state = OutboxLogic.QUEUED)))
        assertFalse(OutboxLogic.atItsTime(item(state = OutboxLogic.SENT)))
        assertTrue("not drawn twice", src("CosTab.kt").substringAfter("private fun held()").substringBefore("private fun unsent()").contains("!OutboxLogic.atItsTime(it)"))
    }

    @Test fun sentAtItsRealTime() {
        assertEquals("Sent at ${now - 7 * hour}.", OutboxLogic.stateLine(item(state = OutboxLogic.SENT, tookAt = now - 7 * hour), now) { "$it" })
        assertEquals(1_797_000_000_000L, OutboxLogic.millis(java.time.Instant.ofEpochMilli(now).toString()))
        assertEquals(OutboxLogic.millis("2030-06-11T09:31:00+00:00"), OutboxLogic.millis("2030-06-11T01:31:00-08:00"))
        assertEquals(0L, OutboxLogic.millis(""))
    }

    @Test fun aStuckOneSurvivesARestartWithItsButtons() {
        // As build 37 wrote it: no took_at.
        val old = item(note = "The laptop kept refusing it (HTTP 502), so it was not sent.").toJson().apply { remove("took_at") }
        val back = OutboxLogic.Item.fromJson(JSONObject(old.toString()))!!
        assertEquals(OutboxLogic.NOT_SENT, back.state)
        assertEquals(0L, back.tookAt)
        assertTrue(OutboxLogic.canRetry(back, now) && back.cancellable && OutboxLogic.atItsTime(back))
        assertEquals(now, OutboxLogic.Item.fromJson(JSONObject(item(state = OutboxLogic.SENT, tookAt = now).toJson().toString()))!!.tookAt)
    }

    @Test fun hisWordsInTheChatSayItArrived() {
        val w = "The garden gate is still open tonight"
        val at = now - 7 * hour
        assertEquals(at + 60_000, OutboxLogic.inChat(w, at, listOf("Other" to at, w to at + 60_000)))
        assertEquals(at + 5, OutboxLogic.inChat(" $w ", at, listOf("(phone) $w" to at + 5)))
        assertNull("the same words from before", OutboxLogic.inChat(w, at, listOf(w to at - hour)))
        assertNull("only the exact words", OutboxLogic.inChat(w, at, listOf("$w and the shed" to at + 5)))
        assertNull("short words are said again", OutboxLogic.inChat("yes", at, listOf("yes" to at + 5)))
    }

    @Test fun everyMessageThatDidNotSendHasTwoButtons() {
        val cos = src("CosTab.kt")
        assertTrue(cos.contains("listOf(\"Send again\" to send, \"Delete\" to delete)"))
        for (use in listOf("chat.ownRow = { turn ->", "below = m.id?.takeIf", "below = if (!failed) null else again(")) assertTrue(use, cos.contains(use))
        assertTrue("a tap keeps the keyboard", cos.substringAfter("private fun again(").substringBefore("/** A laptop").contains("isFocusableInTouchMode = false"))
        for (s in ChatLogic.RETRYABLE) assertFalse("no hidden long press", ChatLogic.pendingNote(s).contains("Hold it"))
        val sheet = src("OutboxSheet.kt")
        assertTrue(sheet.contains("\"Send again\"") && sheet.contains("\"Delete\""))
    }

    @Test fun theHeadersCountGoesToTheFirstOne() {
        assertEquals("2 not sent", OutboxLogic.headerCount(listOf(item(), item())))
        assertTrue(src("MainActivity.kt").contains("status.setOnClickListener { openHeld() }"))
        assertTrue(src("TodayTab.kt").contains("sub.setOnClickListener { host.openHeld() }"))
        assertTrue(src("MainActivity.kt").substringAfter("fun openHeld()").substringBefore("private fun batteryExempt").contains("cos.showUnsent()"))
    }

    // --- permission prompts ------------------------------------------------------------------------------------------

    @Test fun oneAlertAPromptAndARepeatTakesItsPlace() {
        val tag = PromptAlerts.tag("prompt", "0123456789ab")
        assertEquals("prompt:0123456789ab", tag)
        assertEquals("the same prompt again", tag, PromptAlerts.tag("prompt", "0123456789ab"))
        for (bad in listOf("", "0123456789AB", "0123456789abc", "../x")) assertNull(bad, PromptAlerts.tag("prompt", bad))
        assertNull(PromptAlerts.tag("question", "0123456789ab"))
        val show = src("InboxWatchService.kt").substringAfter("private fun showPrompt(").substringBefore("private fun takeDown(")
        assertFalse("it sounds again", show.contains("setOnlyAlertOnce"))
        assertEquals("Open is the only button", 1, Regex("addAction").findAll(show).count())
        for (w in listOf("Allow", "Deny")) assertFalse(show.contains(w))
        assertTrue(show.contains("VISIBILITY_PRIVATE") && show.contains("setPublicVersion"))
        assertFalse("the lock screen gets the title only", show.substringAfter("setPublicVersion(").substringBefore(".build())").contains("body"))
    }

    @Test fun anAnsweredPromptsAlertGoes() {
        val shown = listOf("prompt:0123456789ab", "prompt:ba9876543210", "other")
        assertEquals(listOf("prompt:ba9876543210"), PromptAlerts.closed(shown, listOf("0123456789ab")))
        assertEquals("none is up", listOf("prompt:0123456789ab", "prompt:ba9876543210"), PromptAlerts.closed(shown, emptyList()))
        assertEquals("the laptop didn't say", emptyList<String>(), PromptAlerts.closed(shown, null))
        assertFalse("answered before it got here", PromptAlerts.stillUp("prompt:0123456789ab", emptyList()))
        assertTrue(PromptAlerts.stillUp("prompt:0123456789ab", null))
    }

    // --- the reviews of Thu Dec 31 2026 --------------------------------------------------------------------------------

    @Test fun oneTheLaptopHadIsDrawnOnce() {
        val words = "I left the shed key with Pat this morning"
        val sent = item(state = OutboxLogic.SENT).apply { doneAt = now }
        fun drawn(feed: Set<String>, his: List<Pair<String, Long>>, at: Long = now) = OutboxLogic.drawn(sent, words, "o1", at, feed, his)
        assertTrue("nothing else shows it yet", drawn(emptySet(), emptyList()))
        assertFalse("the feed has its id", drawn(setOf("o1"), emptyList()))
        assertFalse("the chat has its words", drawn(emptySet(), listOf(words to now)))
        assertFalse(drawn(emptySet(), emptyList(), now + OutboxLogic.SHOWN_MS))
        assertTrue("one that didn't send stays", OutboxLogic.drawn(item(), words, "", now + 24 * hour, emptySet(), emptyList()))
    }

    @Test fun wordsAloneNeverSettleOneWithAPictureOrOneTheLaptopDoesNotHave() {
        assertTrue(OutboxLogic.byWords(OutboxLogic.NOT_SENT, "", 0))
        assertFalse(OutboxLogic.byWords(OutboxLogic.NOT_SENT, "", 1))
        assertFalse(OutboxLogic.byWords(OutboxLogic.NOT_SENT, OutboxLogic.NOT_THERE, 0))
        assertFalse(OutboxLogic.byWords(OutboxLogic.QUEUED, "", 0))
    }
}
