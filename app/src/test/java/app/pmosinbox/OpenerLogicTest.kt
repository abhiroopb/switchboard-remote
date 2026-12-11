package app.pmosinbox

import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenerLogicTest {
    @Test fun secondTapOnSameRefIsIgnoredUntilCleared() {
        val set = HashSet<String>()
        assertTrue(OpenerLogic.claim(set, "a"))
        assertFalse(OpenerLogic.claim(set, "a"))
        assertTrue(OpenerLogic.claim(set, "b"))
        set.remove("a")
        assertTrue(OpenerLogic.claim(set, "a"))
    }

    @Test fun timeoutGetsItsOwnWording() {
        assertEquals(OpenerLogic.TIMED_OUT, OpenerLogic.failMessage(SocketTimeoutException("read timed out")))
        assertEquals(OpenerLogic.TIMED_OUT, OpenerLogic.failMessage(IOException("wrapped", SocketTimeoutException())))
    }

    @Test fun otherFailuresKeepTheOldWording() {
        assertEquals(OpenerLogic.UNREACHABLE, OpenerLogic.failMessage(null))
        assertEquals(OpenerLogic.UNREACHABLE, OpenerLogic.failMessage(IOException("refused")))
        assertEquals(OpenerLogic.UNREACHABLE, OpenerLogic.failMessage(Api.Failed("HTTP 500", 500)))
    }
}
