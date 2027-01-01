package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Text reading for Nudges (rt-28475dbb799d), and the release check's permission list. Every text, sender and id
 *  here is invented. */
class SmsReaderTest {
    private fun root(): File = listOf(File("."), File("..")).map { it.canonicalFile }
        .first { File(it, "scripts/release-check.sh").isFile }

    private fun src(name: String): String =
        listOf(File("src/main/java/app/pmosinbox"), File("app/src/main/java/app/pmosinbox")).first { it.isDirectory }
            .let { File(it, name).readText() }

    // --- the release check: READ_SMS on purpose, nothing else slips in ----------------------------------------------

    private fun listIn(script: String, name: String): List<String> =
        Regex("$name=\"\\n([\\s\\S]*?)\"").find(script)!!.groupValues[1].lines().map { it.trim() }.filter { it.isNotEmpty() }

    @Test fun releaseCheckAllowsExactlyTheseAndReadSmsIsTheOnlySmsOne() {
        val script = File(root(), "scripts/release-check.sh").readText()
        assertEquals(listOf(
            "android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE", "android.permission.POST_NOTIFICATIONS",
            "android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_REMOTE_MESSAGING",
            "android.permission.RECEIVE_BOOT_COMPLETED", "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
            "android.permission.USE_BIOMETRIC", "android.permission.HIDE_OVERLAY_WINDOWS", "android.permission.RECORD_AUDIO", "android.permission.READ_SMS",
            "android.permission.READ_CONTACTS",
            "app.pmosinbox.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"), listIn(script, "allowed_permissions"))
        val never = listIn(script, "never_permissions")
        for (p in listOf("SEND_SMS", "RECEIVE_SMS", "RECEIVE_MMS", "WRITE_SMS", "WRITE_CONTACTS", "GET_ACCOUNTS", "READ_CALL_LOG")) {
            assertTrue(p, "android.permission.$p" in never)
        }
        assertTrue(listIn(script, "allowed_permissions").none { it in never })
        assertTrue(script.contains("refuse \"permission never shipped: \$perm\""))
    }

    @Test fun manifestAsksOnlyForListedPermissionsAndNoSmsWrite() {
        val manifest = File(root(), "app/src/main/AndroidManifest.xml").readText()
        val asked = Regex("<uses-permission[^>]*android:name=\"([^\"]+)\"").findAll(manifest).map { it.groupValues[1] }.toList()
        val allowed = listIn(File(root(), "scripts/release-check.sh").readText(), "allowed_permissions")
        assertTrue(asked.toString(), asked.all { it in allowed })
        assertTrue("android.permission.READ_SMS" in asked)
        assertTrue("android.permission.READ_CONTACTS" in asked)   // rt-5822c93ad981: read, never written
        assertTrue(asked.none { it.endsWith("WRITE_CONTACTS") || it.endsWith("GET_ACCOUNTS") })
        assertTrue(asked.none { it.endsWith("SEND_SMS") || it.endsWith("RECEIVE_SMS") || it.endsWith("WRITE_SMS") })
    }

    @Test fun readerOnlyQueriesTheProviders() {
        val code = src("SmsReader.kt") + src("SmsRules.kt")
        for (write in listOf(".insert(", ".update(", ".delete(", "bulkInsert", "applyBatch", "SmsManager", "sendTextMessage",
                             "Telephony.Sms.Intents", "markAsRead", "\"read\"")) {
            assertFalse(write, code.contains(write))
        }
        assertTrue(code.contains("contentResolver.query("))
    }

    // --- rules ------------------------------------------------------------------------------------------------------

    @Test fun senderKinds() {
        assertEquals("shortcode", SmsRules.senderKind("72975"))
        assertEquals("shortcode", SmsRules.senderKind("+1 234"))
        assertEquals("alpha", SmsRules.senderKind("ACMEPAY"))
        assertEquals("number", SmsRules.senderKind("+15550100123"))
        assertEquals("number", SmsRules.senderKind(null))
        assertEquals("number", SmsRules.senderKind("someone@example.com"))
        assertEquals("number", SmsRules.senderKind("+15550100x"))   // a number with a letter in it
        assertEquals("alpha", SmsRules.senderKind("SHOP24"))
        assertEquals("ACME Shop", SmsRules.senderValue("alpha", "ACME Shop<>"))
        assertEquals("", SmsRules.senderValue("number", "+15550100123"))
    }

    @Test fun sinceAndFreshKeepTheCursor() {
        val now = 100 * SmsRules.DAY_MS
        assertEquals(now - SmsRules.BACKFILL_MS, SmsRules.since(0L, now))
        assertEquals(now - 1000, SmsRules.since(now - 1000, now))
        assertTrue(SmsRules.fresh(5, "s1", 4, emptySet()))
        assertFalse(SmsRules.fresh(4, "s1", 4, setOf("s1")))
        assertTrue(SmsRules.fresh(4, "s2", 4, setOf("s1")))
        assertFalse(SmsRules.fresh(3, "s3", 4, emptySet()))
    }

