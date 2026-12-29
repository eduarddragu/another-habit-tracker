package dev.eduarddragu.anotherhabittracker.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.eduarddragu.anotherhabittracker.HabitApp
import dev.eduarddragu.anotherhabittracker.data.Entry
import dev.eduarddragu.anotherhabittracker.data.Habit
import dev.eduarddragu.anotherhabittracker.data.HabitStatus
import dev.eduarddragu.anotherhabittracker.data.reminderTimesOn
import dev.eduarddragu.anotherhabittracker.data.sessionKind
import dev.eduarddragu.anotherhabittracker.domain.Anchor
import dev.eduarddragu.anotherhabittracker.domain.Books
import dev.eduarddragu.anotherhabittracker.domain.Certs
import dev.eduarddragu.anotherhabittracker.domain.Chores
import dev.eduarddragu.anotherhabittracker.domain.EntryType
import dev.eduarddragu.anotherhabittracker.domain.Journal
import dev.eduarddragu.anotherhabittracker.domain.LogRecord
import dev.eduarddragu.anotherhabittracker.domain.PickKind
import dev.eduarddragu.anotherhabittracker.domain.Practices
import dev.eduarddragu.anotherhabittracker.domain.RecapHabit
import dev.eduarddragu.anotherhabittracker.domain.ReminderMessages
import dev.eduarddragu.anotherhabittracker.domain.ReminderPlan
import dev.eduarddragu.anotherhabittracker.domain.ReminderText
import dev.eduarddragu.anotherhabittracker.domain.SessionKind
import dev.eduarddragu.anotherhabittracker.domain.SessionPhase
import dev.eduarddragu.anotherhabittracker.domain.SessionTimer
import dev.eduarddragu.anotherhabittracker.domain.Tone
import dev.eduarddragu.anotherhabittracker.domain.WeeklyRecap
import dev.eduarddragu.anotherhabittracker.domain.parseReminderTimes
import dev.eduarddragu.anotherhabittracker.widget.HabitWidgets
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.launch

/**
 * Runs [block] off the main thread while keeping the broadcast alive until it finishes. Failures are
 * logged, never thrown: an exception here would crash the process on every alarm.
 */
private fun BroadcastReceiver.runAsync(context: Context, block: suspend (HabitApp) -> Unit) {
  val app = context.applicationContext as HabitApp
  val pending = goAsync()
  app.appScope.launch {
    try {
      block(app)
    } catch (error: Exception) {
      Log.e(HabitApp.TAG, "${this@runAsync.javaClass.simpleName} failed", error)
    } finally {
      pending.finish()
    }
  }
}

/** What a reminder of [habit] says today at [slot]; the settings' preview shows the same text. */
fun reminderText(habit: Habit, status: HabitStatus, tone: Tone, slot: Int): ReminderText {
  // Study reminders talk about today's topic and open with its first guiding question; meditation
  // ones open with today's practice and its first step, then ask the journaling question; reading ones
  // talk about the book on the go; chores ones ask about a different check each time.
  val topic = status.pick?.topic
  val minutes = SessionTimer.defaultMinutes(habit.kind, habit.sessionMinutes)
  val book = status.books?.let { Books.day(it, status.today, status.doneToday, minutes, status.summary.daysOff) }
  val practice = if (habit.sessionKind == SessionKind.MEDITATION) Practices.forDay(status.today) else null
  val chores = if (habit.sessionKind == SessionKind.CHORES) Chores.reminderLine(status.today, slot) else null
  return ReminderMessages.text(
    subject = topic?.title ?: practice?.title?.takeIf { tone == Tone.OPENING } ?: habit.name,
    kind = habit.kind,
    tone = tone,
    streak = status.streak,
    day = status.today,
    slot = slot,
    openingBody = topic?.hints?.firstOrNull() ?: practice?.steps?.firstOrNull() ?: book?.line ?: chores,
    // The question on paper once, then the usual lines: the same text twice doesn't push.
    // From exam day on, the nudges ask how it went instead of pushing more study.
    nudgeBody = chores ?: book?.line ?: Journal.promptFor(habit.name, status.today).takeIf { slot == 1 } ?: Certs.countdown(habit.examDate, status.today).takeIf { status.pick?.kind == PickKind.CERT && Certs.examReached(habit.examDate, status.today) },
    slipped = status.summary.slipped,
    minutes = minutes,
    anchor = habit.anchor?.takeIf { Anchor.fits(habit.reminderTimesOn(status.today).firstOrNull(), parseReminderTimes(habit.reminderTimes).firstOrNull()) },
    session = habit.sessionKind,
  )
}

