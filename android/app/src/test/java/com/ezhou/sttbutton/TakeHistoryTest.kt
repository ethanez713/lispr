package com.ezhou.sttbutton

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset

class TakeHistoryTest {
    private val file: File = Files.createTempDirectory("take-history").resolve("edits.jsonl").toFile()

    private fun line(minute: Int, text: String, view: String = "app:id/box") =
        """{"event":"insert","ts":"2026-10-05T12:${minute.toString().padStart(2, '0')}:00Z","pkg":"app","cleaned":"$text","field_view_id":"$view"}""" + "\n"

    @Test
    fun given_no_log_when_read_then_there_are_no_takes() {
        val read = TakeHistory(file).read()

        assertEquals(emptyList<RecentTake>(), read.takes)
        assertEquals(0L, read.logBytes)
    }

    @Test
    fun given_a_log_that_grows_when_read_again_then_the_new_takes_and_fields_join_the_old() {
        val history = TakeHistory(file)
        file.writeText(line(1, "one") + "{not json\n" + line(2, "two", "app:id/title"))
        assertEquals(listOf("two", "one"), history.read().takes.map { it.text })

        file.appendText(line(3, "three ’"))
        file.appendText(line(4, "four"))
        val read = history.read()

        assertEquals(listOf("four", "three ’", "two", "one"), read.takes.map { it.text })
        assertEquals(listOf("app:id/title", "app:id/box"), read.fields.map { it.viewId })
    }

    @Test
    fun given_a_log_that_has_not_changed_when_read_again_then_nothing_is_built_anew() {
        file.writeText(line(1, "one"))
        val history = TakeHistory(file)

        assertSame(history.read(), history.read())
    }

    @Test
    fun given_a_log_whose_oldest_lines_were_dropped_when_read_then_it_is_read_from_the_start() {
        file.writeText(line(1, "one") + line(2, "two"))
        val history = TakeHistory(file)
        history.read()

        file.writeText(line(2, "two") + line(3, "three") + line(4, "four"))

        assertEquals(listOf("four", "three", "two"), history.read().takes.map { it.text })
    }

    @Test
    fun given_takes_over_weeks_when_counted_then_the_figures_cover_today_and_seven_days() {
        fun take(at: String, text: String, ms: Long?, outcome: TakeOutcome = TakeOutcome.INSERTED) =
            RecentTake(Instant.parse(at), "app", text, ms, outcome = outcome)
        val takes = listOf(
            take("2026-10-10T09:00:00Z", "one two", 4_000),
            take("2026-10-10T00:00:00Z", "three", null, TakeOutcome.COPIED),
            take("2026-10-04T00:00:00Z", "four five six", 8_000, TakeOutcome.UNCONFIRMED),
            take("2026-10-03T23:59:59Z", "too old to count", 90_000, TakeOutcome.LOST),
        )

        val stats = TakeStats.of(takes, Instant.parse("2026-10-10T12:00:00Z"), ZoneOffset.UTC)

        assertEquals(TakeStats(today = 2, words = 6, averageMs = 6_000, notInserted = 1), stats)
        assertEquals(TakeStats(0, 0, null, 0), TakeStats.of(emptyList(), Instant.EPOCH, ZoneOffset.UTC))
    }
}
