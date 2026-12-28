package com.ezhou.sttbutton

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.sqrt

/** The round button in each of its modes, over the keyboard and in the app's previews. */
@SuppressLint("ViewConstructor")
class WaveButtonView(
    context: Context,
    private val bands: () -> DoubleArray?,
    initialMode: ButtonMode,
    style: ButtonStyle,
    /** False for a still picture of the mode. */
    private val live: Boolean = true,
) : View(context) {
    private val density = resources.displayMetrics.density
    private var mode = initialMode
    private val smoother = BarSmoother()
    private var seconds = 0.0
    private var lastDrawnAt = 0L
    private var scheduled = false
    private val clip = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arc = RectF()
    private val frame = Runnable { onFrame() }

    var style: ButtonStyle = style
        set(value) {
            field = value
            invalidate()
        }

    /** Whether a finger is on it, which darkens it to its full colour. */
    var held = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** Whether Gboard's microphone is under it, which then has to be covered. */
    var overMicrophone = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    init {
        describe()
        if (!live) smoothBands()
    }

    fun setMode(next: ButtonMode) {
        if (mode == next) return
        mode = next
        describe()
        if (animates()) postFrame() else stopFrames()
        invalidate()
    }

    private fun describe() {
        contentDescription = context.getString(when (mode) {
            ButtonMode.IDLE -> R.string.button_says_dictate
            ButtonMode.RECORDING -> R.string.button_says_stop
            ButtonMode.CLEANING -> R.string.button_says_writing
            ButtonMode.FAILED -> R.string.button_says_failed
        })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (animates()) postFrame()
    }

    override fun onDetachedFromWindow() {
        stopFrames()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        clip.rewind()
        clip.addOval(0f, 0f, w.toFloat(), h.toFloat(), Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0 || height == 0) return
        val dark = resources.configuration.isNightModeActive
        val look = style.look(mode, dark, pressed = held)
        val diameter = minOf(width, height).toFloat()
        val ringWidth = (if (mode == ButtonMode.CLEANING) 2.5f else 1.5f) * density
        val radius = (diameter - ringWidth) / 2f
        if (overMicrophone) {
            fill.color = style.cover(dark)
            canvas.drawCircle(width / 2f, height / 2f, radius, fill)
        }
        fill.color = look.fill
        canvas.drawCircle(width / 2f, height / 2f, radius, fill)
        stroke.strokeWidth = ringWidth
        stroke.color = look.ring
        canvas.drawCircle(width / 2f, height / 2f, radius, stroke)
        stroke.color = look.mark
        when (mode) {
            ButtonMode.IDLE -> drawWave(canvas, diameter)
            ButtonMode.RECORDING -> drawBands(canvas, diameter)
            ButtonMode.CLEANING -> {
                drawArc(canvas, radius)
                drawWave(canvas, diameter)
            }
            ButtonMode.FAILED -> drawCross(canvas, diameter)
        }
    }

    private fun drawWave(canvas: Canvas, diameter: Float) {
        val unit = diameter * MARK / (WAVE.last().first - WAVE.first().first + WAVE_STROKE)
        stroke.strokeWidth = WAVE_STROKE * unit
        val left = width / 2f - GLYPH / 2 * unit
        val top = height / 2f - GLYPH / 2 * unit
        for ((x, from, to) in WAVE) canvas.drawLine(left + x * unit, top + from * unit, left + x * unit, top + to * unit, stroke)
    }

    private fun drawCross(canvas: Canvas, diameter: Float) {
        val stroked = diameter * 0.07f
        val reach = (diameter * MARK - stroked) / 2f / sqrt(2f)
        stroke.strokeWidth = stroked
        val x = width / 2f
        val y = height / 2f
        canvas.drawLine(x - reach, y - reach, x + reach, y + reach, stroke)
        canvas.drawLine(x + reach, y - reach, x - reach, y + reach, stroke)
    }

    private fun drawArc(canvas: Canvas, radius: Float) {
        arc.set(width / 2f - radius, height / 2f - radius, width / 2f + radius, height / 2f + radius)
        canvas.drawArc(arc, (-135 + seconds * TURN_DEGREES_PER_S % 360).toFloat(), 90f, false, stroke)
    }

    private fun drawBands(canvas: Canvas, diameter: Float) {
        val barWidth = BAR_WIDTH * diameter
        val gap = BAR_GAP * diameter
        var x = (width - BARS * barWidth - (BARS - 1) * gap) / 2f + barWidth / 2f
        val middle = height / 2f
        stroke.strokeWidth = barWidth
        canvas.save()
        canvas.clipPath(clip)
        for (i in 0 until BARS) {
            val half = BAR_HALF * diameter * smoother.level(i).toFloat()
            canvas.drawLine(x, middle - half, x, middle + half, stroke)
            x += barWidth + gap
        }
        canvas.restore()
    }

    private fun animates() = live && (mode == ButtonMode.RECORDING || mode == ButtonMode.CLEANING)

    private fun onFrame() {
        scheduled = false
        if (!animates() || !isAttachedToWindow) return
        val now = SystemClock.uptimeMillis()
        val dt = if (lastDrawnAt == 0L) 0.0 else (now - lastDrawnAt) / 1000.0
        lastDrawnAt = now
        seconds += dt
        if (mode == ButtonMode.RECORDING) smoothBands()
        invalidate()
        postFrame()
    }

    private fun smoothBands() {
        val latest = bands()
        for (i in 0 until BARS) {
            val dbfs = if (latest != null && latest.size == Spectrum.BANDS) latest[i] else Spectrum.DBFS_FLOOR
            smoother.update(i, WaveLevel.target(dbfs))
        }
    }

    private fun postFrame() {
        if (scheduled || !animates() || !isAttachedToWindow) return
        scheduled = true
        postOnAnimationDelayed(frame, if (mode == ButtonMode.CLEANING) SPIN_FRAME_MS else LEVEL_FRAME_MS)
    }

    private fun stopFrames() {
        scheduled = false
        lastDrawnAt = 0L
        seconds = 0.0
        if (live) smoother.reset()
        removeCallbacks(frame)
    }

    private companion object {
        const val LEVEL_FRAME_MS = 66L
        const val SPIN_FRAME_MS = 33L
        const val TURN_DEGREES_PER_S = 360.0

        /** How much of the circle a still mark spans, corner to corner. */
        const val MARK = 0.6f
        const val BARS = 7
        const val BAR_WIDTH = 0.07f
        const val BAR_GAP = 0.045f
        const val BAR_HALF = 0.42f

        /** The resting glyph's six lines, as x, top and bottom in a box of this side. */
        const val GLYPH = 24f
        const val WAVE_STROKE = 2.4f
        val WAVE = listOf(
            Triple(2f, 10f, 13f), Triple(6f, 6f, 17f), Triple(10f, 3f, 21f), Triple(14f, 8f, 15f), Triple(18f, 5f, 18f), Triple(22f, 10f, 13f),
        )
    }
}
