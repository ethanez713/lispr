package com.ezhou.sttbutton

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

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
}
