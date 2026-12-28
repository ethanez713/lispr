package com.ezhou.sttbutton

import org.junit.Assert.assertEquals
import org.junit.Test

class LevelHistoryTest {
    private val history = LevelHistory(size = 4, periodMs = 100)

    private fun levels() = List(4) { history[it] }

    @Test
    fun given_frames_between_two_readings_when_advanced_then_the_row_moves_by_the_time_passed() {
        history.advance(1_000) { 0.5 }
        val moved = listOf(1_025L, 1_050L, 1_075L).map { now -> history.advance(now) { error("no reading is due") }; history.progress }
        assertEquals(listOf(0.25f, 0.5f, 0.75f), moved)
    }

    @Test
    fun given_a_reading_is_due_when_advanced_then_place_and_progress_change_together() {
        history.advance(1_000) { 0.1 }
        history.advance(1_110) { 0.2 }
        assertEquals(listOf(0.0, 0.0, 0.1, 0.2), levels())
        assertEquals(0.1f, history.progress, 1e-6f)
    }

    @Test
    fun given_more_readings_than_fit_when_read_then_the_latest_are_kept_oldest_first() {
        listOf(0.1, 0.2, 0.3, 0.4, 0.5).forEachIndexed { i, level -> history.advance(1_000L + i * 100) { level } }
        assertEquals(listOf(0.2, 0.3, 0.4, 0.5), levels())
    }

    @Test
    fun given_a_late_frame_when_advanced_then_the_missed_readings_are_filled_in() {
        history.advance(1_000) { 0.1 }
        history.advance(1_250) { 0.3 }
        assertEquals(listOf(0.0, 0.1, 0.3, 0.3), levels())
        assertEquals(0.5f, history.progress, 1e-6f)
    }

    @Test
    fun given_a_long_pause_when_advanced_then_only_one_reading_is_taken() {
        history.advance(1_000) { 0.1 }
        history.advance(60_000) { 0.9 }
        assertEquals(listOf(0.0, 0.0, 0.1, 0.9), levels())
    }
}