/** Posts the reminder of [slot] for [habit] if its day is still open and he isn't already on it. */
private suspend fun remind(context: Context, app: HabitApp, habit: Habit, slot: Int) {
  val times = habit.reminderTimesOn(app.repository.today())
  if (slot >= times.size) return
  val status = app.repository.status(habit.id) ?: return
  if (!status.summary.dayOpen) return
  // In a session on it right now: no nagging. A paused one doesn't count: paused and forgotten, the
  // reminders (the last call above all) are what's left to save the day.
  app.sessions.session.value?.let { if (it.habitId == habit.id && it.day == status.today && it.phase(app.sessions.now()).let { phase -> phase == SessionPhase.RUNNING || phase == SessionPhase.OVERTIME }) return }
  val tone = ReminderPlan.tone(slot, times.size)
  if (ReminderPlan.quieted(tone, System.currentTimeMillis(), app.quiet.until(habit.id))) return
  Notifications.show(context, habit, reminderText(habit, status, tone, slot), tone, status.today)
  // The widget marks the last call: redrawn at its minute, since nothing else changes then.
  if (tone == Tone.LAST_CALL) HabitWidgets.refresh(context)
}

/** Fired by the alarm of one reminder slot. */
class ReminderReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != ACTION_REMIND) return
    val habitId = intent.getLongExtra(EXTRA_HABIT_ID, -1)
    val slot = intent.getIntExtra(EXTRA_SLOT, -1)
    if (habitId < 0 || slot < 0) return
    val scheduledAt = intent.getLongExtra(EXTRA_TRIGGER_AT, -1).takeIf { it >= 0 }?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()) }
    runAsync(context) { app ->
      val habit = app.repository.habit(habitId) ?: return@runAsync
      // Keep the chain going first, even if this reminder turns out to be unnecessary.
      app.scheduler.schedule(habit)
      // Delivered late (deep sleep, or last night's slot after midnight): the moment has passed.
      if (ReminderPlan.tooLate(scheduledAt, ZonedDateTime.now())) return@runAsync
      remind(context, app, habit, slot)
    }
  }

  companion object {
    const val ACTION_REMIND = "dev.eduarddragu.anotherhabittracker.REMIND"
    const val EXTRA_HABIT_ID = "habit_id"
    const val EXTRA_SLOT = "slot"
    /** When the alarm was meant to fire (epoch millis). */
    const val EXTRA_TRIGGER_AT = "trigger_at"
  }
}

/**
 * Just after midnight: yesterday's reminders are stale, the day moves on, widgets roll over, every
 * reminder chain is renewed (a slot whose receiver once failed would otherwise stay silent), the next
 * midnight is booked, and the day that just ended goes into the backup.
 */
class MidnightReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != ACTION_MIDNIGHT) return
    runAsync(context) { app ->
      app.scheduler.scheduleMidnightRefresh()
      app.repository.refreshDay()
      // Only yesterday's reminders: one set in the first half minute of today stays up.
      Notifications.dismissAll(context, postedBefore = app.repository.today().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli())
      // A session from an earlier day: see endsAtMidnight (ended without a chime at this hour); a
      // finished one never logged is let go the night after.
      app.sessions.session.value?.let {
        val today = app.repository.today()
        if (it.endsAtMidnight(today, app.sessions.now())) Sessions.endQuietly(app)
        else if (it.finishedAt != null && it.day < today.minusDays(1)) Sessions.clear(app)
      }
      app.scheduler.scheduleAll(app.repository.habits())
      HabitWidgets.refresh(context)
      app.backups.scheduleSave(delayMinutes = 0)
    }
  }

  companion object {
    const val ACTION_MIDNIGHT = "dev.eduarddragu.anotherhabittracker.MIDNIGHT"
  }
}

/**
 * Alarms don't survive a reboot, and wall-clock changes invalidate them: schedule everything again.
 * After a reboot a reminder may have been missed, so the latest past slot of a still-open day is
 * posted once (unless its notification is already up). Clock and timezone changes only reschedule:
 * the phone corrects its clock every day or two, and posting then would bring back a reminder that
 * was already swiped away. App updates keep alarms, so they only reschedule too.
 */
class RescheduleReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action !in HANDLED) return
    val catchUp = intent.action == Intent.ACTION_BOOT_COMPLETED
    runAsync(context) { app ->
      val habits = app.repository.habits()
      app.repository.refreshDay()
      Sessions.settle(app)
      Sessions.refresh(app)
      app.scheduler.scheduleAll(habits)
      app.scheduler.scheduleMidnightRefresh()
      if (catchUp) {
        val now = LocalTime.now()
        habits
          .filterNot { Notifications.isShowing(context, it.id) }
          .forEach { habit -> ReminderPlan.lastPassedSlot(habit.reminderTimesOn(app.repository.today()), now)?.let { remind(context, app, habit, it) } }
      }
      HabitWidgets.refresh(context)
    }
  }

  private companion object {
    val HANDLED =
      setOf(
        Intent.ACTION_BOOT_COMPLETED,
        Intent.ACTION_MY_PACKAGE_REPLACED,
        Intent.ACTION_TIME_CHANGED,
        Intent.ACTION_TIMEZONE_CHANGED,
      )
  }
}

