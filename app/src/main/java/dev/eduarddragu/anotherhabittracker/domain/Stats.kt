package dev.eduarddragu.anotherhabittracker.domain

import java.time.LocalDate

/** A logged session reduced to what the numbers need. */
data class Session(val day: LocalDate, val score: Int?, val minutes: Int?)

data class HabitStats(
  val streak: Int,
  /** Distinct days with a session in the last 30 days, today included. */
  val daysLast30: Int,
  val minutesLast30: Int,
  /** Average score of scored sessions in the last 30 days, null when there are none. */
  val averageScoreLast30: Double?,
  val totalSessions: Int,
  val totalMinutes: Int,
)

object Stats {
  fun of(sessions: List<Session>, freezes: Set<LocalDate>, today: LocalDate): HabitStats {
    val days = sessions.map { it.day }.toSet()
    val since30 = today.minusDays(29)
    val recent = sessions.filter { !it.day.isBefore(since30) && !it.day.isAfter(today) }
    val scores = recent.mapNotNull { it.score }
    return HabitStats(
      streak = Streaks.current(days, freezes, today),
      daysLast30 = recent.map { it.day }.toSet().size,
      minutesLast30 = recent.sumOf { it.minutes ?: 0 },
      averageScoreLast30 = scores.takeIf { it.isNotEmpty() }?.average(),
      totalSessions = sessions.size,
      totalMinutes = sessions.sumOf { it.minutes ?: 0 },
    )
  }
}

/** A session's length in a line of text: "45 min" under an hour, then as the stats write it, "1h 5m". */
fun formatMinutes(minutes: Int): String = if (minutes >= 60) formatDuration(minutes) else "$minutes min"

/** A duration as a stat reads it, with its units on both parts: "1h 45m", "2h", "45m". */
fun formatDuration(minutes: Int): String {
  val hours = minutes / 60
  val rest = minutes % 60
  return when {
    hours == 0 -> "${rest}m"
    rest == 0 -> "${hours}h"
    else -> "${hours}h ${rest}m"
  }
}
