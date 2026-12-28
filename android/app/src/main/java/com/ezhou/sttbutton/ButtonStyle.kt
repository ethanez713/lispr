package com.ezhou.sttbutton

import android.content.SharedPreferences
import kotlin.math.pow

enum class ButtonPlacement { OVER_MIC, LEFT_OF_MIC }

/** The colours the button is drawn with in one mode, as ARGB: its disc, the ring around it, and the glyph, bars or arc inside. */
data class ButtonLook(val fill: Int, val ring: Int, val mark: Int)

/**
 * How the button looks and where it sits relative to Gboard's microphone, as the user set it in the
 * app. Over the microphone it replaces Gboard's dictation; left of it both stay tappable.
 */
data class ButtonStyle(
    val placement: ButtonPlacement = ButtonPlacement.OVER_MIC,
    val sizePct: Int = 100,
    val opacityPct: Int = 60,
    val gapPx: Int = 0,
    val idleRgb: Int = DEFAULT_RGB,
    val recordingRgb: Int = DEFAULT_RGB,
) {
    /** The button's bounds for a microphone at [mic]: scaled about its centre, or ending [gapPx] left of the microphone. */
    fun bounds(mic: Bounds): Bounds {
        val width = (mic.right - mic.left) * sizePct / 100
        val height = (mic.bottom - mic.top) * sizePct / 100
        val left = if (placement == ButtonPlacement.LEFT_OF_MIC) mic.left - gapPx - width else (mic.left + mic.right - width) / 2
        val top = (mic.top + mic.bottom - height) / 2
        return Bounds(left, top, left + width, top + height)
    }

    /**
     * Opacity is the disc's. The ring keeps its strength at every opacity, because at the lowest it is all that
     * says where the button is.
     */
    fun look(mode: ButtonMode, dark: Boolean, pressed: Boolean = false): ButtonLook {
        val look = lookOf(mode, dark, pressed)
        // Dragged over a lit drop zone the disc can be the zone's own colour, and only the ring sets it apart.
        return if (pressed && mode != ButtonMode.FAILED) look.copy(ring = look.mark) else look
    }

    private fun lookOf(mode: ButtonMode, dark: Boolean, pressed: Boolean): ButtonLook {
        val opacity = opacityPct / 100.0
        val resting = if (pressed) 1.0 else opacity.pow(RESTING_CURVE)
        return when (mode) {
            ButtonMode.IDLE -> ButtonLook(
                Tint.alpha(idleRgb, resting), Tint.alpha(idleRgb, RING_ALPHA),
                Tint.alpha(markOn(idleRgb, resting, dark), (opacity * 1.7).coerceIn(FAINTEST_MARK, 1.0)),
            )
            ButtonMode.RECORDING -> {
                val fill = if (pressed) 1.0 else (opacity * 1.5).coerceAtMost(1.0)
                ButtonLook(Tint.alpha(recordingRgb, fill), Tint.alpha(recordingRgb, RING_ALPHA), Tint.alpha(markOn(recordingRgb, fill, dark), 1.0))
            }
            ButtonMode.CLEANING -> ButtonLook(
                Tint.alpha(if (dark) DISC_DARK else DISC_LIGHT, resting), Tint.alpha(if (dark) TRACK_DARK else TRACK_LIGHT, 1.0),
                Tint.alpha(Tint.text(recordingRgb, dark), 1.0),
            )
            ButtonMode.FAILED -> ButtonLook(Tint.alpha(FAILED_RGB, 1.0), Tint.alpha(FAILED_RGB, 1.0), Tint.alpha(WHITE, 1.0))
        }
    }

    /** What hides Gboard's own microphone under the button, so that only one mark shows. */
    fun cover(dark: Boolean): Int = Tint.alpha(if (dark) DISC_DARK else DISC_LIGHT, 1.0)

    private fun markOn(rgb: Int, fillAlpha: Double, dark: Boolean) = if (fillAlpha < 0.5) Tint.text(rgb, dark) else Tint.on(rgb)

    fun save(prefs: SharedPreferences) {
        prefs.edit().putString(KEY_PLACEMENT, placement.name).putInt(KEY_SIZE, sizePct).putInt(KEY_OPACITY, opacityPct)
            .putInt(KEY_GAP, gapPx)
            .putInt(KEY_IDLE, idleRgb).putInt(KEY_RECORDING, recordingRgb).apply()
    }

    companion object {
        const val PREFS = "overlay"
        const val DEFAULT_RGB = 0xD6293E
        val SIZE_RANGE = 20..150
        val OPACITY_RANGE = 5..100
        val GAP_RANGE = 0..200
        val PRESETS = listOf(DEFAULT_RGB, 0x2F62D9, 0x00A3BF, 0x2E9E5B, 0xE08600, 0x8E3AA8, 0xE3C100, 0x5B6B78)

        /**
         * [save] writes every setting whenever one changes, so these two, which no longer have a swatch, are in the
         * preferences of anyone who once moved a slider. They read as the default, not as a colour someone picked.
         */
        private const val UNPICKED_IDLE_RGB = 0x00BCD4
        private const val UNPICKED_RECORDING_RGB = 0xE53935

        // Not a preset and not the user's idle or recording color: a failure has to stay recognizable.
        private const val FAILED_RGB = 0xE8590C
        private const val WHITE = 0xFFFFFF
        private const val DISC_DARK = 0x1D1D1A
        private const val DISC_LIGHT = 0xFFFFFF
        private const val TRACK_DARK = 0x4A4A44
        private const val TRACK_LIGHT = 0xBFC3CB
        private const val RING_ALPHA = 0.9
        private const val FAINTEST_MARK = 0.35

        /** 60% opacity is a 16% disc and 100% a solid one, so the keyboard shows through until the user wants it not to. */
        private const val RESTING_CURVE = 3.6
        private const val KEY_PLACEMENT = "style_placement"
        private const val KEY_SIZE = "style_size_pct"
        private const val KEY_OPACITY = "style_opacity_pct"
        private const val KEY_GAP = "style_gap_px"
        private const val KEY_IDLE = "style_idle_rgb"
        private const val KEY_RECORDING = "style_recording_rgb"
        val KEYS = setOf(KEY_PLACEMENT, KEY_SIZE, KEY_OPACITY, KEY_GAP, KEY_IDLE, KEY_RECORDING)

        fun pickedOr(stored: Int, unpicked: Int): Int = if (stored == unpicked) DEFAULT_RGB else stored

        fun load(prefs: SharedPreferences): ButtonStyle {
            val defaults = ButtonStyle()
            return ButtonStyle(
                ButtonPlacement.entries.firstOrNull { it.name == prefs.getString(KEY_PLACEMENT, null) } ?: defaults.placement,
                prefs.getInt(KEY_SIZE, defaults.sizePct).coerceIn(SIZE_RANGE),
                prefs.getInt(KEY_OPACITY, defaults.opacityPct).coerceIn(OPACITY_RANGE),
                prefs.getInt(KEY_GAP, defaults.gapPx).coerceIn(GAP_RANGE),
                pickedOr(prefs.getInt(KEY_IDLE, defaults.idleRgb), UNPICKED_IDLE_RGB),
                pickedOr(prefs.getInt(KEY_RECORDING, defaults.recordingRgb), UNPICKED_RECORDING_RGB),
            )
        }
    }
}
