package dev.eduarddragu.anotherhabittracker.domain

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlin.random.Random

/** How hard a reminder pushes, from the first slot of the day to the last. */
enum class Tone {
  OPENING,
  NUDGE,
  PUSH,
  LAST_CALL,
}

object ReminderPlan {
  /** How long "On it" keeps a habit's reminders quiet. */
  const val ON_IT_MILLIS = 2 * 60 * 60 * 1000L

  /**
   * Whether a reminder stays quiet because "On it" was tapped: only until [quietUntil], and never the
   * last call, which is the one that saves the streak.
   */
  fun quieted(tone: Tone, nowMillis: Long, quietUntil: Long?): Boolean = tone != Tone.LAST_CALL && quietUntil != null && nowMillis < quietUntil

  /**
   * The next midnight refresh, 30 s into a day, strictly after [now]. A process that starts in the
   * first 30 s of a day gets today's: tomorrow's would replace the alarm still due and skip a rollover.
   */
  fun nextMidnight(now: ZonedDateTime): ZonedDateTime {
    val today = now.toLocalDate().atStartOfDay(now.zone).plusSeconds(30)
    return if (today.isAfter(now)) today else now.toLocalDate().plusDays(1).atStartOfDay(now.zone).plusSeconds(30)
  }

  /** First slot opens the day, last one is the last call, the rest get louder in the second half. */
  fun tone(index: Int, count: Int): Tone =
    when {
      index == 0 && count > 1 -> Tone.OPENING
      index == count - 1 -> Tone.LAST_CALL
      index * 2 >= count - 1 -> Tone.PUSH
      else -> Tone.NUDGE
    }

  /**
   * The reminder times for [day]: the weekend list on Saturday and Sunday when the habit has one,
   * the weekday list otherwise (workdays want lunch and evening; weekends can be spread out).
   */
  fun timesOn(day: LocalDate, weekdays: List<LocalTime>, weekend: List<LocalTime>?): List<LocalTime> =
    if (weekend != null && isWeekend(day)) weekend else weekdays

  fun isWeekend(day: LocalDate): Boolean = day.dayOfWeek == java.time.DayOfWeek.SATURDAY || day.dayOfWeek == java.time.DayOfWeek.SUNDAY

  /**
   * The next time reminder [slot] fires strictly after [now]: the slot-th time of the first day (today
   * or later) whose list has that many. Null when no day of the week has it.
   */
  fun nextSlotTrigger(slot: Int, now: ZonedDateTime, timesFor: (LocalDate) -> List<LocalTime>): ZonedDateTime? {
    for (offset in 0L..7L) {
      val day = now.toLocalDate().plusDays(offset)
      val time = timesFor(day).getOrNull(slot) ?: continue
      val at = ZonedDateTime.of(day, time, now.zone)
      // A slot in a spring-forward gap moves to the first valid instant (ZonedDateTime.of does that).
      if (at.isAfter(now)) return at
    }
    return null
  }

  /** How late a reminder may still go out: past this it's about a moment that has gone. */
  const val MAX_LATE_MILLIS = 60 * 60 * 1000L

  /**
   * Whether the alarm meant for [scheduledAt] fires too late to remind: on another day than it was
   * meant for (a slot of last night delivered after midnight would nag about the new day), or more
   * than [MAX_LATE_MILLIS] after its time (a phone that slept through it). The slot is rescheduled
   * either way. Null (an alarm set before the time was carried) is never late.
   */
  fun tooLate(scheduledAt: ZonedDateTime?, now: ZonedDateTime): Boolean {
    if (scheduledAt == null) return false
    val at = scheduledAt.withZoneSameInstant(now.zone)
    return at.toLocalDate() != now.toLocalDate() || java.time.Duration.between(at, now).toMillis() > MAX_LATE_MILLIS
  }

