package com.ezhou.sttbutton

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Colours worked out from one the user picked. */
object Tint {
    private const val WHITE = 0xFFFFFF
    private const val NEAR_BLACK = 0x1A1A18

    fun alpha(rgb: Int, alpha: Double): Int = ((255 * alpha).roundToInt() shl 24) or (rgb and WHITE)

    /** [rgb]'s hue, light enough to read on a dark keyboard or dark enough on a light one. */
    fun text(rgb: Int, dark: Boolean): Int {
        val (hue, saturation, _) = hsl(rgb)
        return if (dark) fromHsl(hue, min(1.0, saturation * 1.5), 0.76) else fromHsl(hue, saturation, 0.38)
    }

    /** White on [rgb], or near-black where white would not read. */
    fun on(rgb: Int): Int = if (1.05 / (luminance(rgb) + 0.05) >= 2.6) WHITE else NEAR_BLACK

    fun luminance(rgb: Int): Double {
        fun linear(shift: Int): Double {
            val c = (rgb shr shift and 0xFF) / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
    }

    private fun hsl(rgb: Int): Triple<Double, Double, Double> {
        val r = (rgb shr 16 and 0xFF) / 255.0
        val g = (rgb shr 8 and 0xFF) / 255.0
        val b = (rgb and 0xFF) / 255.0
        val high = max(r, max(g, b))
        val low = min(r, min(g, b))
        val span = high - low
        val lightness = (high + low) / 2
        if (span == 0.0) return Triple(0.0, 0.0, lightness)
        val hue = when (high) {
            r -> ((g - b) / span).mod(6.0)
            g -> (b - r) / span + 2
            else -> (r - g) / span + 4
        }
        return Triple(hue * 60, span / (1 - abs(2 * lightness - 1)), lightness)
    }

    private fun fromHsl(hue: Double, saturation: Double, lightness: Double): Int {
        val chroma = (1 - abs(2 * lightness - 1)) * saturation
        val x = chroma * (1 - abs((hue / 60).mod(2.0) - 1))
        val (r, g, b) = when ((hue / 60).toInt()) {
            0 -> Triple(chroma, x, 0.0)
            1 -> Triple(x, chroma, 0.0)
            2 -> Triple(0.0, chroma, x)
            3 -> Triple(0.0, x, chroma)
            4 -> Triple(x, 0.0, chroma)
            else -> Triple(chroma, 0.0, x)
        }
        val lift = lightness - chroma / 2
        fun byte(value: Double) = ((value + lift) * 255).roundToInt().coerceIn(0, 255)
        return (byte(r) shl 16) or (byte(g) shl 8) or byte(b)
    }
}
