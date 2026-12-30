package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TodayDraftDetailsTest {
    private val refs = listOf("1-first", "2-second")
    private val version = "v1"

    @Test fun eachDraftOpeningStartsWithoutPreviouslyFetchedDetails() {
        val details = TodayLogic.DraftDetails<String>()
        val first = checkNotNull(details.begin(version, refs))
        assertNull(details.begin(version, refs))
        assertTrue(details.finish(first, "Previously allowed preview", version, refs))
        assertEquals("Previously allowed preview", details.card)

        details.reset()
        val reopened = checkNotNull(details.begin(version, refs))
        assertNull(details.card)
        assertTrue(details.finish(reopened, null, null, emptyList()))
        assertTrue(details.failed)
        assertNull(details.card)
        assertNull(details.begin(version, refs))
        assertTrue(details.retry())
        assertTrue(details.finish(checkNotNull(details.begin(version, refs)), "Fresh preview", version, refs))
        assertEquals("Fresh preview", details.card)
    }

    @Test fun aLateDraftResponseCannotFillTheReopenedSheet() {
        val details = TodayLogic.DraftDetails<String>()
        val closed = checkNotNull(details.begin(version, refs))
        details.reset()
        val reopened = checkNotNull(details.begin(version, refs))
        assertFalse(details.finish(closed, "Late preview", version, refs))
        assertNull(details.card)
        assertTrue(details.finish(reopened, "Fresh preview", version, refs))
        assertFalse(details.finish(closed, null, null, emptyList()))
        assertEquals("Fresh preview", details.card)
    }

    @Test fun draftDetailsMustMatchTheListVersionAndOrderedRefs() {
        val details = TodayLogic.DraftDetails<String>()
        val mismatches = listOf(
            "v2" to refs,
            "" to refs,
            version to listOf("1-edited", "2-second"),
            version to refs.reversed(),
            version to emptyList(),
        )
        for ((otherVersion, otherRefs) in mismatches) {
            val request = checkNotNull(details.begin(version, refs))
            assertTrue(details.finish(request, "Wrong preview", otherVersion, otherRefs))
            assertNull(details.card)
            assertTrue(details.failed)
            assertTrue(details.retry())
        }

        val request = checkNotNull(details.begin(version, refs))
        assertTrue(details.finish(request, "Matching preview", version, refs))
        assertEquals("Matching preview", details.card)
    }

    @Test fun hidingTheTabDiscardsThePreviewAndItsPendingRequest() {
        val details = TodayLogic.DraftDetails<String>()
        val first = checkNotNull(details.begin(version, refs))
        assertTrue(details.finish(first, "Previously allowed preview", version, refs))
        details.pause()
        assertNull(details.card)
        assertNull(details.begin(version, refs))

        assertTrue(details.resume())
        val pending = checkNotNull(details.begin(version, refs))
        details.pause()
        assertFalse(details.finish(pending, "Arrived while hidden", version, refs))
        assertTrue(details.resume())
        val fresh = checkNotNull(details.begin(version, refs))
        assertFalse(details.finish(pending, "Arrived after return", version, refs))
        assertTrue(details.finish(fresh, "Fresh preview", version, refs))
        assertEquals("Fresh preview", details.card)
    }
}
