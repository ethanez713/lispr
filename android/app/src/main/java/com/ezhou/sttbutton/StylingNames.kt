package com.ezhou.sttbutton

import android.content.Context

/** The words for what the pipeline and the style rules call things. */
object StylingNames {
    val STYLING = listOf("formal", "semi-formal", "semi-casual", "casual")
    val STYLING_LABELS = listOf(R.string.styling_formal, R.string.styling_semi_formal, R.string.styling_semi_casual, R.string.styling_casual)
    val STYLING_SAMPLES = listOf(R.string.sample_formal, R.string.sample_semi_formal, R.string.sample_semi_casual, R.string.sample_casual)
    val STRUCTURE = listOf("prose", "lists")
    val STRUCTURE_LABELS = listOf(R.string.structure_prose, R.string.structure_lists)

    /** Null for null; a value this version has no word for is shown as it is stored. */
    fun of(context: Context, styling: String?): String? =
        styling?.let { value -> STYLING.indexOf(value).takeIf { it >= 0 }?.let { context.getString(STYLING_LABELS[it]) } ?: value }

    fun structure(context: Context, structure: String): String =
        STRUCTURE.indexOf(structure).takeIf { it >= 0 }?.let { context.getString(STRUCTURE_LABELS[it]) } ?: structure

    fun category(context: Context, category: Category): String = context.getString(category(category))

    fun category(category: Category): Int = when (category) {
        Category.DEFAULT -> R.string.category_default
        Category.CHAT -> R.string.category_chat
        Category.EMAIL -> R.string.category_email
        Category.NOTES -> R.string.category_notes
        Category.FORM -> R.string.category_form
    }

    fun source(context: Context, source: StyleSource): String = context.getString(when (source) {
        StyleSource.APP -> R.string.source_your_choice
        StyleSource.FIELD -> R.string.source_this_field
        StyleSource.BUILTIN_APP -> R.string.source_builtin
        StyleSource.INPUT_TYPE -> R.string.source_field_type
        StyleSource.SHORT_MESSAGE -> R.string.source_short_message
        StyleSource.SINGLE_LINE -> R.string.source_single_line
        StyleSource.DEFAULT -> R.string.source_default
    })
}
