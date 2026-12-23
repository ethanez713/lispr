package com.ezhou.sttbutton

import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** What the user left in the field: [corrected] when the dictated [span] of [text] is not what was inserted. */
internal class TrackedEdit(val text: String, val span: Span?, val corrected: Boolean)

/**
 * Follows the field a take was inserted into, to log what the user sent. The latest non-empty
 * text is kept because a field often clears on send, and [onEnd] gets it when focus leaves.
 */
internal class FieldTracker(
    val takeId: String, private val service: DictationService, private val inserter: Inserter,
    private val field: AccessibilityNodeInfo, initial: String, private val inserted: String?, caretAfter: Int?,
    knownSpan: Span?, private val onEnd: (TrackedEdit) -> Unit,
) {
    private var latest = initial
    private val mirror = FieldMirror(initial)
    private var span = knownSpan ?: inserted?.let { SpanLocator.find(initial, it, caretAfter) }
    private val pkg = field.packageName?.toString()
    private var ended = false

    init {
        service.watchTextChanges(true)
    }

    fun accept(text: String) {
        if (text.isEmpty()) return
        latest = text
        mirror.sync(text)?.let { edit -> span = span?.apply(edit) }
    }

    fun onEvent(event: AccessibilityEvent) {
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> if (event.source == field) {
                event.source?.let(inserter::textOf)?.let(::accept)
            }
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> if (event.source != field) end()
            AccessibilityEvent.TYPE_WINDOWS_CHANGED ->
                if (service.focusedField()?.packageName?.toString() != pkg) end()
        }
    }

    fun end() {
        if (ended) return
        ended = true
        service.watchTextChanges(false)
        onEnd(TrackedEdit(latest, span, corrected()))
    }

    private fun corrected(): Boolean {
        val found = span ?: return false
        return latest.substring(found.start.coerceAtMost(latest.length), found.end.coerceAtMost(latest.length)) != inserted
    }
}
