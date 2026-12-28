package com.ezhou.sttbutton

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewTextTest {
    @Test
    fun given_the_host_event_sequences_when_replayed_then_the_preview_words_after_each_event_match() {
        for (sequence in Fixtures.objects(Fixtures.vectors.getJSONArray("bubble"))) {
            val live = PreviewText()
            val slices = mutableListOf<String>()
            val events = sequence.getJSONArray("events")
            val expected = sequence.getJSONArray("after_each")
            for (i in 0 until events.length()) {
                val event = events.getJSONArray(i)
                when (event.getString(0)) {
                    "preview" -> live.preview(words(event.getJSONArray(1)))
                    "slice" -> {
                        slices += event.getString(2)
                        live.covered(event.getDouble(1), Pipeline.joinSlices(slices))
                    }
                }
                val shown = live.text()
                val want = expected.getJSONArray(i)
                assertEquals("${sequence.getString("name")} after event $i preview", want.getString(1), shown)
            }
        }
    }

    @Test
    fun given_streaming_tokens_when_grouped_then_a_leading_space_starts_a_word() {
        val words = PreviewText.wordsFromTokens(arrayOf(" me", "et", " at", " noon"), floatArrayOf(0.1f, 0.2f, 0.9f, 1.4f))

        assertEquals(listOf("meet", "at", "noon"), words.map { it.text })
        assertEquals(listOf(0.1, 0.9, 1.4), words.map { it.startS }.map { Math.round(it * 10) / 10.0 })
    }

    @Test
    fun given_a_listener_when_events_arrive_then_it_is_told_after_each() {
        val live = PreviewText()
        var calls = 0
        live.onChange = { calls++ }
        live.preview(emptyList())
        live.covered(1.0, "")

        assertEquals(2, calls)
    }

    @Test
    fun given_a_decode_when_it_covers_some_words_then_only_those_after_it_are_left() {
        val live = PreviewText()
        live.preview(listOf(PreviewWord("meet", 0.4), PreviewWord("at", 1.5), PreviewWord("noon", 2.1), PreviewWord("okay", 3.2)))
        assertEquals("meet at noon okay", live.text())

        live.covered(2.5, "Meet at noon.")

        assertEquals("okay", live.text())
    }

    private fun words(array: JSONArray) = List(array.length()) { i ->
        array.getJSONArray(i).let { PreviewWord(it.getString(0), it.getDouble(1)) }
    }
}
