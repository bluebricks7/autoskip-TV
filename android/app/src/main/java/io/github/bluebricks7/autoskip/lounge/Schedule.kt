package io.github.bluebricks7.autoskip.lounge

/** Pauses, quiet hours and "out of touch" warnings. Times are milliseconds since 1970. */
object Schedule {
  /** A pause with no end: until the user resumes. */
  const val UNTIL_RESUMED = Long.MAX_VALUE

  /** How long a TV may go without a working link before the user is told. */
  const val OUT_OF_TOUCH_MILLIS = 24 * 60 * 60_000L

  fun isPaused(pausedUntil: Long?, now: Long): Boolean = pausedUntil != null && now < pausedUntil

  /**
   * Whether [minute] (minutes after midnight) is in quiet hours from [start] to [end]. Quiet hours
   * may run past midnight, for example 22:00 to 07:00. Equal start and end means none.
   */
  fun inQuietHours(minute: Int, start: Int, end: Int): Boolean =
      when {
        start == end -> false
        start < end -> minute in start until end
        else -> minute >= start || minute < end
      }

  /**
   * Whether to warn that a TV hasn't had a working link since [lastLinked]. Warns once for each
   * stretch: [warnedFor] is the lastLinked value of the last warning.
   */
  fun shouldWarnOutOfTouch(lastLinked: Long, warnedFor: Long?, now: Long): Boolean =
      now - lastLinked >= OUT_OF_TOUCH_MILLIS && warnedFor != lastLinked

  /** "09:05" for 545 minutes after midnight. */
  fun clock(minute: Int): String = "%02d:%02d".format(minute / 60, minute % 60)
}
