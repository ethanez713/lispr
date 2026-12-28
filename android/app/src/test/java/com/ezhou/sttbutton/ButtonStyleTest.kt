package com.ezhou.sttbutton

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ButtonStyleTest {
    private val mic = Bounds(900, 1500, 1000, 1600)

    @Test
    fun given_the_defaults_when_placed_then_the_button_covers_the_microphone() {
        assertEquals(mic, ButtonStyle().bounds(mic))
    }

    @Test
    fun given_left_placement_when_placed_then_the_button_ends_where_the_microphone_begins() {
        assertEquals(Bounds(800, 1500, 900, 1600), ButtonStyle(placement = ButtonPlacement.LEFT_OF_MIC).bounds(mic))
    }

    @Test
    fun given_a_gap_when_placed_left_then_the_button_ends_that_many_pixels_from_the_microphone() {
        assertEquals(Bounds(750, 1500, 850, 1600), ButtonStyle(placement = ButtonPlacement.LEFT_OF_MIC, gapPx = 50).bounds(mic))
    }

    @Test
    fun given_a_gap_when_placed_over_the_microphone_then_it_is_ignored() {
        assertEquals(mic, ButtonStyle(gapPx = 80).bounds(mic))
    }

    @Test
    fun given_a_size_when_placed_then_the_button_scales_about_the_microphones_centre() {
        assertEquals(Bounds(925, 1525, 975, 1575), ButtonStyle(sizePct = 50).bounds(mic))
        assertEquals(Bounds(750, 1475, 900, 1625), ButtonStyle(ButtonPlacement.LEFT_OF_MIC, sizePct = 150).bounds(mic))
    }

    @Test
    fun given_any_opacity_when_resting_then_the_disc_fades_and_the_ring_does_not() {
        fun resting(opacity: Int, pressed: Boolean = false) = ButtonStyle(opacityPct = opacity).look(ButtonMode.IDLE, dark = true, pressed)

        assertEquals(0x29D6293E, resting(60).fill)
        assertEquals(0xFFD6293E.toInt(), resting(100).fill)
        assertEquals(0, resting(5).fill ushr 24)
        assertEquals(0xFFD6293E.toInt(), resting(5, pressed = true).fill)
        assertEquals(1, listOf(5, 60, 100).map { resting(it).ring }.distinct().size)
        assertTrue(resting(5).mark ushr 24 >= 0x59)
    }

    @Test
    fun given_the_chosen_colors_when_recording_then_the_recording_color_fills_the_disc_and_the_mark_reads_on_it() {
        val style = ButtonStyle(idleRgb = 0x2F62D9, recordingRgb = 0xE3C100, opacityPct = 80)
        val look = style.look(ButtonMode.RECORDING, dark = true)

        assertEquals(0xFFE3C100.toInt(), look.fill)
        assertTrue(contrast(look.mark, look.fill) >= 4.5)
        for (rgb in ButtonStyle.PRESETS) {
            val on = ButtonStyle(recordingRgb = rgb, opacityPct = 100).look(ButtonMode.RECORDING, dark = false)
            assertTrue("%06X".format(rgb), contrast(on.mark, on.fill) >= 2.6)
        }
    }

    @Test
    fun given_any_chosen_colors_when_failed_then_the_look_is_the_fixed_orange() {
        val faded = ButtonStyle(opacityPct = 5, idleRgb = 0x112233, recordingRgb = 0x445566).look(ButtonMode.FAILED, dark = true)
        val solid = ButtonStyle(opacityPct = 100, idleRgb = 0x00FF00, recordingRgb = 0x0000FF).look(ButtonMode.FAILED, dark = false, pressed = true)

        assertEquals(0xFFE8590C.toInt(), faded.fill)
        assertEquals(faded, solid)
        assertTrue(0xE8590C !in ButtonStyle.PRESETS)
    }

    @Test
    fun given_a_stored_color_when_loaded_then_only_a_color_the_user_picked_is_kept() {
        assertEquals(ButtonStyle.DEFAULT_RGB, ButtonStyle.pickedOr(0x00BCD4, unpicked = 0x00BCD4))
        assertEquals(0x1E88E5, ButtonStyle.pickedOr(0x1E88E5, unpicked = 0x00BCD4))
    }

    private fun contrast(a: Int, b: Int): Double {
        val (dark, light) = listOf(Tint.luminance(a), Tint.luminance(b)).sorted()
        return (light + 0.05) / (dark + 0.05)
    }
}
