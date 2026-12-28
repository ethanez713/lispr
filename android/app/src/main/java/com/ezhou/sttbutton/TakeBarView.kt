package com.ezhou.sttbutton

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.animation.AnimationUtils
import android.widget.LinearLayout
import android.widget.TextView

/** The bar over the keyboard while a take is open, and for a few seconds after one that ended badly. */
@SuppressLint("ViewConstructor")
class TakeBarView(
    context: Context,
    private val bands: () -> DoubleArray?,
    private val recordedMs: () -> Long,
    private val onAction: (BarAction) -> Unit,
) : LinearLayout(context) {
    private val ui = Ui(context)
    private val levels = LevelsView(ui)
    private var state: BarState? = null
    private var clock: TextView? = null
    private var scheduled = false
    private val frame = Runnable { onFrame() }

    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = ui.dp(HEIGHT)
        setPadding(ui.dp(12), ui.dp(6), ui.dp(6), ui.dp(6))
        showDividers = SHOW_DIVIDER_MIDDLE
        dividerDrawable = android.graphics.drawable.GradientDrawable().apply { setSize(ui.dp(10), 0) }
    }

    fun show(next: BarState) {
        if (next == state) return
        val shown = if (next == BarState.Recording && bands() == null) BarState.Starting else next
        if (shown == state) return
        val before = state
        state = shown
        if (shown == BarState.Starting) levels.history.clear()
        removeAllViews()
        clock = null
        background = ui.rounded(ui.color(colorOf(shown)), 14)
        when (shown) {
            BarState.Starting -> starting()
            BarState.Recording -> recording()
            is BarState.Writing -> writing(shown)
            is BarState.Ended -> ended(shown)
        }
        if (before == null || before::class != shown::class) announce(shown)
        if (animates()) postFrame()
    }

    private fun colorOf(state: BarState) = when (state) {
        BarState.Starting -> R.color.bar_starting
        BarState.Recording -> R.color.red
        is BarState.Writing -> R.color.bar_dark
        is BarState.Ended -> if (state.notice.failed) R.color.bar_failed else R.color.bar_dark
    }

    private fun starting() {
        addView(SpinnerView(ui))
        addView(label(ui.string(R.string.bar_starting)))
    }

    private fun recording() {
        levels.color = Color.WHITE
        addView(levels)
        clock = ui.text(clockTime(recordedMs()), Type.HEAD, Color.WHITE).apply {
            textSize = 15f
            gravity = Gravity.END
            layoutParams = ui.params(0, WRAP, 1f)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }.also(::addView)
        addView(action(ui.string(R.string.bar_done), Color.WHITE, ui.color(R.color.bar_done_text), BarAction.STOP).apply {
            contentDescription = ui.string(R.string.button_says_stop)
        })
    }

    private fun writing(state: BarState.Writing) {
        levels.color = ui.color(R.color.bar_red_text)
        addView(levels)
        val words = if (state.microphoneLost) R.string.bar_writing_after_microphone else R.string.bar_writing
        addView(label(ui.string(words)).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL })
        if (state.canSkip) {
            addView(ui.iconButton(R.drawable.ic_close, 18, ui.string(R.string.bar_skip_cleanup), Color.WHITE) { onAction(BarAction.SKIP_CLEANUP) }.apply {
                background = ui.pressable(ui.rounded(LIGHTER, 8))
            })
        } else {
            addView(View(context).apply { layoutParams = ui.params(0, ui.dp(Ui.TOUCH)) })
        }
    }

    private fun ended(state: BarState.Ended) {
        val notice = state.notice
        val failed = notice.failed
        val iconId = when (notice.action) {
            BarAction.ALLOW_MICROPHONE -> R.drawable.ic_mic_off
            BarAction.OPEN_TAKES -> R.drawable.ic_copy
            else -> if (notice == BarNotice.MICROPHONE_UNAVAILABLE) R.drawable.ic_mic_off else R.drawable.ic_close
        }
        addView(ui.icon(iconId, 18, if (failed) Color.WHITE else ui.color(R.color.bar_copied)))
        addView(label(words(state)))
        val name = when (notice.action) {
            BarAction.OPEN_TAKES -> R.string.tab_takes
            BarAction.ALLOW_MICROPHONE -> R.string.allow
            BarAction.RETRY -> if (state.canRetry) R.string.bar_retry else return
            else -> return
        }
        addView(action(ui.string(name), if (failed) DARKER else LIGHTER, Color.WHITE, notice.action))
    }

    private fun words(state: BarState.Ended): String {
        val recorded = clockTime(state.recordedMs)
        return when (state.notice) {
            BarNotice.COPIED_FIELD_CLOSED -> ui.string(R.string.bar_copied_field_closed)
            BarNotice.COPIED_APP_CHANGED -> ui.string(R.string.bar_copied_app_changed)
            BarNotice.COPIED_UNCONFIRMED -> ui.string(R.string.bar_copied_unconfirmed)
            BarNotice.NOT_COPIED -> ui.string(R.string.bar_not_copied)
            BarNotice.MICROPHONE_BLOCKED -> ui.string(R.string.bar_microphone_blocked)
            BarNotice.MICROPHONE_UNAVAILABLE -> ui.string(R.string.bar_microphone_unavailable)
            BarNotice.NOTHING_WRITTEN -> ui.string(R.string.bar_nothing_written, recorded)
            BarNotice.CUT_SHORT -> ui.string(R.string.bar_cut_short, recorded)
        }
    }

    private fun label(words: String) = ui.text(words, Type.ROW, Color.WHITE).apply {
        typeface = Fonts.of(context, 700)
        maxLines = 2
        layoutParams = ui.params(0, WRAP, 1f)
    }

    private fun action(name: String, fill: Int, ink: Int, action: BarAction) = ui.oneLine(ui.text(name, Type.HEAD, ink)).apply {
        gravity = Gravity.CENTER
        minHeight = ui.dp(Ui.TOUCH)
        setPadding(ui.dp(16), 0, ui.dp(16), 0)
        background = ui.pressable(ui.rounded(fill, 8))
        ui.asButton(this)
        setOnClickListener { onAction(action) }
    }

    private fun announce(state: BarState) {
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        contentDescription = when (state) {
            BarState.Starting -> ui.string(R.string.bar_starting)
            BarState.Recording -> ui.string(R.string.bar_recording)
            is BarState.Writing -> ui.string(R.string.bar_writing)
            is BarState.Ended -> words(state)
        }
    }

    private fun animates() = state is BarState.Recording || state is BarState.Starting || state is BarState.Writing

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postFrame()
    }

    override fun onDetachedFromWindow() {
        scheduled = false
        removeCallbacks(frame)
        super.onDetachedFromWindow()
    }

    private fun postFrame() {
        if (scheduled || !isAttachedToWindow || !animates()) return
        scheduled = true
        if (state == BarState.Recording && ValueAnimator.areAnimatorsEnabled()) postOnAnimation(frame) else postOnAnimationDelayed(frame, FRAME_MS)
    }

    private fun onFrame() {
        scheduled = false
        when (state) {
            BarState.Starting -> if (bands() != null) show(BarState.Recording)
            BarState.Recording -> {
                levels.scroll(AnimationUtils.currentAnimationTimeMillis()) { LevelHistory.levelOf(bands()) }
                clockTime(recordedMs()).let { if (clock?.text != it) clock?.text = it }
            }
            is BarState.Writing -> levels.ripple()
            else -> Unit
        }
        postFrame()
    }

    /** A row of bars that takes what width it is given, up to the design's 42. */
    private class LevelsView(private val ui: Ui) : View(ui.context) {
        val history = LevelHistory(COUNT + 1, SAMPLE_MS)
        private var rippleS: Double? = null
        private val startedAt = SystemClock.uptimeMillis()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeWidth = ui.dp(3f)
        }
        var color = Color.WHITE
            set(value) {
                field = value
                rippleS = null
                invalidate()
            }

        init {
            layoutParams = LayoutParams(WRAP, ui.dp(30))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun scroll(nowMs: Long, level: () -> Double) {
            history.advance(nowMs, level)
            if (!ValueAnimator.areAnimatorsEnabled()) history.settle()
            invalidate()
        }

        fun ripple() {
            if (!ValueAnimator.areAnimatorsEnabled()) return
            rippleS = (SystemClock.uptimeMillis() - startedAt) / 1000.0
            invalidate()
        }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val room = MeasureSpec.getSize(widthSpec) - ui.dp(ROOM_FOR_REST * ui.context.resources.configuration.fontScale).toInt()
            setMeasuredDimension(minOf(ui.dp(COUNT * PITCH), room.coerceAtLeast(ui.dp(MIN_WIDTH))), getDefaultSize(0, heightSpec))
        }

        override fun onDraw(canvas: Canvas) {
            paint.color = color
            val pitch = ui.dp(PITCH.toFloat())
            val shown = (width / pitch).toInt().coerceAtMost(COUNT)
            val middle = height / 2f
            val reach = (height - paint.strokeWidth) / 2f
            val swell = rippleS
            val moved = history.progress
            for (i in 0..shown) {
                paint.alpha = (255 * when (i) {
                    0 -> 1 - moved
                    shown -> moved
                    else -> 1f
                }).toInt()
                var level = history[COUNT - shown + i]
                if (swell != null) level = level * 0.6 + cleaningRipple(swell, i)
                val half = (reach * level.coerceIn(0.0, 1.0)).toFloat().coerceAtLeast(0.1f)
                val x = pitch * (i - moved) + pitch / 2f
                canvas.drawLine(x, middle - half, x, middle + half, paint)
            }
        }

        private companion object {
            const val COUNT = 42
            const val PITCH = 5
            const val MIN_WIDTH = 40
            const val ROOM_FOR_REST = 60f
        }
    }

    private class SpinnerView(private val ui: Ui) : View(ui.context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = ui.dp(2.5f)
        }
        private val box = RectF()

        init {
            layoutParams = LayoutParams(ui.dp(18), ui.dp(18))
        }

        override fun onDraw(canvas: Canvas) {
            val inset = paint.strokeWidth / 2
            box.set(inset, inset, width - inset, height - inset)
            paint.color = 0x59FFFFFF
            canvas.drawOval(box, paint)
            paint.color = Color.WHITE
            canvas.drawArc(box, (SystemClock.uptimeMillis() % 1000) * 0.36f - 135f, 90f, false, paint)
            postInvalidateOnAnimation()
        }
    }

    companion object {
        const val HEIGHT = 52
        private const val FRAME_MS = 50L
        private const val SAMPLE_MS = 90L
        private const val LIGHTER = 0x1FFFFFFF
        private const val DARKER = 0x40000000
    }
}
