package dev.eduarddragu.anotherhabittracker.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import dev.eduarddragu.anotherhabittracker.HabitApp
import dev.eduarddragu.anotherhabittracker.domain.HabitKind
import dev.eduarddragu.anotherhabittracker.domain.SessionPhase
import dev.eduarddragu.anotherhabittracker.ui.home.startSession
import dev.eduarddragu.anotherhabittracker.ui.home.suggestedMinutes
import kotlinx.coroutines.runBlocking

/** Today's habits, for (Another) Launcher's home, and starting a session from there. Only apps signed with the same key can ask. */
class GlanceProvider : ContentProvider() {
  private val app
    get() = context!!.applicationContext as HabitApp

  override fun onCreate() = true

  /** One row per habit in Home's order, paused ones left out. */
  override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
    val session = app.sessions.session.value
    return MatrixCursor(arrayOf("id", "name", "icon", "state", "minutes", "study")).apply {
      runBlocking { app.repository.statuses() }.filter { it.habit.pausedOn == null }.forEach { status ->
        val state =
          when {
            status.habit.id == session?.habitId -> if (session.phase(app.sessions.now()) == SessionPhase.FINISHED) "TO_LOG" else "SESSION"
            status.doneToday -> "DONE"
            status.summary.dayOpen -> "OPEN"
            else -> "OFF"
          }
        addRow(arrayOf<Any?>(status.habit.id, status.habit.name, status.habit.resolvedIcon.name, state, suggestedMinutes(status), if (status.habit.kind == HabitKind.STUDY) 1 else 0))
      }
    }
  }

  /** "start": a session of the usual length on the habit with the id [arg], unless one is already there (running, or over and not logged). */
  override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
    // Android checks the provider's permission on query, but not on call.
    context!!.enforceCallingPermission(PERMISSION, null)
    val id = arg?.toLongOrNull() ?: return null
    if (method == "start" && app.sessions.session.value == null) runBlocking { app.repository.status(id) }?.let { startSession(app, it, suggestedMinutes(it)) }
    return null
  }

  override fun getType(uri: Uri): String? = null

  override fun insert(uri: Uri, values: ContentValues?): Uri? = null

  override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

  override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

  companion object {
    private const val PERMISSION = "dev.eduarddragu.anotherhabittracker.permission.GLANCE"
    private val URI: Uri = Uri.parse("content://dev.eduarddragu.anotherhabittracker.glance")

    /** Something changed: a launcher showing it reads again. */
    fun changed(context: Context) = context.contentResolver.notifyChange(URI, null)
  }
}
