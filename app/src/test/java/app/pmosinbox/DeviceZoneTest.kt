package app.pmosinbox

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.TimeZone

class DeviceZoneTest {
    private val saved = TimeZone.getDefault()

    @After fun restore() = TimeZone.setDefault(saved)

    @Test fun sendsTheIanaName() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kuala_Lumpur"))
        assertEquals("Asia/Kuala_Lumpur", DeviceZone.current())
        TimeZone.setDefault(TimeZone.getTimeZone("America/Argentina/Buenos_Aires"))
        assertEquals("America/Argentina/Buenos_Aires", DeviceZone.current())
    }

    @Test fun followsAChange() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
        assertEquals("America/Los_Angeles", DeviceZone.current())
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Paris"))
        assertEquals("Europe/Paris", DeviceZone.current())
    }

    @Test fun versionIsNameAndCode() {
        assertEquals("1.9.1 (30)", DeviceZone.version("1.9.1", 30))
        assertEquals("1.9.1-preview (30)", DeviceZone.version("1.9.1-preview", 30))
        // The laptop's switchboard_version.parse reads this exact shape.
        assert(Regex("^\\d+(\\.\\d+){1,3}(-[a-z]+)? \\(\\d+\\)$").matches(DeviceZone.version()))
    }

    @Test fun aCustomOffsetIsNotSent() {
        TimeZone.setDefault(TimeZone.getTimeZone("GMT+08:00"))
        assertNull(DeviceZone.current())
    }
}
