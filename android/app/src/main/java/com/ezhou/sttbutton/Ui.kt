package com.ezhou.sttbutton

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import kotlin.math.ceil

/** The type scale: size and line height in sp, and weight. */
enum class Type(val sp: Float, val lineSp: Float, val weight: Int, val heading: Boolean = false) {
    TITLE(22f, 26f, 600, heading = true),
    HEADING(16f, 20f, 600, heading = true),
    SECTION(14f, 18f, 600, heading = true),
    HEAD(14f, 18f, 800),
    ROW(14f, 18f, 600),
    BODY(14f, 20f, 400),
    LABEL(13f, 16f, 700),
    LABEL_PLAIN(13f, 16f, 600),
    META(12f, 16f, 400),
    META_BOLD(12f, 16f, 700),
    TINY(11f, 14f, 600),
    TINY_BOLD(11f, 14f, 800),
    TILE(10f, 12f, 800),
}

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** The app's look: every screen, sheet and overlay is put together from these parts. */
class Ui(val context: Context) {
    private val metrics = context.resources.displayMetrics

    /** Text this large no longer fits the one-line tables, which then use two lines a row. */
    val largeText = context.resources.configuration.fontScale > LARGE_TEXT

    fun dp(value: Int): Int = ceil(value * metrics.density).toInt()

    fun dp(value: Float): Float = value * metrics.density

    fun sp(value: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, metrics)

    fun color(id: Int): Int = context.getColor(id)

    fun string(id: Int, vararg args: Any): String = context.getString(id, *args)

    fun params(width: Int, height: Int, weight: Float = 0f, start: Int = 0, top: Int = 0, end: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(width, height, weight).apply { setMargins(dp(start), dp(top), dp(end), dp(bottom)) }

    fun column() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = params(MATCH, WRAP)
    }

