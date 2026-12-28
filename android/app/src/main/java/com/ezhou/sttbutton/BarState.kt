package com.ezhou.sttbutton

/** What the take bar shows. */
sealed interface BarState {
    /** Tapped, and the microphone has not delivered anything yet. */
    data object Starting : BarState

    data object Recording : BarState

    /** The microphone is closed. [canSkip] while a clean is running that can be called off for the words as heard. */
    data class Writing(val microphoneLost: Boolean, val canSkip: Boolean) : BarState

    /** How a take ended when its text did not simply land. [recordedMs] is what the take had recorded. */
    data class Ended(val notice: BarNotice, val recordedMs: Long = 0, val canRetry: Boolean = false) : BarState
}

enum class BarAction { STOP, SKIP_CLEANUP, OPEN_TAKES, RETRY, ALLOW_MICROPHONE }

enum class BarNotice(val action: BarAction, val failed: Boolean) {
    COPIED_FIELD_CLOSED(BarAction.OPEN_TAKES, false),
    COPIED_APP_CHANGED(BarAction.OPEN_TAKES, false),
    COPIED_UNCONFIRMED(BarAction.OPEN_TAKES, false),
    NOT_COPIED(BarAction.OPEN_TAKES, true),
    MICROPHONE_BLOCKED(BarAction.ALLOW_MICROPHONE, true),
    MICROPHONE_UNAVAILABLE(BarAction.RETRY, true),
    NOTHING_WRITTEN(BarAction.RETRY, true),
    CUT_SHORT(BarAction.RETRY, true);

    companion object {
        /** For text that had no field to go to. */
        fun unplaced(reason: DiscardReason, copied: Boolean): BarNotice = when {
            !copied -> NOT_COPIED
            reason == DiscardReason.PACKAGE -> COPIED_APP_CHANGED
            else -> COPIED_FIELD_CLOSED
        }
    }
}

/** Minutes and seconds, as `0:09` or `12:30`. */
fun clockTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