/** The buttons on a reminder that act without opening the app: "Done" and "On it", and Undo after Done. */
class NotificationActionReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val habitId = intent.getLongExtra(EXTRA_HABIT_ID, -1)
    if (habitId < 0) return
    when (intent.action) {
      ACTION_DONE ->
        runAsync(context) { app ->
          val status = app.repository.status(habitId) ?: return@runAsync
          // Last night's reminder, tapped in the seconds before midnight clears it: done yesterday.
          val reminded = intent.getLongExtra(EXTRA_DAY, Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE }?.let(LocalDate::ofEpochDay)
          val yesterday = reminded == status.today.minusDays(1)
          // Logged like the form would, with the minutes of the last session when they were a usual
          // length, and for a reading habit the book on the go, so the read list keeps its time.
          val logged =
            if (yesterday || status.summary.dayOpen) {
              val last = status.recent.firstOrNull { it.type == EntryType.SESSION }?.minutes
              // "Just 2 min" on the last call says its own minutes.
              val minutes = intent.getIntExtra(EXTRA_MINUTES, 0).takeIf { it > 0 } ?: SessionTimer.doneMinutes(last, status.habit.kind, status.habit.sessionMinutes)
              val book = status.books?.current
              app.repository.logSessionIfMissing(Entry(habitId = habitId, day = if (yesterday) status.today.minusDays(1) else status.today, minutes = minutes, track = book?.title, module = book?.author))
            } else null
          // The reminder makes way for "Logged." with the streak it made, and Undo for a pocket tap.
          if (logged != null) {
            val streak = app.repository.status(habitId)?.streak ?: 0
            Notifications.showLogged(context, status.habit, logged, streak)
            changed(app)
          } else Notifications.dismiss(context, habitId)
        }
      ACTION_UNDO ->
        runAsync(context) { app ->
          val entryId = intent.getLongExtra(EXTRA_ENTRY_ID, -1)
          // Only a session of this habit: the id came with the confirmation, and nothing else is undone.
          val entry = app.repository.entry(entryId)
          if (entry != null && entry.habitId == habitId && entry.type == EntryType.SESSION) app.repository.deleteSession(entryId)
          Notifications.dismiss(context, habitId)
          changed(app)
        }
      ACTION_ON_IT -> {
        (context.applicationContext as HabitApp).quiet.quietFor(habitId, ReminderPlan.ON_IT_MILLIS)
        Notifications.dismiss(context, habitId)
      }
    }
  }

  /**
   * The app's own observer skips the first statuses it sees, and in a process started by this tap
   * those may already include the change: the widget and the backup are asked for here too.
   */
  private suspend fun changed(app: HabitApp) {
    app.backups.scheduleSave()
    HabitWidgets.refresh(app)
  }

  companion object {
    const val ACTION_DONE = "dev.eduarddragu.anotherhabittracker.DONE"
    const val ACTION_ON_IT = "dev.eduarddragu.anotherhabittracker.ON_IT"
    const val ACTION_UNDO = "dev.eduarddragu.anotherhabittracker.UNDO_DONE"
    const val EXTRA_HABIT_ID = "habit_id"
    const val EXTRA_ENTRY_ID = "entry_id"
    const val EXTRA_DAY = "day"
    const val EXTRA_MINUTES = "minutes"
  }
}

/** Monday morning: last week in one notification, then the next one is set. */
class RecapReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != ACTION_RECAP) return
    runAsync(context) { app ->
      app.scheduler.scheduleRecap()
      postRecap(app)
    }
  }

  companion object {
    const val ACTION_RECAP = "dev.eduarddragu.anotherhabittracker.RECAP"
  }
}

/** Monday morning: the week that ended yesterday. */
private suspend fun postRecap(app: HabitApp) {
  // A paused habit is out of the week, and doesn't hold back the others' recap.
  val statuses = app.repository.statuses().filter { it.habit.pausedOn == null }
  val lastDay = app.repository.today().minusDays(1)
  val daysOff = app.repository.daysOff()
  if (statuses.isEmpty() || WeeklyRecap.skip(statuses.any { it.summary.pausedToday }, daysOff, lastDay)) return
  val habits =
    statuses.map { status ->
      // A week cut by a fresh start (or a pause) counts from there, sessions and missed days alike.
      val counted = status.recent.filter { entry -> status.habit.freshStart?.let { entry.day.isBefore(it) } != true }
      RecapHabit(status.habit.name, status.habit.kind, counted.map { LogRecord(it.day, it.type, it.score, it.minutes, it.topicId) }, status.streak, status.since)
    }
  val curriculum = app.repository.curriculum
  val recap = WeeklyRecap.build(habits, lastDay, daysOff) { curriculum.topicById[it]?.title }
  // Nothing of that week counts (all of it before a fresh start): no verdict on it.
  if (recap.body.isNotEmpty()) Notifications.showRecap(app, recap)
}
