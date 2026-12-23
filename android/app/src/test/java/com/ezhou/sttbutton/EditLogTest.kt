package com.ezhou.sttbutton

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.Instant

class EditLogTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun given_lines_when_written_then_each_is_one_json_object_with_nulls_kept() {
        val file = File(folder.root, "logs/edits.jsonl")
        val log = EditLog(file)

        log.write("start", "a", "pkg" to "app\nname", tsMs = 0)
        log.write("exit", "", "reason" to null)

        val (start, exit) = file.readLines().map(::JSONObject)
        assertEquals("app\nname", start.getString("pkg"))
        assertEquals("1970-01-01T00:00:00Z", start.getString("ts"))
        assertTrue(exit.isNull("reason") && exit.has("reason") && !exit.has("id"))
    }

    @Test
    fun given_a_file_that_cannot_be_written_when_a_line_is_logged_then_the_failure_is_reported_and_not_thrown() {
        val failures = mutableListOf<IOException>()

        EditLog(folder.newFolder("edits.jsonl")) { failures += it }.write("start", "a")

        assertEquals(1, failures.size)
    }

    private val now = Instant.parse("2026-06-01T00:00:00Z")

    private fun logOf(vararg daysOld: Long): File {
        val file = File(folder.root, "edits.jsonl")
        val log = EditLog(file)
        for (days in daysOld) log.write("insert", "$days", "cleaned" to "caf\u00e9 \u6f22", tsMs = now.minus(Duration.ofDays(days)).toEpochMilli())
        return file
    }

    private fun ids(file: File) = file.readLines().map { JSONObject(it).getString("id") }

    @Test
    fun given_a_log_over_its_size_when_pruned_then_the_oldest_lines_go_until_it_fits() {
        val file = logOf(400, 300, 200, 100)
        val lastTwo = file.readLines().takeLast(2).sumOf { it.toByteArray().size + 1 }.toLong()

        EditLog(file).prune(now, keepBytes = lastTwo + 1)

        assertEquals(listOf("200", "100"), ids(file).takeLast(2))
        assertTrue(file.length() >= lastTwo)
        assertEquals("caf\u00e9 \u6f22", JSONObject(file.readLines().last()).getString("cleaned"))
    }

    @Test
    fun given_a_log_over_its_size_when_pruned_then_no_line_of_the_last_ninety_days_goes() {
        val file = logOf(100, 91, 89, 10, 1)

        EditLog(file).prune(now, keepBytes = 1)

        assertEquals(listOf("89", "10", "1"), ids(file))
    }

    @Test
    fun given_old_lines_in_a_log_within_its_size_when_pruned_then_all_stay() {
        val file = logOf(4000, 1)

        EditLog(file).prune(now, keepBytes = file.length())

        assertEquals(listOf("4000", "1"), ids(file))
    }

    @Test
    fun given_a_pruned_log_when_a_line_is_written_then_it_follows_the_kept_ones() {
        val file = logOf(100, 1)
        val log = EditLog(file)

        log.prune(now, keepBytes = 1)
        log.write("insert", "new")

        assertEquals(listOf("1", "new"), ids(file))
    }

    @Test
    fun given_a_log_longer_than_the_read_when_recent_lines_are_read_then_only_whole_lines_come_back() {
        val file = logOf(3, 2, 1)
        val lastLine = file.readLines().last().toByteArray().size + 1

        assertEquals(1, EditLog.recentLines(file, maxBytes = lastLine + 5L).size)
        assertEquals(3, EditLog.recentLines(file, maxBytes = file.length()).size)
    }
}
