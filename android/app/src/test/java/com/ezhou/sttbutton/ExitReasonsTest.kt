package com.ezhou.sttbutton

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExitReasonsTest {
    @Test
    fun given_exit_records_when_filtered_then_only_those_after_the_newest_logged_exit_remain_oldest_first() {
        fun exit(ms: Long) = ExitRecord(ms, "LOW_MEMORY", 0, 100, 1, 1, null)
        val fresh = ExitReasons.fresh(listOf(exit(300), exit(100), exit(200)), 150)

        assertEquals(listOf(200L, 300L), fresh.map { it.timestampMs })
        assertEquals(3, ExitReasons.fresh(listOf(exit(1), exit(2), exit(3)), null).size)
    }

    @Test
    fun given_log_lines_when_scanned_then_the_newest_exit_timestamp_is_found() {
        val lines = listOf(
            """{"event":"insert","ts":"2026-10-01T10:00:00Z"}""",
            """{"event":"exit","ts":"2026-10-01T09:00:00Z","reason":"CRASH"}""",
            """{"event":"exit","ts":"2026-10-01T11:00:00Z","reason":"LOW_MEMORY"}""",
        )

        assertEquals(Instant.parse("2026-10-01T11:00:00Z").toEpochMilli(), ExitReasons.newestLogged(lines))
        assertNull(ExitReasons.newestLogged(listOf(lines[0])))
    }
}
