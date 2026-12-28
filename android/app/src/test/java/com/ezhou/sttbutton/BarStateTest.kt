package com.ezhou.sttbutton

import org.junit.Assert.assertEquals
import org.junit.Test

class BarStateTest {
    @Test
    fun given_text_with_no_field_when_it_is_copied_or_not_then_the_notice_says_which_and_why() {
        assertEquals(BarNotice.COPIED_FIELD_CLOSED, BarNotice.unplaced(DiscardReason.NO_FIELD, copied = true))
        assertEquals(BarNotice.COPIED_APP_CHANGED, BarNotice.unplaced(DiscardReason.PACKAGE, copied = true))
        assertEquals(BarNotice.NOT_COPIED, BarNotice.unplaced(DiscardReason.PACKAGE, copied = false))
    }

    @Test
    fun given_a_length_when_shown_then_it_is_minutes_and_seconds() {
        assertEquals(listOf("0:00", "0:09", "1:00", "12:30"), listOf(-5L, 9_999L, 60_000L, 750_400L).map(::clockTime))
    }

    @Test
    fun given_more_levels_than_fit_when_read_then_the_latest_are_kept_oldest_first() {
        val levels = LevelHistory(3)
        for (level in listOf(0.1, 0.2, 0.3, 0.4)) levels.add(level)

        assertEquals(listOf(0.2, 0.3, 0.4), List(3) { levels[it] })
    }
}
