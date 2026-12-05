package app.attune.attunenative.context

import app.attune.attunenative.context.CalendarBusyWindow.Interval
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarBusyWindowTest {
  private fun busy(now: Long = 100, begin: Long = 100, end: Long = 200,
    allDay: Boolean = false, availability: Int = 0, status: Int = 1,
    attendee: Int = 1, deleted: Boolean = false) =
    CalendarBusyWindow.isBusyNow(now, begin, end, allDay, availability, status, attendee, deleted)

  @Test fun onlyAnOngoingEventIsBusy() {
    assertTrue(busy())
    assertFalse(busy(begin = 101))
    assertFalse(busy(now = 200))
    assertFalse(busy(end = 100))
  }

  @Test fun cancelledDeclinedFreeDeletedAndAllDayEventsDoNotSuppress() {
    assertFalse(busy(status = 2))
    assertFalse(busy(attendee = 2))
    assertFalse(busy(availability = 1))
    assertFalse(busy(deleted = true))
    assertFalse(busy(allDay = true))
  }

  @Test fun futureEventsWakeAtTheirStartWithoutCurrentlyBeingBusy() {
    val read = CalendarBusyWindow.availability(100, 300, listOf(Interval(130, 150), Interval(110, 120)))
    assertFalse(read.busy)
    assertNull(read.busyFromMs)
    assertEquals(110L, read.nextBoundaryAtMs)
  }

  @Test fun adjacentAndIntersectingEventsKeepOneContinuousBusyWindow() {
    val events = listOf(Interval(160, 190), Interval(120, 165), Interval(90, 120), Interval(192, 210))
    val read = CalendarBusyWindow.availability(100, 300, events)
    assertTrue(read.busy)
    assertEquals(90L, read.busyFromMs)
    assertEquals(190L, read.busyUntilMs)
    assertEquals(190L, read.nextBoundaryAtMs)

    val atEnd = CalendarBusyWindow.availability(190, 300, events)
    assertFalse(atEnd.busy)
    assertEquals(192L, atEnd.nextBoundaryAtMs)
  }

  @Test fun anEmptyResultRetainsTheKnownSearchHorizon() {
    val read = CalendarBusyWindow.availability(100, 300, listOf(Interval(50, 100), Interval(301, 320)))
    assertFalse(read.busy)
    assertNull(read.nextBoundaryAtMs)
    assertEquals(100L, read.observedAtMs)
    assertEquals(300L, read.searchedUntilMs)
  }
}
