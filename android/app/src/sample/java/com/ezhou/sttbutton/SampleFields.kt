package com.ezhou.sttbutton

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.EditText
import kotlin.math.sin

/**
 * adb shell am start -n com.ezhou.sttbutton.sample/com.ezhou.sttbutton.SampleFields [--ez chat true] [--ez bar true]
 *
 * The two shapes of field a take is written into: a note that fills the page, or a chat box on the keyboard.
 * bar puts a recording bar with made-up levels on the page, so its motion can be watched without the service.
 */
class SampleFields : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val chat = intent.getBooleanExtra("chat", false)
        val ui = Ui(this)
        val field = EditText(this).apply {
            // The one field of its own that the service puts the button up for.
            id = R.id.try_field
            ui.style(this, Type.BODY)
            hint = if (chat) "Message" else "Note"
            setHintTextColor(ui.color(R.color.muted))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            gravity = if (chat) Gravity.CENTER_VERTICAL else Gravity.TOP
            background = if (chat) ui.rounded(ui.color(R.color.raised), 20) else null
            setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10))
        }
        setContentView(ui.column().apply {
            addView(ui.text(if (chat) "Garden group" else "Saturday", Type.TITLE).apply { setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(6)) })
            if (chat) addView(View(context), ui.params(MATCH, 0, 1f))
            if (intent.getBooleanExtra("bar", false)) addView(recordingBar(), ui.params(MATCH, WRAP, start = 8, end = 8))
            addView(field, if (chat) ui.params(MATCH, WRAP, start = 12, end = 12, top = 6, bottom = 6) else ui.params(MATCH, 0, 1f))
            setOnApplyWindowInsetsListener { v, insets ->
                val edges = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(edges.left, edges.top, edges.right, edges.bottom)
                insets
            }
        })
        field.requestFocus()
    }

    private fun recordingBar(): TakeBarView {
        val startedMs = SystemClock.uptimeMillis()
        fun elapsedMs() = SystemClock.uptimeMillis() - startedMs
        return TakeBarView(this, { DoubleArray(7) { -45 + 20 * sin(elapsedMs() / 230.0) } }, ::elapsedMs) {}.apply { show(BarState.Recording) }
    }

    override fun onResume() {
        super.onResume()
        window.insetsController?.show(WindowInsets.Type.ime())
    }
}