  /**
   * The latest slot of today that has already passed, if any. Used to catch up once when alarms were
   * lost (phone off or rebooting at reminder time, clock changed).
   */
  fun lastPassedSlot(times: List<LocalTime>, now: LocalTime): Int? = times.indexOfLast { !it.isAfter(now) }.takeIf { it >= 0 }
}

data class ReminderText(val title: String, val body: String)

/** What a habit comes after in the day: something already done daily is a better cue than a time. */
object Anchor {
  /** The longest one Home's compact label has room for, with "After" and without the habit's name. */
  const val MAX_LENGTH = 20

  /** As typed, without a leading "after" (the copy adds it); null when there's nothing left. */
  fun clean(text: String): String? = text.trim().replace(Regex("^after(\\s+|$)", RegexOption.IGNORE_CASE), "").ifBlank { null }

  fun phrase(anchor: String): String = "After $anchor"

  /**
   * Whether the day's [first] reminder is around the time the anchor was set for, the first one on
   * weekdays: with other times at the weekend, "After lunch" would go out at eight in the morning.
   */
  fun fits(first: LocalTime?, weekdayFirst: LocalTime?): Boolean =
    first != null && weekdayFirst != null && java.time.Duration.between(weekdayFirst, first).abs() <= java.time.Duration.ofHours(2)

  // Placeholders: {after} "After lunch", {Anchor} "Lunch", {anchor} "lunch", {subject} the topic or the habit, {minutes}.
  // An anchor is a noun or an -ing form ("brushing my teeth"): every line has to read well with both.
  private val leads =
    mapOf(
      SessionKind.STUDY to listOf("{after}, {subject}.", "{subject}, right after {anchor}.", "{after}, {minutes} on {subject}."),
      SessionKind.MEDITATION to listOf("{after}, {minutes} of quiet.", "{Anchor}, then sit down and breathe.", "{after}, do nothing for {minutes}."),
      SessionKind.READING to listOf("{after}, {minutes} with your book.", "From {anchor} straight to a few pages.", "{after}, find a quiet corner and read."),
      SessionKind.CHORES to listOf("{after}, give the place {minutes}.", "{Anchor}, then one lap around the house.", "Straight from {anchor} to one small thing around the house."),
      SessionKind.OTHER to listOf("{after}, {minutes} of {subject}.", "{Anchor}, then {subject}."),
    )

  /** The first reminder's title, as a sentence built around the anchor; the same all day. */
  fun lead(anchor: String, session: SessionKind, subject: String, day: LocalDate, minutes: Int?): String {
    val pool = leads.getValue(session)
    val line = pool[Math.floorMod(day.toEpochDay(), pool.size.toLong()).toInt()]
    // Typed as his ("brushing my teeth"), said to him.
    val cue = anchor.replace(Regex("\\bmy\\b", RegexOption.IGNORE_CASE), "your")
    return withMinutes(line, minutes).replace("{after}", phrase(cue)).replace("{Anchor}", cue.replaceFirstChar { it.uppercase() }).replace("{anchor}", cue).replace("{subject}", subject)
  }
}

/** Reminder copy. Picks are seeded by day and slot, so a re-posted reminder keeps its wording. */
object ReminderMessages {
  private val studyNudges =
    listOf(
      "%s is still waiting. {Minutes}, not three hours.",
      "The laptop is right there. So is the notebook. Only %s is missing.",
      "Friendly reminder (for now): %s.",
      "{Minutes}. One sitting. %s. Go.",
      "Bruh. Keep {minutes} of tonight for %s.",
      "Before the evening fills up: %s.",
    )
  private val studyPushes =
    listOf(
      "Haven't seen you study today. %s, remember?",
      "One episode less tonight, {minutes} of %s more.",
    )
  private val simpleNudges =
    listOf(
      "%s: a few minutes now beats none later.",
      "Friendly reminder (for now): %s.",
      "%s. Sit down, start the timer.",
    )
  private val simplePushes =
    listOf(
      "Still no %s today. A few minutes still count.",
      "The day is getting away. %s first.",
    )
  private val lastCallStreak =
    listOf(
      "Your %2\$d-day streak dies at midnight. %1\$s. Now.",
      "Throwing away %3\$s for a night on the couch? %1\$s.",
      "Last call. %3\$s, gone at midnight. %1\$s.",
    )
  /** The day after a miss, when a streak was alive the day before: one slip, not two. */
  private val openingSlipped =
    listOf(
      "Yesterday slipped. Don't make it two.",
      "One missed day is a blip. Today decides if it stays one.",
      "Yesterday got away. Today doesn't have to.",
    )
  private val lastCallSlipped =
    listOf(
      "Missed yesterday. Miss today too and it's a pattern. %1\$s, now.",
      "One missed day is a blip. Two is a habit of not. %1\$s.",
    )
  private val lastCallNoStreak =
    listOf(
      "Nothing logged today. There's still time for %1\$s.",
      "Streak at zero. Zero plus one is one: %1\$s.",
    )

