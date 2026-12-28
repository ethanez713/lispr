package com.ezhou.sttbutton

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.view.View

/** Hide and Reset, each drawn over the whole of the area that takes the drop. */
class DropZonesView(context: Context) : View(context) {
    var highlighted: DropZone? = null
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val ui = Ui(context)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ui.color(R.color.ink)
        textSize = ui.sp(Type.ROW.sp)
        typeface = Fonts.of(context, 700)
    }
    private val shape = Path()

    override fun onDraw(canvas: Canvas) {
        val gap = ui.dp(3f)
        drawZone(canvas, DropZone.HIDE, 0f, width / 2f - gap, R.string.zone_hide, R.drawable.ic_hide)
        drawZone(canvas, DropZone.RESET, width / 2f + gap, width.toFloat(), R.string.zone_reset, R.drawable.ic_reset)
    }

    private fun drawZone(canvas: Canvas, zone: DropZone, left: Float, right: Float, name: Int, iconId: Int) {
        val lit = zone == highlighted
        val round = ui.dp(40f)
        val corners = if (zone == DropZone.HIDE) floatArrayOf(0f, 0f, round, round, 0f, 0f, 0f, 0f)
        else floatArrayOf(round, round, 0f, 0f, 0f, 0f, 0f, 0f)
        shape.rewind()
        shape.addRoundRect(left, 0f, right, height.toFloat(), corners, Path.Direction.CW)
        fill.color = if (lit) ui.color(R.color.red) else DIM
        canvas.drawPath(shape, fill)

        val text = context.getString(name)
        val side = ui.dp(18f)
        val between = ui.dp(6f)
        val start = (left + right - side - between - label.measureText(text)) / 2
        val middle = height / 2f
        label.color = WHITE
        icon(iconId).apply {
            setBounds(start.toInt(), (middle - side / 2).toInt(), (start + side).toInt(), (middle + side / 2).toInt())
            draw(canvas)
        }
        canvas.drawText(text, start + side + between, middle - (label.ascent() + label.descent()) / 2, label)
    }

    private val icons = HashMap<Int, Drawable>()

    private fun icon(id: Int): Drawable = icons.getOrPut(id) { context.getDrawable(id)!!.mutate().apply { setTint(WHITE) } }

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()

        /** Dark in both themes and nearly solid: it lies over a keyboard of either colour. */
        const val DIM = 0xF02A2A26.toInt()
    }
}
