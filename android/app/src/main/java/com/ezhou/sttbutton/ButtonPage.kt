package com.ezhou.sttbutton

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/** The button's look and place, with a field to try it in. [Overlay] reads the same preferences as they change. */
class ButtonPage(private val activity: MainActivity) : Page {
    private val ui = activity.ui
    private val prefs = activity.getSharedPreferences(ButtonStyle.PREFS, Context.MODE_PRIVATE)
    private var style = ButtonStyle.load(prefs)
    private val field = tryField()
    private val previews = ButtonMode.entries.map { WaveButtonView(activity, { SPEAKING }, it, style, live = false) }
    private val settings = ui.panel()
    private val hidden = ui.panel()
    private var gap: Slider? = null

    override val view: View = ui.column().apply {
        addView(activity.header(activity.getString(R.string.tab_button), ui.button(activity.getString(R.string.reset), onClick = ::reset)))
        addView(ui.scroll(ui.column().apply {
            addView(ui.panel().apply {
                addView(ui.line(gap = 8).apply {
                    minimumHeight = ui.dp(44)
                    setPadding(ui.dp(12), 0, ui.dp(12), 0)
                    addView(field, ui.params(0, WRAP, 1f))
                    addView(ui.button(activity.getString(R.string.show_keyboard), icon = R.drawable.ic_keyboard, onClick = ::openKeyboard))
                })
                addView(previewRow())
            })
            addView(settings)
            addView(hidden)
            for (panel in listOf(settings, hidden)) (panel.layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(8)
            setPadding(0, ui.dp(2), 0, ui.dp(12))
        }), ui.params(MATCH, 0, 1f))
    }

    override fun refresh() {
        style = ButtonStyle.load(prefs)
        buildSettings()
        buildHidden()
        restyle()
    }

    override fun leave() {
        activity.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(field.windowToken, 0)
        field.clearFocus()
    }

    /** A field of this app's own, so the button and its bar can be tried with the keyboard up. */
    private fun tryField() = EditText(activity).apply {
        id = R.id.try_field
        ui.style(this, Type.ROW)
        hint = activity.getString(R.string.try_hint)
        setHintTextColor(ui.color(R.color.muted))
        background = null
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        minHeight = ui.dp(44)
        maxLines = 6
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, ui.dp(10), 0, ui.dp(10))
    }

    fun openKeyboard() {
        field.requestFocus()
        field.post { activity.getSystemService(InputMethodManager::class.java).showSoftInput(field, 0) }
    }