  /**
   * [subject] is what the reminder is about: the habit name, or today's topic for a study habit.
   * [openingBody] replaces the default streak line of the first reminder (e.g. the topic's first question);
   * [nudgeBody] replaces the generic line of the reminders in between (e.g. a chores check). The last
   * call always talks about the streak. [slipped]: yesterday was missed with a streak alive before it
   * (HabitSummary.slipped). [minutes]: the habit's usual session, for the lines that name it; without
   * it they say "a few minutes". [session]: what kind of session it is; its smallest one
   * that counts closes the last call. With an [anchor] the first reminder's title is a sentence around
   * it (Anchor.lead); when it's also the only one of the day it keeps the opening's calm body, since
   * "gone at midnight" and "no energy left?" make no sense right after lunch.
   */
  fun text(subject: String, kind: HabitKind, tone: Tone, streak: Int, day: LocalDate, slot: Int, openingBody: String? = null, nudgeBody: String? = null, slipped: Boolean = false, minutes: Int? = null, anchor: String? = null, session: SessionKind? = null): ReminderText {
    val random = Random(day.toEpochDay() * 31 + slot)
    val streakLine =
      when {
        streak > 0 -> "${dayCount(streak)} so far."
        slipped -> openingSlipped[Math.floorMod(day.toEpochDay(), openingSlipped.size.toLong()).toInt()]
        else -> "No streak yet. Today works."
      }
    fun String.filled() = withMinutes(this, minutes)
    val least = session?.least?.let { "\n$it" }.orEmpty()
    val opening = openingBody?.let { "$it\n$streakLine" } ?: streakLine
    if (anchor != null && session != null && slot == 0) return ReminderText(Anchor.lead(anchor, session, subject, day, minutes), opening)
    return when (tone) {
      Tone.OPENING -> ReminderText("Today: $subject", opening)
      Tone.NUDGE -> ReminderText(subject, nudgeBody ?: pool(kind, studyNudges, simpleNudges).random(random).filled().format(subject))
      Tone.PUSH -> ReminderText(subject, nudgeBody ?: pool(kind, studyPushes, simplePushes).random(random).filled().format(subject))
      Tone.LAST_CALL ->
        ReminderText(
          "$subject · last call",
          (if (streak > 0) lastCallStreak else if (slipped) lastCallSlipped else lastCallNoStreak).random(random).format(subject, streak, dayCount(streak)) + least,
        )
    }
  }

  private fun pool(kind: HabitKind, study: List<String>, simple: List<String>) = if (kind == HabitKind.STUDY) study else simple
}

/**
 * Fills "{minutes}" ("30 minutes") and "{Minutes}" (the same at the start of a sentence) with a
 * session's length, or "a few minutes" when there's none to name.
 */
fun withMinutes(line: String, minutes: Int?): String {
  val text = minutes?.let { if (it == 1) "1 minute" else "$it minutes" } ?: "a few minutes"
  return line.replace("{minutes}", text).replace("{Minutes}", text.replaceFirstChar { it.uppercase() })
}
