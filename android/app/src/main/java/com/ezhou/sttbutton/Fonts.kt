package com.ezhou.sttbutton

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily

/** Manrope, and Piazzolla for headings, each cut from one variable font file at what a [Type] asks for. */
object Fonts {
    private val cut = HashMap<String, Typeface>()

    fun of(context: Context, type: Type): Typeface =
        if (type.heading) cut(context, R.font.piazzolla, "'wght' ${type.weight}, 'opsz' ${type.sp}", type.weight, "serif") else of(context, type.weight)

    fun of(context: Context, weight: Int): Typeface = cut(context, R.font.manrope, "'wght' $weight", weight, "sans-serif")

    private fun cut(context: Context, file: Int, axes: String, weight: Int, fallback: String): Typeface = cut.getOrPut("$file $axes") {
        val font = Font.Builder(context.resources, file).setFontVariationSettings(axes).setWeight(weight).build()
        Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build()).setSystemFallback(fallback).build()
    }
}
