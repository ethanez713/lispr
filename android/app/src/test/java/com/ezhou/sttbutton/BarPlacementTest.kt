package com.ezhou.sttbutton

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BarPlacementTest {
    private val area = BarPlacement.Area(left = 20, top = 100, right = 1000, bottom = 1500)
    private fun bottom(vararg obstacles: Bounds) = BarPlacement.bottom(area, height = 130, gap = 15, obstacles.toList())

    @Test
    fun given_nothing_in_the_way_when_placed_then_the_bar_is_at_the_areas_foot() {
        assertEquals(1500, bottom())
        assertEquals(1500, bottom(Bounds(0, 200, 1080, 1370)))
    }

    @Test
    fun given_a_message_box_on_the_keyboard_when_placed_then_the_bar_is_above_it() {
        assertEquals(1385, bottom(Bounds(100, 1400, 900, 1500)))
    }

    @Test
    fun given_a_second_obstacle_above_the_first_when_placed_then_the_bar_clears_both() {
        assertEquals(1185, bottom(Bounds(900, 1200, 990, 1300), Bounds(100, 1400, 900, 1500)))
    }

    @Test
    fun given_obstacles_all_the_way_up_when_placed_then_the_bar_stays_at_the_foot() {
        assertEquals(1500, bottom(Bounds(0, 150, 1080, 1490)))
    }

    @Test
    fun given_a_field_when_it_is_small_then_all_of_it_is_kept_clear_and_otherwise_only_the_caret() {
        val box = Bounds(100, 1300, 900, 1500)
        val page = Bounds(0, 100, 1080, 1500)
        val caret = Bounds(300, 1400, 320, 1450)

        assertEquals(box, BarPlacement.ofField(box, caret, area))
        assertEquals(caret, BarPlacement.ofField(page, caret, area))
        assertNull(BarPlacement.ofField(page, null, area))
    }
}
