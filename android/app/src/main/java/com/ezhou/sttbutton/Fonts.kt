package com.ezhou.sttbutton

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily

/** Manrope at the weights the design uses, cut from one variable font file. */
object Fonts {
    private val cut = HashMap<Int, Typeface>()

    fun of(context: Context, weight: Int): Typeface = cut.getOrPut(weight) {
        val font = Font.Builder(context.resources, R.font.manrope)
            .setFontVariationSettings("'wght' $weight")
            .setWeight(weight)
            .build()
        Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build()).setSystemFallback("sans-serif").build()
    }
}
