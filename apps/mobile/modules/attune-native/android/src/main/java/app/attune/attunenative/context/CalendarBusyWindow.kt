package app.attune.attunenative.context

/** A successful calendar read. A missing read is represented separately by a null observation. */
data class CalendarAvailability(
  val observedAtMs: Long,
  val busyFromMs: Long?,
  val busyUntilMs: Long?,
  val nextBoundaryAtMs: Long?,
  val searchedUntilMs: Long
) {
  val busy: Boolean get() = busyUntilMs != null
}

/** CalendarContract availability/status constants, kept platform-free for boundary tests. */
object CalendarBusyWindow {
  data class Interval(val beginMs: Long, val endMs: Long)

  fun isBusyNow(
    nowMs: Long,
    beginMs: Long,
    endMs: Long,
    allDay: Boolean,
    availability: Int,
    status: Int,
    selfAttendeeStatus: Int,
    deleted: Boolean
  ): Boolean = beginMs <= nowMs && nowMs < endMs &&
    isBusyEvent(beginMs, endMs, allDay, availability, status, selfAttendeeStatus, deleted)

  fun isBusyEvent(
    beginMs: Long, endMs: Long, allDay: Boolean, availability: Int, status: Int,
    selfAttendeeStatus: Int, deleted: Boolean
  ): Boolean = endMs > beginMs &&
    !allDay && !deleted && availability != 1 /* AVAILABILITY_FREE */ &&
    status != 2 /* STATUS_CANCELED */ && selfAttendeeStatus != 2 /* ATTENDEE_STATUS_DECLINED */

  fun availability(nowMs: Long, searchedUntilMs: Long, events: List<Interval>): CalendarAvailability {
    val eligible = events.filter { it.endMs > nowMs && it.endMs > it.beginMs && it.beginMs <= searchedUntilMs }
      .sortedBy { it.beginMs }
    val first = eligible.firstOrNull()
    if (first == null || first.beginMs > nowMs) {
      return CalendarAvailability(nowMs, null, null, first?.beginMs, searchedUntilMs)
    }

    // Changes between overlapping or back-to-back events do not make the calendar free.
    var busyUntil = first.endMs
    for (index in 1 until eligible.size) {
      val event = eligible[index]
      if (event.beginMs > busyUntil) break
      busyUntil = maxOf(busyUntil, event.endMs)
    }
    return CalendarAvailability(nowMs, first.beginMs, busyUntil, busyUntil, searchedUntilMs)
  }
}