    fun line(gap: Int = 0) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = params(MATCH, WRAP)
        if (gap > 0) {
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            dividerDrawable = GradientDrawable().apply { setSize(dp(gap), 0) }
        }
    }

    fun style(view: TextView, type: Type, color: Int = color(R.color.ink)) = view.apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, type.sp)
        setLineHeight(sp(type.lineSp).toInt())
        typeface = Fonts.of(context, type)
        fontFeatureSettings = "tnum"
        includeFontPadding = false
        setTextColor(color)
    }

    fun text(value: CharSequence, type: Type, color: Int = color(R.color.ink)) = style(TextView(context), type, color).apply {
        text = value
        layoutParams = params(WRAP, WRAP)
    }

    fun muted(value: CharSequence, type: Type = Type.META) = text(value, type, color(R.color.muted))

    fun oneLine(view: TextView) = view.apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    fun widthOf(value: String, type: Type): Int = ceil(style(TextView(context), type).paint.measureText(value)).toInt() + 1

    fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius.toFloat())
    }

    fun oval(color: Int, side: Int = 0) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        if (side > 0) setSize(dp(side), dp(side))
    }

    fun pressable(content: Drawable?, mask: Drawable = ColorDrawable(Color.WHITE)): Drawable =
        RippleDrawable(ColorStateList.valueOf(RIPPLE), content, if (content == null) mask else null)

    fun icon(id: Int, side: Int, color: Int) = ImageView(context).apply {
        setImageResource(id)
        imageTintList = ColorStateList.valueOf(color)
        layoutParams = params(dp(side), dp(side))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** An icon alone, so [label] is what a screen reader says. */
    fun iconButton(id: Int, side: Int, label: String, color: Int = color(R.color.ink), onClick: () -> Unit) = ImageView(context).apply {
        setImageResource(id)
        imageTintList = ColorStateList.valueOf(color)
        val pad = (dp(TOUCH) - dp(side)) / 2
        setPadding(pad, pad, pad, pad)
        layoutParams = params(dp(TOUCH), dp(TOUCH))
        background = pressable(null, oval(Color.WHITE))
        contentDescription = label
        asButton(this)
        setOnClickListener { onClick() }
    }

    /** Drawn 32 dp tall inside a 40 dp touch target. */
    fun button(label: String, primary: Boolean = false, icon: Int? = null, onClick: () -> Unit): TextView {
        val ink = color(if (primary) R.color.on_ink else R.color.ink)
        return oneLine(text(label, Type.LABEL, ink)).apply {
            gravity = Gravity.CENTER
            minHeight = dp(TOUCH)
            // A drawable with an inset replaces the view's padding, so the padding is set after it.
            background = InsetDrawable(pressable(rounded(color(if (primary) R.color.ink else R.color.raised), 8)), 0, dp(4), 0, dp(4))
            setPadding(dp(12), dp(6), dp(12), dp(6))
            if (icon != null) {
                val drawable = context.getDrawable(icon)!!.mutate().apply {
                    setTint(ink)
                    setBounds(0, 0, dp(15), dp(15))
                }
                setCompoundDrawablesRelative(drawable, null, null, null)
                compoundDrawablePadding = dp(6)
            }
            asButton(this)
            setOnClickListener { onClick() }
        }
    }

    fun link(label: String, onClick: () -> Unit) = text(label, Type.META_BOLD, color(R.color.red_text)).apply {
        gravity = Gravity.CENTER
        minHeight = dp(TOUCH)
        minWidth = dp(TOUCH)
        setPadding(dp(8), 0, dp(8), 0)
        background = pressable(null, rounded(Color.WHITE, 8))
        asButton(this)
        setOnClickListener { onClick() }
    }

    fun scroll(content: View) = ScrollView(context).apply {
        addView(content)
        // It would light up the whole page for a keyboard user, over the row that has the focus.
        defaultFocusHighlightEnabled = false
    }

    fun section(label: String) = text(label, Type.SECTION, color(R.color.muted)).apply {
        setPadding(dp(16), dp(10), dp(16), dp(4))
        isAccessibilityHeading = true
    }

    /** A rounded block whose children are set apart by hairlines. */
    fun panel() = column().apply {
        background = rounded(color(R.color.panel), 12)
        clipToOutline = true
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        dividerDrawable = GradientDrawable().apply {
            setColor(color(R.color.line))
            setSize(0, hairline())
        }
        layoutParams = params(MATCH, WRAP, start = 12, end = 12)
    }

    fun hairline() = maxOf(1, dp(1f).toInt())

    fun rule() = View(context).apply {
        setBackgroundColor(color(R.color.line))
        layoutParams = LinearLayout.LayoutParams(MATCH, hairline())
    }

    /** A title over an optional detail, with whatever sits at the row's end. */
    fun row(title: String, detail: String? = null, vararg end: View, onClick: (() -> Unit)? = null) = line(gap = 8).apply {
        minimumHeight = dp(ROW)
        setPadding(dp(12), 0, dp(12), 0)
        addView(column().apply {
            layoutParams = params(0, WRAP, 1f)
            setPadding(0, dp(4), 0, dp(4))
            addView(text(title, Type.ROW))
            if (detail != null) addView(muted(detail))
        })
        for (view in end) addView(view)
        if (onClick != null) tappable(this, onClick)
    }

    fun chevron(side: Int = 16) = icon(R.drawable.ic_chevron, side, color(R.color.faint))

    fun tappable(view: View, onClick: () -> Unit) {
        view.background = pressable(view.background)
        view.setOnClickListener { onClick() }
        asButton(view)
    }

    fun tile(label: String, key: String) = text(label.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?", Type.TILE, Color.WHITE).apply {
        gravity = Gravity.CENTER
        // The letter is a picture of the app here, so it does not grow with the text size.
        setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(10f))
        background = rounded(TILES[Math.floorMod(key.hashCode(), TILES.size)], 4)
        layoutParams = params(dp(18), dp(18))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** One of a set of choices: a ring that fills when chosen, a name, and what choosing it means. */
    fun choice(title: String, detail: String?, chosen: Boolean, end: String? = null, onPick: () -> Unit) = line(gap = 10).apply {
        minimumHeight = dp(if (detail == null) TOUCH else 46)
        setPadding(dp(12), dp(4), dp(12), dp(4))
        addView(View(context).apply {
            layoutParams = params(dp(18), dp(18))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke(if (chosen) dp(5.5f).toInt() else dp(2), color(if (chosen) R.color.red else R.color.faint))
            }
        })
        addView(column().apply {
            layoutParams = params(0, WRAP, 1f)
            addView(text(title, Type.LABEL))
            if (detail != null) addView(muted(detail).apply { if (!largeText) oneLine(this) })
        })
        if (end != null) addView(muted(end))
        tappable(this, onPick)
        asChoice(this, chosen)
    }

    fun segments(labels: List<String>, chosen: Int, onPick: (Int) -> Unit) = LinearLayout(context).apply {
        background = InsetDrawable(rounded(color(R.color.segment_track), 8), 0, dp(3), 0, dp(3))
        setPadding(dp(2), dp(3), dp(2), dp(3))
        layoutParams = params(MATCH, WRAP)
        for ((index, label) in labels.withIndex()) {
            val on = index == chosen
            addView(text(label, Type.META_BOLD, color(if (on) R.color.on_ink else R.color.muted)).apply {
                gravity = Gravity.CENTER
                minHeight = dp(TOUCH)
                layoutParams = LinearLayout.LayoutParams(0, MATCH, 1f)
                val fill = rounded(if (on) color(R.color.ink) else Color.TRANSPARENT, 6)
                background = InsetDrawable(pressable(fill), 0, dp(2), 0, dp(2))
                setPadding(dp(6), 0, dp(6), 0)
                setOnClickListener { onPick(index) }
                asChoice(this, on)
            })
        }
    }

    @SuppressLint("UseSwitchCompatOrMaterialCode")
    fun toggle(label: String, onChange: (Boolean) -> Unit) = style(Switch(context), Type.LABEL_PLAIN).apply {
        this as Switch
        text = label
        minHeight = dp(ROW)
        setPadding(dp(12), dp(4), dp(12), dp(4))
        background = pressable(null)
        switchMinWidth = dp(38)
        switchPadding = dp(8)
        showText = false
        trackDrawable = states(
            on = GradientDrawable().apply { setColor(color(R.color.red)); cornerRadius = dp(11f); setSize(dp(38), dp(22)) },
            off = GradientDrawable().apply { setColor(color(R.color.track)); cornerRadius = dp(11f); setSize(dp(38), dp(22)) },
        )
        thumbDrawable = states(
            on = knob(Color.WHITE),
            off = knob(color(R.color.switch_knob_off)),
        )
        thumbTextPadding = 0
        thumbTintList = null
        trackTintList = null
        setOnCheckedChangeListener { _, checked -> onChange(checked) }
    } as Switch

    /** A layer inset, because Switch reads an InsetDrawable's inset as a shadow and lets it hang out of the track. */
    private fun knob(color: Int) = LayerDrawable(arrayOf(oval(color, 16))).apply { setLayerInset(0, dp(3), dp(3), dp(3), dp(3)) }

    private fun states(on: Drawable, off: Drawable) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_checked), on)
        addState(intArrayOf(), off)
    }

    fun slider(label: String, range: IntRange, step: Int, value: Int, onChange: (Int) -> Unit) = SeekBar(context).apply {
        max = (range.last - range.first) / step
        progress = (value - range.first) / step
        contentDescription = label
        fun groove(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(2f) }
        progressDrawable = LayerDrawable(arrayOf(
            groove(color(R.color.track)),
            android.graphics.drawable.ClipDrawable(groove(color(R.color.red)), Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL),
        )).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
            for (layer in 0..1) {
                setLayerHeight(layer, dp(4))
                setLayerGravity(layer, Gravity.CENTER_VERTICAL or Gravity.FILL_HORIZONTAL)
            }
        }
        // A new progress drawable starts at level 0, whatever the bar's progress already is.
        progressDrawable.level = if (max == 0) 0 else progress * 10_000 / max
        thumb = oval(color(R.color.slider_thumb), 16)
        thumbTintList = null
        progressTintList = null
        splitTrack = false
        background = null
        minimumHeight = dp(TOUCH)
        setPadding(dp(8), 0, dp(8), 0)
        thumbOffset = dp(8)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) onChange(range.first + progress * step)
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
    }

    fun asButton(view: View) = describe(view) { it.className = android.widget.Button::class.java.name }

    fun asChoice(view: View, chosen: Boolean) = describe(view) {
        it.className = RadioButton::class.java.name
        it.isCheckable = true
        @Suppress("DEPRECATION") // Its replacement is newer than minSdk.
        it.isChecked = chosen
    }

    private fun describe(view: View, change: (AccessibilityNodeInfo) -> Unit) {
        view.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                change(info)
            }
        }
    }

    companion object {
        const val TOUCH = 40
        const val ROW = 42
        private const val LARGE_TEXT = 1.15f
        private const val RIPPLE = 0x33808080
        private val TILES = intArrayOf(
            0xFF2F62D9.toInt(), 0xFFB0372B.toInt(), 0xFF8A6100.toInt(), 0xFF4A5A68.toInt(), 0xFF5B4BC4.toInt(), 0xFF1C7048.toInt(),
        )
    }
}