    @Test fun mmsCursorNeverPassesATextItCouldNotKeepTrackOf() {
        val now = 10 * SmsRules.DAY_MS
        val fresh = now - 60_000L
        val old = now - SmsRules.PENDING_MS - 1
        val rows = listOf(SmsRules.MmsRow(11, fresh, true), SmsRules.MmsRow(12, fresh, false),
            SmsRules.MmsRow(13, old, false), SmsRules.MmsRow(14, fresh, true))
        val s = SmsRules.mmsScan(rows.reversed(), 10, now, 0, readCapped = false)
        assertEquals(listOf(11L, 14L), s.send)
        assertEquals(listOf(12L), s.pending)          // still downloading: looked at again
        assertEquals(14L, s.lastId)                   // the old empty row is passed
        assertFalse(s.capped)
        // a full pending list stops the cursor before the row it can't track, and the run is not complete
        val full = SmsRules.mmsScan(rows, 10, now, SmsRules.PENDING_MAX, readCapped = false)
        assertEquals(listOf(11L), full.send)
        assertEquals(11L, full.lastId)
        assertTrue(full.capped)
        assertFalse(SmsRules.complete(5, full))
        // a read that hit its cap is never complete, and neither is an SMS read at its cap
        assertFalse(SmsRules.complete(5, SmsRules.mmsScan(emptyList(), 0, now, 0, readCapped = true)))
        assertFalse(SmsRules.complete(SmsRules.READ_MAX, s))
        assertTrue(SmsRules.complete(SmsRules.READ_MAX - 1, s))
    }

    @Test fun readerKeepsTheTestSetHonest() {
        val code = src("SmsReader.kt")
        // the 30 days are done only when neither read hit its cap, and the cursor moves only on SMS
        assertTrue(code.contains("val complete = !sms.capped && !mms.capped"))
        assertTrue(code.contains("capped = rows >= SmsRules.READ_MAX"))
        assertTrue(code.contains("SmsRules.mmsScan(found, afterId, nowMs, pending.size, readCapped = rows >= SmsRules.MMS_MAX)"))
        assertTrue(code.contains("b.filter { it.rawId.startsWith(\"s\") }"))
        // a fresh 30 days tells the laptop to replace an earlier set; a skipped salt never sends new ids
        assertTrue(code.contains("body.put(\"start\", true)"))
        assertTrue(code.contains("\"phone-feed-salt\").length() != 32L) return"))
        // replies go on their own, and an MMS still downloading is looked at again
        assertTrue(code.contains("newestSent == 0L"))
        assertTrue(code.contains("SmsRules.PENDING_MS"))
        assertTrue(SmsRules.PENDING_MAX in 1..50)
    }

    @Test fun batchesStayUnderTheLaptopCapInOrder() {
        // sizes like real texts: a full 1000-character body is about 1,150 bytes of JSON, a short one about 200
        val sizes = (1..120).map { if (it % 3 == 0) 1150 else 200 }
        val batches = SmsRules.pack(sizes.indices.toList(), { sizes[it] }, first = 9000)
        assertEquals((0 until 120).toList(), batches.flatten())
        for ((i, b) in batches.withIndex()) {
            val total = b.sumOf { sizes[it] + 1 } + (if (i == 0) 9000 else 0)
            assertTrue("$total", total <= SmsRules.BATCH_BYTES)
            assertTrue(b.size <= SmsRules.BATCH_ITEMS)
        }
        // 12,000 bytes of texts plus the 4 KB of headers and keys stays under the laptop's 16 KB body cap
        assertTrue(SmsRules.BATCH_BYTES + 4 * 1024 <= 16 * 1024)
        assertEquals(SmsRules.BATCH_ITEMS, SmsRules.pack(List(60) { 10 }, { it }).first().size)
    }

    @Test fun anEmptyRunStillPostsOnce() {
        assertEquals(listOf(emptyList<Int>()), SmsRules.pack(emptyList<Int>(), { it }))
    }

    @Test fun bodyCapped() {
        assertEquals(SmsRules.BODY_MAX, SmsRules.body("y".repeat(5000)).length)
        assertEquals("", SmsRules.body(null))
    }

    @Test fun tabWordsForTexts() {
        assertTrue(NudgesLogic.isText("sms-0123456789abcdef"))
        assertFalse(NudgesLogic.isText("chat-0123456789abcdef"))
        assertEquals("Texts · 1 needs your eyes", NudgesLogic.textsTitle(1))
        assertEquals("Texts · 4 need your eyes", NudgesLogic.textsTitle(4))
        val ok = NudgesLogic.wrongSaid(200, "", clear = false, held = false)
        assertEquals("Recorded. Nothing changes on your phone.", NudgesLogic.forText(ok, held = false).text)
        val gone = NudgesLogic.forText(NudgesLogic.wrongSaid(404, "", clear = false, held = false), held = false)
        assertTrue(gone.text.startsWith("That text left"))
        val held = NudgesLogic.forText(NudgesLogic.wrongSaid(0, "", clear = false, held = true), held = true)
        assertFalse(held.text.contains("Gmail"))
        assertEquals("You said: Doesn't need me.",
            NudgesLogic.textMarkLine(NudgesLogic.Wrong("leave", "Doesn't need me", "email", "", true)))
        assertTrue(NudgesLogic.textsWaiting(true).contains("30 days"))
    }

    @Test fun askWordsArePlain() {
        for (s in listOf(SmsRules.ASK_TITLE, SmsRules.ASK_BODY, SmsRules.ASK_SETTINGS, SmsRules.READING)) {
            assertFalse(s, s.contains("!") || s.contains(";") || s.contains("\u2014"))
        }
        assertTrue(SmsRules.ASK_BODY.contains("never sends"))
    }

    @Test fun settingsOnlyWhenAndroidRefusedWithoutAsking() {
        assertFalse(SmsRules.settingsNext(true, false, false))
        assertFalse(SmsRules.settingsNext(false, false, true))   // first no: Android asks again next tap
        assertTrue(SmsRules.settingsNext(false, false, false))   // denied for good, or a restricted setting
        assertFalse(SmsRules.settingsNext(false, true, true))
    }
}
