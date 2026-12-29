package dev.eduarddragu.anotherhabittracker.domain

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * One log entry as the domain sees it (the Room entity lives in data/). [track] and [module] are only
 * read for books (title and author, see Books).
 */
data class LogRecord(
  val day: LocalDate,
  val type: EntryType,
  val score: Int? = null,
  val minutes: Int? = null,
  val topicId: String? = null,
  val track: String? = null,
  val module: String? = null,
)

/** Everything the screens, widgets and reminders need to know about one habit on one day. */
data class HabitSummary(
  val today: LocalDate,
  val doneToday: Boolean,
  val frozenToday: Boolean,
  /** Today is a day off (see TimeOff), or the habit is paused ([onPause]): nothing nags. */
  val pausedToday: Boolean = false,
  /** Today can take the week's freeze: nothing logged, not a day off, and the freeze is free. */
  val canFreezeToday: Boolean,
  /** Yesterday was missed but can still be frozen to keep the streak. */
  val canFreezeYesterday: Boolean,
  /** Yesterday has nothing logged: it can still be logged, and maybe frozen. */
  val yesterdayEmpty: Boolean,
  /** Yesterday was a day off with nothing logged: it can be logged, never frozen (it needs no saving). */
  val yesterdayOff: Boolean = false,
  /**
   * Yesterday was missed (nothing logged, not a day off) right after a streak: one slip. Reminders and
   * Home's line say so, to keep it from becoming two (see Freezes.slipped).
   */
  val slipped: Boolean = false,
  /** When [slipped]: the streak that ended the day before yesterday, so its moon can fade (see Orbit). */
  val lost: Int = 0,
  val stats: HabitStats,
  /** Heatmap cell for every day that has something logged. */
  val cells: Map<LocalDate, Cell>,
  /** Days off with nothing logged, drawn like freezes: kept apart so a screen reader can tell them. */
  val daysOff: Set<LocalDate> = emptySet(),
  /** Study habits only: today's topic, and the latest mark per topic for progress views. */
  val pick: TopicPick?,
  val topicMarks: Map<String, TopicMark>,
) {
  /** A reminder is only worth sending while the day is still open. */
  val dayOpen: Boolean
    get() = !doneToday && !frozenToday && !pausedToday

  /** The same day for a habit paused [since] a day: nothing open, nothing missed (its days are days off), nothing to save. */
  fun onPause(since: LocalDate): HabitSummary {
    val off = generateSequence(since) { it.plusDays(1) }.takeWhile { !it.isAfter(today) }.filter { it !in cells }.toSet()
    return copy(pausedToday = true, canFreezeToday = false, canFreezeYesterday = false, yesterdayEmpty = false, slipped = false, lost = 0, cells = cells + off.associateWith { Cell.Frozen }, daysOff = daysOff + off)
  }
}

object HabitSummaries {
  /**
   * [curriculum] is only read for study habits. [freshStart]: sessions and freezes before it count for
   * nothing here (streak, freezes, numbers); what was studied, the days off and what was done on a day
   * ([HabitSummary.cells]: a day done this week was not missed) still do.
   */
  fun build(kind: HabitKind, records: List<LogRecord>, today: LocalDate, paused: Set<LocalDate> = emptySet(), freshStart: LocalDate? = null, curriculum: () -> Curriculum): HabitSummary {
    // Never after today: a start set in a timezone ahead must not make today's session count for nothing.
    val from = freshStart?.let { minOf(it, today) }
    val counted = records.filter { from == null || !it.day.isBefore(from) }
    val sessions = counted.filter { it.type == EntryType.SESSION }
    val sessionDays = sessions.map { it.day }.toSet()
    // A session and a freeze on the same day (data from before sessions replaced freezes): the
    // session wins, and the freeze counts neither for the streak nor as this week's freeze. A freeze
    // on a day later put inside time off is a day off: it gives the week's freeze back.
    val freezes = Freezes.counted(counted.filter { it.type == EntryType.FREEZE }.map { it.day }.toSet(), sessionDays, paused)
    // Days off bridge the streak like freezes, without touching the week's freeze.
    val pausedDays = TimeOff.withoutSessions(paused, records)
    val bridges = freezes + pausedDays
    // Whether the habit was running before yesterday: what came before a fresh start shows it too, so
    // its first day can still be logged late. A yesterday from before the start has nothing to make up for.
    val running = if (from == null || today.minusDays(1).isBefore(from)) counted else records
    val runningSessions = running.filter { it.type == EntryType.SESSION }.map { it.day }.toSet()
    val runningFreezes = Freezes.counted(running.filter { it.type == EntryType.FREEZE }.map { it.day }.toSet(), runningSessions, paused)
    val slipped = Freezes.slipped(today, sessionDays, bridges)
    val cells =
      records
        // Marks (a known topic, a finished book) are not things done on a day.
        .filter { it.type == EntryType.SESSION || it.type == EntryType.FREEZE }
        .groupBy { it.day }
        .mapValues { (_, day) ->
          val daySessions = day.filter { it.type == EntryType.SESSION }
          Heatmap.cell(kind, DayLog(daySessions.map { it.score }, daySessions.map { it.minutes }, frozen = day.any { it.type == EntryType.FREEZE }))
        } + pausedDays.associateWith { Heatmap.cell(kind, DayLog(emptyList(), emptyList(), frozen = true)) }
    val marks = if (kind == HabitKind.STUDY) topicMarks(records) else emptyList()
    return HabitSummary(
      today = today,
      doneToday = today in sessionDays,
      frozenToday = today in freezes,
      pausedToday = today in pausedDays,
      canFreezeToday = today !in pausedDays && Freezes.canFreeze(today, sessionDays, freezes),
      canFreezeYesterday = today.minusDays(1) !in pausedDays && Freezes.canSaveYesterday(today, sessionDays, freezes, bridges),
      // A day off counts as empty here: a session done on it and logged past midnight still needs a way in.
      yesterdayEmpty = Freezes.yesterdayEmpty(today, runningSessions, runningFreezes),
      yesterdayOff = today.minusDays(1) in pausedDays,
      slipped = slipped,
      lost = if (slipped) Streaks.current(sessionDays, bridges, today.minusDays(2)) else 0,
      stats = Stats.of(sessions.map { Session(it.day, it.score, it.minutes) }, bridges, today),
      cells = cells,
      daysOff = pausedDays,
      pick = if (kind == HabitKind.STUDY) TopicPicker.pick(curriculum(), marks, today, pausedDays) else null,
      topicMarks = TopicPicker.latest(marks, today.plusDays(1)),
    )
  }

  /** Scored study sessions and KNOWN marks, as the picker sees them. Known counts as a 5. */
  fun topicMarks(records: List<LogRecord>): List<TopicMark> =
    records.mapNotNull { record ->
      val topicId = record.topicId ?: return@mapNotNull null
      when {
        record.type == EntryType.KNOWN -> TopicMark(topicId, record.day, 5, known = true)
        record.type == EntryType.SESSION && record.score != null -> TopicMark(topicId, record.day, record.score)
        else -> null
      }
    }
}

/**
 * The system clock in whatever zone the phone is in right now. Clock.systemDefaultZone() captures the
 * zone once, so after travelling "today" would stay on the old zone until the process restarts.
 */
object PhoneClock : Clock() {
  override fun getZone(): ZoneId = ZoneId.systemDefault()

  override fun instant(): Instant = Instant.now()

  override fun withZone(zone: ZoneId): Clock = system(zone)
}
