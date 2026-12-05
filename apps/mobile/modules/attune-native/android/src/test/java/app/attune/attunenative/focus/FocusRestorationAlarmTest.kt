package app.attune.attunenative.focus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusRestorationAlarmTest {
  @Test fun schedulesAgainAfterFailureOrDelivery() {
    val alarm = FocusRestorationAlarm()
    var attempts = 0
    val schedule = { _: Long, _: String -> ++attempts > 1 }

    assertFalse(alarm.arm(1000, "session", schedule))
    assertFalse(alarm.armed(1000, "session"))
    assertTrue(alarm.arm(1000, "session", schedule))
    assertTrue(alarm.arm(1000, "session", schedule))
    assertEquals(2, attempts)

    alarm.clear()
    assertTrue(alarm.arm(1000, "session", schedule))
    assertEquals(3, attempts)
    assertFalse(alarm.armed(1000, "different-session"))
  }
}
