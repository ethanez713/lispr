package com.ezhou.sttbutton

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View.MeasureSpec
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager

/**
 * The window the take bar is in: above the keyboard while one is up and at the foot of the screen otherwise.
 * It cannot take focus, and touches outside its own bounds go to what is under it.
 */
class BarOverlay(
    private val context: Context,
    private val bands: () -> DoubleArray?,
    private val recordedMs: () -> Long,
    private val onAction: (BarAction) -> Unit,
    private val onMoved: () -> Unit,
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val expire = Runnable { hide() }
    private var view: TakeBarView? = null
    private var placed: Rect? = null
    private var keyboard: Rect? = null
    private var obstacles = emptyList<Bounds>()

    /** The bar's top edge on the screen, or null while it is not up. */
    val top: Int? get() = placed?.top

    fun show(state: BarState) {
        handler.removeCallbacks(expire)
        val current = view
        if (current != null) {
            current.show(state)
            place()
        } else {
            val created = TakeBarView(context, bands, recordedMs, ::act)
            created.show(state)
            val spot = spotFor(created)
            view = created
            placed = spot
            windowManager.addView(created, paramsFor(spot))
            onMoved()
        }
        if (state is BarState.Ended) handler.postDelayed(expire, noticeMs())
    }

    fun hide() {
        handler.removeCallbacks(expire)
        view?.let(windowManager::removeView)
        view = null
        placed = null
        obstacles = emptyList()
        onMoved()
    }

    /** [bounds] is the keyboard's window, or null once there is none. */
    fun setKeyboard(bounds: Rect?) {
        if (keyboard == bounds) return
        keyboard = bounds?.let(::Rect)
        place()
    }

    fun avoid(next: List<Bounds>) {
        if (obstacles == next) return
        obstacles = next
        place()
    }

    /** Where the bar may go, before anything in it is stepped over. */
    fun area(): BarPlacement.Area {
        val metrics = windowManager.currentWindowMetrics
        val screen = metrics.bounds
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val margin = dp(MARGIN)
        val foot = keyboard?.top?.minus(dp(GAP)) ?: (screen.height() - bars.bottom - margin)
        val left = maxOf(keyboard?.left ?: 0, bars.left) + margin
        val right = minOf(keyboard?.right ?: screen.width(), screen.width() - bars.right) - margin
        // On a wide screen it keeps to the button's side, clear of where a line of text begins.
        return BarPlacement.Area(maxOf(left, right - dp(MAX_WIDTH)), bars.top, right, foot)
    }

    private fun place() {
        val current = view ?: return
        val spot = spotFor(current)
        if (spot == placed) return
        placed = spot
        windowManager.updateViewLayout(current, paramsFor(spot))
        onMoved()
    }

    private fun spotFor(bar: TakeBarView): Rect {
        val area = area()
        val width = area.right - area.left
        bar.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        val height = bar.measuredHeight
        val bottom = BarPlacement.bottom(area, height, dp(GAP), obstacles)
        return Rect(area.left, bottom - height, area.right, bottom)
    }

    private fun act(action: BarAction) {
        if (action != BarAction.STOP && action != BarAction.SKIP_CLEANUP) hide()
        onAction(action)
    }

    /** Longer for anyone who has asked Android for more time to read or to act. */
    private fun noticeMs(): Long = context.getSystemService(AccessibilityManager::class.java)
        .getRecommendedTimeoutMillis(NOTICE_MS, AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS).toLong()

    private fun paramsFor(spot: Rect) = WindowManager.LayoutParams(
        spot.width(), spot.height(),
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = spot.left
        y = spot.top
        title = "Lispr bar"
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    private fun dp(value: Int) = (value * density).toInt()

    private companion object {
        const val MARGIN = 8
        const val GAP = 6
        const val MAX_WIDTH = 480
        const val NOTICE_MS = 6_000
    }
}
