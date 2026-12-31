package app.pmosinbox

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A row for one thing PM OS handled. Every name and message is invented. */
class StackedRowsTest {
    private fun row(said: String = "Your fern refund", did: String = "Archived under Garden") = JSONObject().put("state", "done").put("icon", "archive")
        .put("who", "Fern Shop").put("app", "Email").put("time", "3:15 PM").put("said", said).put("did", did)

    @Test fun aRowSaysWhatCameAndWhatWasDone() {
        val r = StackedRows.row(row())!!
        assertEquals("Email · 3:15 PM", r.meta)
        assertEquals("Fern Shop, Email, 3:15 PM. Your fern refund. Archived under Garden.", r.spoken)
        assertEquals("Email", r.copy(time = "").meta)
        assertEquals("a row with no action on record never claims one", "Not recorded.", StackedRows.row(row(did = ""))!!.did)
        assertNull(StackedRows.row(null))
        assertNull(StackedRows.row(JSONObject()))
    }

    @Test fun wordsAreKeptWholeAndAsTheyCame() {
        val said = "May be fake: [Tap here](https://bad.example) **now**"
        assertEquals(said, StackedRows.row(row(said = said))!!.said)
    }
}
