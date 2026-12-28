package com.ezhou.sttbutton

import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo

/** Where the focused field, and the caret in it, are on the screen. */
object FieldBounds {
    fun toKeepClear(field: AccessibilityNodeInfo, area: BarPlacement.Area): Bounds? {
        if (!field.refresh()) return null
        val box = Rect().also(field::getBoundsInScreen).takeIf { !it.isEmpty }?.let { Bounds(it.left, it.top, it.right, it.bottom) }
        return BarPlacement.ofField(box, caret = null, area) ?: caretOf(field)
    }

    /** The line of the character before the caret, across the field, or null when the app does not report character positions. */
    private fun caretOf(field: AccessibilityNodeInfo): Bounds? {
        val at = field.textSelectionEnd - 1
        if (at < 0 || EXTRA !in field.availableExtraData) return null
        val asked = Bundle().apply {
            putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, at)
            putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, 1)
        }
        if (!field.refreshWithExtraData(EXTRA, asked)) return null
        val box = field.extras.getParcelableArray(EXTRA, RectF::class.java)?.firstOrNull() ?: return null
        return Bounds(box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt())
    }

    private const val EXTRA = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY
}