    private fun previewRow() = LinearLayout(activity).apply {
        minimumHeight = ui.dp(70)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, ui.dp(8), 0, ui.dp(8))
        val names = listOf(R.string.preview_resting, R.string.preview_recording, R.string.preview_writing, R.string.preview_failed)
        for ((preview, name) in previews.zip(names)) addView(ui.column().apply {
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
            preview.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(preview)
            addView(ui.muted(activity.getString(name)).apply { setPadding(0, ui.dp(4), 0, 0) })
        }, ui.params(0, MATCH, 1f))
    }

    private fun change(next: ButtonStyle) {
        style = next
        next.save(prefs)
        restyle()
    }

    private fun reset() {
        val before = style
        change(ButtonStyle())
        buildSettings()
        restyle()
        activity.toast(activity.getString(R.string.button_reset)) {
            change(before)
            buildSettings()
            restyle()
        }
    }

    private fun restyle() {
        val side = ui.dp(PREVIEW * style.sizePct / 100)
        for (preview in previews) {
            preview.style = style
            preview.layoutParams = LinearLayout.LayoutParams(side, side)
        }
        gap?.enable(style.placement == ButtonPlacement.LEFT_OF_MIC)
    }

    private fun buildSettings() {
        settings.removeAllViews()
        settings.addView(setting(activity.getString(R.string.place), 46, ui.segments(
            listOf(activity.getString(R.string.place_over), activity.getString(R.string.place_left)), style.placement.ordinal,
        ) {
            change(style.copy(placement = ButtonPlacement.entries[it]))
            buildSettings()
            restyle()
        }))
        gap = Slider(R.string.gap, R.string.gap_value, ButtonStyle.GAP_RANGE, 2, style.gapPx) { style.copy(gapPx = it) }.also { settings.addView(it.row) }
        settings.addView(Slider(R.string.size, R.string.percent, ButtonStyle.SIZE_RANGE, 5, style.sizePct) { style.copy(sizePct = it) }.row)
        settings.addView(Slider(R.string.opacity, R.string.percent, ButtonStyle.OPACITY_RANGE, 5, style.opacityPct) { style.copy(opacityPct = it) }.row)
        settings.addView(swatches(R.string.preview_resting, style.idleRgb) { style.copy(idleRgb = it) })
        settings.addView(swatches(R.string.preview_recording, style.recordingRgb) { style.copy(recordingRgb = it) })
    }

    private fun setting(name: String, height: Int, control: View) = LinearLayout(activity).apply {
        orientation = if (ui.largeText) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity = if (ui.largeText) Gravity.START else Gravity.CENTER_VERTICAL
        minimumHeight = ui.dp(height)
        setPadding(ui.dp(12), ui.dp(if (ui.largeText) 6 else 0), ui.dp(12), 0)
        addView(ui.text(name, Type.LABEL_PLAIN), ui.params(if (ui.largeText) MATCH else ui.dp(LABEL), WRAP))
        addView(control, if (ui.largeText) ui.params(MATCH, WRAP) else ui.params(0, WRAP, 1f))
    }

    private inner class Slider(name: Int, private val format: Int, range: IntRange, step: Int, value: Int, next: (Int) -> ButtonStyle) {
        private val figure: TextView = ui.text(words(value), Type.LABEL).apply { gravity = Gravity.END }
        private val bar: SeekBar = ui.slider(activity.getString(name), range, step, value) {
            figure.text = words(it)
            say(it)
            change(next(it))
        }
        val row: View = setting(activity.getString(name), Ui.TOUCH, ui.line(gap = 4).apply {
            addView(bar, ui.params(0, WRAP, 1f))
            addView(figure, ui.params(WRAP, WRAP).apply { figure.minWidth = ui.dp(46) })
        })

        init {
            say(value)
        }

        private fun words(value: Int) = activity.getString(format, value)

        private fun say(value: Int) {
            bar.stateDescription = words(value)
        }

        fun enable(on: Boolean) {
            bar.isEnabled = on
            row.alpha = if (on) 1f else 0.45f
        }
    }

    private fun swatches(name: Int, chosen: Int, next: (Int) -> ButtonStyle): View {
        val colors = ButtonStyle.PRESETS + listOf(chosen).filter { it !in ButtonStyle.PRESETS }
        val line = LinearLayout(activity)
        for (rgb in colors) line.addView(View(activity).apply {
            val on = rgb == chosen
            val dot = ui.oval(rgb or (0xFF shl 24), 22)
            val ring = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setSize(ui.dp(30), ui.dp(30))
                if (on) setStroke(ui.dp(2), ui.color(R.color.ink))
            }
            background = LayerDrawable(arrayOf(ring, dot)).apply {
                for (layer in 0..1) setLayerGravity(layer, Gravity.CENTER)
            }
            contentDescription = activity.getString(R.string.color_said, activity.getString(name), activity.getString(nameOf(rgb)))
            ui.asChoice(this, on)
            setOnClickListener {
                change(next(rgb))
                buildSettings()
                restyle()
            }
        }, ui.params(0, ui.dp(44), 1f))
        return setting(activity.getString(name), 44, line)
    }

    private fun nameOf(rgb: Int) = COLOR_NAMES.getOrElse(ButtonStyle.PRESETS.indexOf(rgb)) { R.string.color_own }

    private fun buildHidden() {
        hidden.removeAllViews()
        hidden.addView(ui.row(activity.getString(R.string.drag_title), activity.getString(R.string.drag_detail)))
        if (!Overlay.isHidden(activity)) return
        val since = Overlay.hiddenAtMs(activity)?.let { at ->
            val day = if (DateUtils.isToday(at)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
            activity.getString(R.string.hidden_since, DateUtils.formatDateTime(activity, at, DateUtils.FORMAT_SHOW_TIME or day))
        }
        hidden.addView(ui.row(activity.getString(R.string.hidden_title), since, ui.button(activity.getString(R.string.unhide), primary = true) {
            Overlay.unhide(activity)
            buildHidden()
        }))
    }

    private companion object {
        const val PREVIEW = 44
        const val LABEL = 74

        /** A spoken moment for the recording preview, in dBFS per band. */
        val SPEAKING = doubleArrayOf(-49.0, -44.0, -38.0, -35.0, -40.0, -43.0, -49.0)
        val COLOR_NAMES = listOf(
            R.string.color_red, R.string.color_blue, R.string.color_cyan, R.string.color_green,
            R.string.color_orange, R.string.color_purple, R.string.color_yellow, R.string.color_grey,
        )
    }
}
