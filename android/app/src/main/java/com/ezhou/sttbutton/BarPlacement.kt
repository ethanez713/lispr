package com.ezhou.sttbutton

/**
 * Where the take bar goes: as low as it can in [Area], stepping over whatever the user is looking at or
 * reaching for. A chat box sits directly on the keyboard, so a bar that always did would cover the words as
 * they are written.
 */
object BarPlacement {
    data class Area(val left: Int, val top: Int, val right: Int, val bottom: Int)

    /** The bar's bottom edge. When nothing clears every obstacle it stays at the area's bottom. */
    fun bottom(area: Area, height: Int, gap: Int, obstacles: List<Bounds>): Int {
        var bottom = area.bottom
        while (bottom - height >= area.top) {
            val hit = obstacles.filter { it.meets(area.left, bottom - height, area.right, bottom) }.minByOrNull { it.top } ?: return bottom
            bottom = hit.top - gap
        }
        return area.bottom
    }

    /**
     * What to keep clear of a focused field: all of it while it is small, so a message box shows every line, and
     * otherwise the line the caret is on, or nothing when the app does not say where that is.
     */
    fun ofField(field: Bounds?, caret: Bounds?, area: Area): Bounds? {
        if (field == null) return caret
        val small = (field.bottom - field.top) <= (area.bottom - area.top) * SMALL_FIELD
        return if (small) field else caret
    }

    private fun Bounds.meets(l: Int, t: Int, r: Int, b: Int) = left < r && right > l && top < b && bottom > t

    private const val SMALL_FIELD = 0.4
}
