package com.ezhou.sttbutton

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.view.inputmethod.EditorInfo

/**
 * The editor the keyboard is bound to, recorded from input-session callbacks: a take writing into its field
 * uses it to tell whether that field is still the one being edited.
 */
class SessionInputMethod(service: AccessibilityService) : InputMethod(service) {
    /** Told, on the main thread, of changes to the editor's text and selection and of input starting. */
    interface Listener {
        fun selectionChanged()
        fun inputStarted(session: InputSession, restarting: Boolean)
    }

    @Volatile
    var listener: Listener? = null

    // One immutable snapshot, so a reader never sees a package from one editor and a count from another.
    @Volatile
    private var current = InputSession.EMPTY

    fun snapshot(): InputSession = current

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        val seen = current
        current = seen.copy(
            packageName = attribute.packageName,
            inputType = attribute.inputType,
            starts = seen.starts + 1,
            fieldId = attribute.fieldId,
        )
        listener?.inputStarted(current, restarting)
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        listener?.selectionChanged()
    }

    override fun onFinishInput() {
        super.onFinishInput()
        // Input has ended, so there is no editor until the next start. The counts stay.
        val seen = current
        current = seen.copy(packageName = null, inputType = 0, fieldId = 0, finishes = seen.finishes + 1)
    }
}

/** One published view of [SessionInputMethod]: the editor, or none between sessions, and how many times input has started and finished. */
data class InputSession(
    val packageName: String?,
    val inputType: Int,
    val starts: Int,
    val finishes: Int,
    val fieldId: Int = 0,
) {
    fun field() = FieldId(packageName, fieldId)

    /** A password, number, phone or date field: nothing is dictated into one. */
    val excluded: Boolean get() = FieldPolicy.exclusion(password = false, inputType) != null

    /** Whether a take begun in [field] may still read and write here. */
    fun stillIn(field: FieldId): Boolean = field() == field && !excluded

    /**
     * Whether this session and the field placement read are the same editor: the same package,
     * and the same [FieldPolicy.exclusion] verdict. The session has no password flag of its own;
     * [EditorInfo] carries a password only as an input-type variation.
     */
    fun agrees(fieldPackage: String?, fieldPassword: Boolean, fieldInputType: Int): Boolean =
        packageName == fieldPackage &&
            FieldPolicy.exclusion(password = false, inputType) ==
            FieldPolicy.exclusion(fieldPassword, fieldInputType)

    companion object {
        val EMPTY = InputSession(packageName = null, inputType = 0, starts = 0, finishes = 0)
    }
}

/** An editor as the input method names it: the app and the app's own id for the field. */
data class FieldId(val packageName: String?, val id: Int) {
    /**
     * Whether input starting now, as [restarting] or not, is on another editor than this one. A restart of the
     * same editor is the same field, unless its input type rules it out: the fields of a web page or a Compose
     * screen share one id and move between each other by restarting.
     */
    fun leftBy(start: InputSession, restarting: Boolean): Boolean = start.excluded || (!restarting && start.field() != this)
}
