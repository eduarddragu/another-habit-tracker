package dev.eduarddragu.anotherhabittracker.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** Runs the newest migration, as Room generated it, on a real SQLite database built from the exported schemas. */
class MigrationTest {
  private fun tables(version: Int): List<JsonObject> =
    Json.parseToJsonElement(File("schemas/dev.eduarddragu.anotherhabittracker.data.AppDatabase/$version.json").readText())
      .jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }

  private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

  private fun create(version: Int): SQLiteConnection =
    BundledSQLiteDriver().open(":memory:").also { db -> tables(version).forEach { db.execSQL(it.text("createSql").replace("\${TABLE_NAME}", it.text("tableName"))) } }

  private fun SQLiteConnection.rows(sql: String): List<List<String?>> =
    prepare(sql).use { row -> buildList { while (row.step()) add((0 until row.getColumnCount()).map { if (row.isNull(it)) null else row.getText(it) }) } }

  /** Name, type and NOT NULL of each column, whatever their order. */
  private fun SQLiteConnection.columns(table: String) = rows("SELECT name, type, \"notnull\" FROM pragma_table_info('$table') ORDER BY name")

  @Test
  fun from7To8KeepsTheDataAndRenamesMeditation() {
    val db = create(7)
    db.execSQL("INSERT INTO habits (id, name, kind, reminderTimes, position, sessionMinutes) VALUES (1, 'Study', 'STUDY', '09:30', 0, 45), (2, 'Meditation', 'SIMPLE', '13:00', 1, NULL)")
    db.execSQL("INSERT INTO entries (id, habitId, day, type, note, extraTopics, loggedAt) VALUES (5, 2, 20000, 'SESSION', 'kept', '', 1)")
    AppDatabase_AutoMigration_7_8_Impl().migrate(db)
    assertEquals(
      listOf(listOf("Study", "45", null, null, null), listOf("Meditation & Journaling", "10", null, null, null)),
      db.rows("SELECT name, sessionMinutes, freshStart, anchor, pausedOn FROM habits ORDER BY id"),
    )
    assertEquals(listOf(listOf("5", "kept")), db.rows("SELECT id, note FROM entries"))
    val expected = create(8)
    tables(8).map { it.text("tableName") }.forEach { assertEquals(it, expected.columns(it), db.columns(it)) }
  }
}
