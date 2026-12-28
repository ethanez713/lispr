package com.ezhou.sttbutton

import android.app.Dialog
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher

/** A panel over the foot of the screen, closed by its button, by Back, or by a tap above it. */
class Sheet(context: Context) : Dialog(context, R.style.Theme_Lispr_Sheet) {
    private val ui = Ui(context)
    private val content = ui.column().apply {
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        dividerDrawable = GradientDrawable().apply {
            setColor(ui.color(R.color.line))
            setSize(0, ui.hairline())
        }
    }

    /** What Back does instead of closing the sheet, while there is somewhere to go back to. */
    var onBack: (() -> Unit)? = null
        set(value) {
            field = value
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(goBack)
            if (value != null) onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, goBack)
        }
    private val goBack = OnBackInvokedCallback { onBack?.invoke() }

    init {
        val body = ui.column().apply {
            background = GradientDrawable().apply {
                setColor(ui.color(R.color.panel))
                val round = ui.dp(16f)
                cornerRadii = floatArrayOf(round, round, round, round, 0f, 0f, 0f, 0f)
            }
            clipToOutline = true
            isClickable = true
            addView(ui.scroll(content))
        }
        val scrim = FrameLayout(context).apply {
            setBackgroundColor(SCRIM)
            setOnClickListener { cancel() }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(body, FrameLayout.LayoutParams(ui.dp(MAX_WIDTH).coerceAtMost(resources.displayMetrics.widthPixels), WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(bars.left, bars.top + ui.dp(24), bars.right, 0)
                body.setPadding(0, 0, 0, bars.bottom)
                insets
            }
        }
        setContentView(scrim)
        window?.setLayout(MATCH, MATCH)
        @Suppress("DEPRECATION") // Android 13 and 14 still need it.
        window?.setDecorFitsSystemWindows(false)
    }

    /** Replaces what the sheet shows; [build] adds rows in order. */
    fun fill(build: (LinearLayout) -> Unit) {
        content.removeAllViews()
        build(content)
    }

    private companion object {
        const val SCRIM = 0x99000000.toInt()
        const val MAX_WIDTH = 520
    }
}
