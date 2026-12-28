package com.ezhou.sttbutton

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class RecentTakesTest {
    @Test
    fun given_malformed_lines_and_other_events_when_read_then_only_whole_inserts_and_clips_remain() {
        val lines = listOf(
            "",
            "   ",
            "{not json",
            """{"event":"start","id":"a","ts":"2026-10-05T12:00:00Z","pkg":"app.one"}""",
            """{"event":"discard","id":"a","ts":"2026-10-05T12:01:00Z","pkg":"app.one","reason":"empty","trigger":"stop"}""",
            """{"event":"edit","id":"b","ts":"2026-10-05T12:02:00Z","text_after":"later"}""",
            """{"event":"insert","ts":"2026-10-05T12:03:00Z","pkg":"app.one","raw":"heard it"}""",
            """{"event":"insert","ts":"not-a-time","pkg":"app.one","cleaned":"nope"}""",
            """{"event":"insert","ts":"2026-10-05T12:04:00Z","pkg":null,"cleaned":"no package"}""",
            """{"event":"clipboard","ts":"2026-10-05T12:05:00Z","pkg":"app.one","raw":"heard clip"}""",
            """{"event":"insert","ts":"2026-10-05T12:06:00Z","pkg":"app.one","cleaned":"Hello","raw":"hello"}""",
            """{"event":"clipboard","id":"c","ts":"2026-10-05T12:07:00Z","pkg":"app.two","text":"Copied","raw":"copied"}""",
            "[1, 2, 3]",
        )

        val takes = RecentTakes.fromLines(lines)

        assertEquals(listOf("Copied", "Hello"), takes.map { it.text })
        assertEquals(listOf("app.two", "app.one"), takes.map { it.pkg })
        assertEquals(Instant.parse("2026-10-05T12:07:00Z"), takes[0].at)
        assertEquals(listOf("c", null), takes.map { it.id })
        assertTrue(takes.none { it.text == "heard it" || it.text == "hello" || it.text == "nope" })
    }

    @Test
    fun given_lines_out_of_order_when_read_then_every_take_comes_newest_first() {
        val minutes = listOf(3, 1, 11, 0, 7, 2, 10, 4, 8, 5, 9, 6)
        val lines = mutableListOf(clip(30, "copied"))
        lines += minutes.map { insert(it, "text $it") }
        // Same clock time as an older line, written later, so the file order breaks the tie.
        lines += insert(4, "text 4 again")

        val takes = RecentTakes.fromLines(lines)

        assertEquals(
            listOf("copied", "text 11", "text 10", "text 9", "text 8", "text 7", "text 6", "text 5", "text 4 again", "text 4", "text 3", "text 2", "text 1", "text 0"),
            takes.map { it.text },
        )
        assertEquals("app.clip", takes[0].pkg)
    }

    @Test
    fun given_how_a_take_ended_when_read_then_its_outcome_length_and_styling_are_kept() {
        val at = "\"ts\":\"2026-10-05T12:00:00Z\",\"pkg\":\"app\""
        fun outcome(line: String) = RecentTakes.parse(line)?.outcome

        val whole = RecentTakes.parse("""{"event":"insert",$at,"cleaned":"a b","audio_ms":4200,"copied":false,"style":{"styling":"casual"}}""")!!
        assertEquals(TakeOutcome.INSERTED, whole.outcome)
        assertEquals(4200L, whole.audioMs)
        assertEquals("casual", whole.styling)
        assertEquals(TakeOutcome.UNCONFIRMED, outcome("""{"event":"insert",$at,"cleaned":"a","copied":true}"""))
        assertEquals(TakeOutcome.COPIED, outcome("""{"event":"clipboard",$at,"text":"a"}"""))
        assertEquals(TakeOutcome.LOST, outcome("""{"event":"clipboard",$at,"text":"a","copied":false}"""))
    }

    private fun insert(minute: Int, cleaned: String) =
        """{"event":"insert","ts":"2026-10-05T12:${minute.toString().padStart(2, '0')}:00Z","pkg":"app.insert","cleaned":"$cleaned","raw":"raw $cleaned"}"""

    private fun clip(minute: Int, text: String) =
        """{"event":"clipboard","ts":"2026-10-05T12:${minute.toString().padStart(2, '0')}:00Z","pkg":"app.clip","text":"$text","raw":"raw $text"}"""
}
