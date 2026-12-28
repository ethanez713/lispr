package com.ezhou.sttbutton

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.text.Layout
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.StaticLayout
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView

/**
 * The preview bubble: a display-only overlay directly above the take bar, showing the last four lines of the
 * take's text with the preview model's words lighter.
 */
class BubbleOverlay(private val context: Context) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private var view: TextView? = null
    private var ui = Ui(context)
    private var spot: Rect? = null
    private var content = BubbleContent("", "")

    val isShowing: Boolean get() = view != null

    /** The bubble takes [left] to [right] and ends at [bottom], in screen coordinates. */
    fun setSpot(left: Int, right: Int, bottom: Int) {
        val next = Rect(left, 0, right, bottom)
        if (spot == next) return
        spot = next
        view?.let { windowManager.updateViewLayout(it, params()) }
        render()
    }

    fun show() {
        if (view != null) return
        ui = Ui(context)
        view = ui.text("", Type.BODY, Color.WHITE).apply {
            setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8))
            background = ui.rounded(ui.color(R.color.bubble), 12)
            visibility = View.GONE
        }.also { windowManager.addView(it, params()) }
        render()
    }

    fun update(next: BubbleContent) {
        content = next
        render()
    }

    fun hide() {
        view?.let(windowManager::removeView)
        view = null
        content = BubbleContent("", "")
    }

    private fun render() {
        val v = view ?: return
        val width = (spot?.width() ?: 0) - v.paddingLeft - v.paddingRight
        val full = listOf(content.settled, content.preview).filter { it.isNotEmpty() }.joinToString(" ")
        if (full.isEmpty() || width <= 0) {
            v.visibility = View.GONE
            return
        }
        val layout = StaticLayout.Builder.obtain(full, 0, full.length, v.paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
        val start = layout.getLineStart(maxOf(0, layout.lineCount - MAX_LINES))
        val shown = SpannableStringBuilder(full.substring(start))
        if (content.preview.isNotEmpty()) {
            val previewStart = (full.length - content.preview.length - start).coerceAtLeast(0)
            shown.setSpan(ForegroundColorSpan(ui.color(R.color.bubble_preview)), previewStart, shown.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        v.text = shown
        v.visibility = View.VISIBLE
    }

    // Anchored by its bottom edge so the wrapped height needs no measuring.
    private fun params(): WindowManager.LayoutParams {
        val screen = windowManager.currentWindowMetrics.bounds
        val at = spot ?: Rect(0, 0, screen.width(), screen.height())
        return WindowManager.LayoutParams(
            at.width(), WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            x = at.left
            y = screen.height() - at.bottom
            setFitInsetsTypes(0)
        }
    }

    private companion object {
        const val MAX_LINES = 4
    }
}
