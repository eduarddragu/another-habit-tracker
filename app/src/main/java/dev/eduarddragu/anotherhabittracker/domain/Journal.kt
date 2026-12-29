package dev.eduarddragu.anotherhabittracker.domain

import java.time.LocalDate
import kotlin.random.Random

/**
 * Journaling's question of the day, to answer on paper: the app asks and never stores the answer.
 * Like Practices, a fixed shuffled cycle; its length shares no factor with theirs, so the same
 * practice and question don't keep meeting. Original copy.
 */
object Journal {
  val all =
    listOf(
      "What took up the most room in your head today?",
      "What did you put off, and what was in the way?",
      "What would today look like told by someone else?",
      "Which conversation is still going on in your head?",
      "What went better than you expected?",
      "What are you carrying that isn't yours to carry?",
      "What did you say yes to and wish you hadn't?",
      "When did you last lose track of time?",
      "What do you keep explaining to yourself?",
      "What would make tomorrow a little easier?",
      "What did your body tell you today?",
      "What are you waiting for?",
      "What did you change your mind about lately?",
      "Which small thing annoyed you, and what was under it?",
      "What do you want more of this month?",
      "What could you stop doing without anyone noticing?",
      "What did you learn today, in one sentence?",
      "What are you avoiding looking at?",
      "Who crossed your mind today?",
      "What would you do with a free afternoon and no phone?",
      "What does enough look like today?",
      "What surprised you this week?",
      "What do you want to remember about today?",
      "What is one thing you handled well?",
      "What would you tell a friend in your place?",
      "Where did your attention go when nobody asked for it?",
      "What are you ready to leave behind on this page?",
    )

  private val order = all.indices.shuffled(Random(JOURNAL_SEED))

  /** Today's question for a habit with "journal" in its name, the same all day; null for any other. */
  fun promptFor(name: String, day: LocalDate): String? =
    if (name.contains("journal", ignoreCase = true)) all[order[Math.floorMod(day.toEpochDay(), all.size.toLong()).toInt()]] else null

  private const val JOURNAL_SEED = 23
}
