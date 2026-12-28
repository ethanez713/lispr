package com.ezhou.sttbutton

import org.json.JSONArray

/** Where the text of a finished take can go, as the controller found the field when the engine finished. */
enum class Delivery {
    INSERT, BLANK, NO_FIELD, OTHER_PACKAGE;

    companion object {
        /**
         * Where [body] may go. Focus can have moved since the tap, to another app or to a password field beside the
         * one the take began in, so the target is judged again here. [takePkg] is null when the tap found no app.
         */
        fun of(body: String, target: TargetField?, takePkg: String?): Delivery = when {
            body.isBlank() -> BLANK
            target == null -> NO_FIELD
            takePkg != null && target.pkg != takePkg -> OTHER_PACKAGE
            FieldPolicy.exclusion(target.password, target.inputType) != null -> NO_FIELD
            else -> INSERT
        }
    }
}

/** The field with focus at the stop. */
data class TargetField(val pkg: String?, val password: Boolean, val inputType: Int)

sealed interface TakeEvent {
    data class Tap(val micGranted: Boolean) : TakeEvent
    data object RecorderStarted : TakeEvent
    data object RecorderStartFailed : TakeEvent
    data class ButtonShown(val shown: Boolean) : TakeEvent
    /** The recording started as number [recording] of the take has used up its time. */
    data class Cap(val recording: Int) : TakeEvent
    data object Silence : TakeEvent
    data object MicFailed : TakeEvent
    data object PackageChanged : TakeEvent
    data object LanguageLeft : TakeEvent
    data object FieldGone : TakeEvent

    /** The field was emptied in one edit that removed all of the take's text, as a chat app's send does. */
    data object FieldSent : TakeEvent

    /** The take writes into its field as the words are heard, so the bubble stays hidden unless writes are held. */
    data object FieldTake : TakeEvent

    /** [held] while a write would land under the user's typing. */
    data class WritesHeld(val held: Boolean) : TakeEvent
    data object Error : TakeEvent
    data class EngineFinished(val delivery: Delivery) : TakeEvent

    /** Events a [TakeEffect.Schedule] asks to have sent back. */
    data class HiddenCheckDue(val token: Int) : TakeEvent
    data object FlashEnded : TakeEvent

    /** The user would rather have the words as heard than wait for the clean that is running. */
    data object SkipCleanup : TakeEvent
}

sealed interface TakeEffect {
    /** Load or reuse the models, start the engine and the recorder, and answer with RecorderStarted or RecorderStartFailed. */
    data object StartTake : TakeEffect
    data object StopRecorder : TakeEffect
    data object StopEngine : TakeEffect

    /** The recorder starts again on the take that is already open. */
    data object StartRecorder : TakeEffect

    /** The engine leaves the stop and keeps the same slicer, document and region. */
    data object ResumeEngine : TakeEffect
    data object CancelCleaner : TakeEffect
    data object ShowBubble : TakeEffect
    data object HideBubble : TakeEffect
    data class SetButton(val mode: ButtonMode) : TakeEffect
    data object Recheck : TakeEffect
    data class Insert(val trigger: String) : TakeEffect
    data class CopyUnplaced(val reason: DiscardReason, val trigger: String) : TakeEffect
    data class LogDiscard(val reason: DiscardReason, val trigger: String?) : TakeEffect

    /** Everything a take holds besides its models: the cost sampler and the recording service. */
    data object Release : TakeEffect
    data object ParkModels : TakeEffect
    data class Schedule(val delayMs: Long, val event: TakeEvent) : TakeEffect
}

/**
 * One take's lifecycle, as a function of the events that reach it: every decision about starting,
 * stopping, discarding and the button's absence is here, and the controller turns
 * Android callbacks into events and carries out the effects. Every timed rule is an effect that schedules
 * an event, and an event that no longer applies is ignored, so nothing is cancelled.
 */
class TakeSession(val take: Take, private val capMs: Long, private val clock: () -> Long) {
    private enum class Phase { NEW, STARTING, OPEN, ENDED }

    private var phase = Phase.NEW
    private val hiddenWatch = HiddenWatch(HIDDEN_GRACE_MS)
    private var hiddenToken = 0
    private var bubbleShown = false
    private var buttonShown = true
    private var flashing = false
    private var intoField = false
    private var writesHeld = false
    private var provisionalWrites = 0
    private var firstTextMs: Long? = null

    var stopTrigger: String = TRIGGER_STOP
        private set
    private val stopTriggers = mutableListOf<String>()

    /** One entry per stop, in order. [stopTrigger] is the last. */
    val triggers: List<String> get() = stopTriggers
    var resumes = 0
        private set
    private var recordingSinceMs = 0L
    private var recordedMs = 0L

    /** How long the microphone has recorded into this take so far. */
    val recordedSoFarMs: Long get() = recordedMs + if (phase == Phase.OPEN && take.state == TakeState.OPEN) clock() - recordingSinceMs else 0

    /** "done" once the engine finishes; "abandoned" when the take ends without that. */
    var cleanup = "abandoned"
        private set

    /** [provisionalWrites] and [firstTextMs] (tap to the first write into the field) land on the ending line. */
    fun noteTextTiming(provisionalWrites: Int, firstTextMs: Long?) {
        this.provisionalWrites = provisionalWrites
        this.firstTextMs = firstTextMs
    }

    fun endingFields(trigger: String?): Array<Pair<String, Any?>> = arrayOf(
        "trigger" to trigger,
        "triggers" to JSONArray(triggers),
        "resumes" to resumes,
        "cleanup" to cleanup,
        "provisional_writes" to provisionalWrites,
        "first_text_ms" to firstTextMs,
    )

    /** The take has ended and no flash is left on the button; a tap now starts another take. */
    val finished: Boolean get() = phase == Phase.ENDED && !flashing

    val ended: Boolean get() = phase == Phase.ENDED

    val buttonMode: ButtonMode get() = when {
        flashing -> ButtonMode.FAILED
        phase == Phase.OPEN && take.state == TakeState.OPEN -> ButtonMode.RECORDING
        phase == Phase.OPEN -> ButtonMode.CLEANING
        else -> ButtonMode.IDLE
    }

    fun on(event: TakeEvent): List<TakeEffect> = buildList { handle(event, this) }

    private fun handle(event: TakeEvent, out: MutableList<TakeEffect>) {
        when (event) {
            is TakeEvent.Tap -> onTap(event, out)
            TakeEvent.RecorderStarted -> if (phase == Phase.STARTING) opened(out)
            TakeEvent.RecorderStartFailed -> if (phase == Phase.STARTING) discard(DiscardReason.ERROR, null, out)
            is TakeEvent.ButtonShown -> if (isOpen) onButtonShown(event.shown, out)
            is TakeEvent.HiddenCheckDue -> if (isOpen && event.token == hiddenToken) out += TakeEffect.Recheck
            is TakeEvent.Cap -> if (event.recording == resumes) stop(TRIGGER_CAP, out)
            TakeEvent.Silence -> stop(TRIGGER_SILENCE, out)
            TakeEvent.MicFailed -> stop(TRIGGER_MIC, out)
            TakeEvent.PackageChanged -> stop(TRIGGER_PACKAGE, out)
            TakeEvent.FieldGone -> {
                intoField = false
                stop(TRIGGER_FIELD, out)
            }
            TakeEvent.FieldSent -> if (isOpen) discard(DiscardReason.SENT, null, out)
            TakeEvent.FieldTake -> {
                intoField = true
                if (isOpen) syncBubble(out)
            }
            is TakeEvent.WritesHeld -> {
                writesHeld = event.held
                if (isOpen && intoField) syncBubble(out)
            }
            TakeEvent.LanguageLeft -> if (isOpen) discard(DiscardReason.LANGUAGE, null, out)
            TakeEvent.Error -> if (isOpen) discard(DiscardReason.ERROR, null, out)
            is TakeEvent.EngineFinished -> onEngineFinished(event.delivery, out)
            TakeEvent.FlashEnded -> if (flashing) {
                flashing = false
                out += TakeEffect.SetButton(buttonMode)
            }
            TakeEvent.SkipCleanup -> if (isOpen && take.state == TakeState.STOPPING) out += TakeEffect.CancelCleaner
        }
    }

    private val isOpen: Boolean get() = phase == Phase.OPEN && !take.finished

    private fun onTap(tap: TakeEvent.Tap, out: MutableList<TakeEffect>) {
        when {
            flashing -> Unit
            phase == Phase.NEW && !tap.micGranted -> {
                phase = Phase.ENDED
                flash(out)
            }
            phase == Phase.NEW -> {
                phase = Phase.STARTING
                out += TakeEffect.StartTake
            }
            isOpen && take.state == TakeState.OPEN -> stop(TRIGGER_STOP, out)
            isOpen && take.state == TakeState.STOPPING && stopTrigger != TRIGGER_CAP && tap.micGranted -> resume(out)
        }
    }

    private fun opened(out: MutableList<TakeEffect>) {
        phase = Phase.OPEN
        showBubble(out)
        scheduleCap(out)
        out += TakeEffect.SetButton(buttonMode)
    }

    /** The cap counts recorded time over the whole take, not the time spent cleaning between recordings. */
    private fun scheduleCap(out: MutableList<TakeEffect>) {
        recordingSinceMs = clock()
        out += TakeEffect.Schedule((capMs - recordedMs).coerceAtLeast(0), TakeEvent.Cap(resumes))
    }

    /** With the button, and for a field take only while writes are held; the preview then has nowhere else to go. */
    private fun bubbleWanted(): Boolean = buttonShown && (!intoField || writesHeld)

    private fun showBubble(out: MutableList<TakeEffect>) {
        if (bubbleShown || !bubbleWanted()) return
        bubbleShown = true
        out += TakeEffect.ShowBubble
    }

    private fun hideBubble(out: MutableList<TakeEffect>) {
        if (!bubbleShown) return
        bubbleShown = false
        out += TakeEffect.HideBubble
    }

    private fun syncBubble(out: MutableList<TakeEffect>) {
        if (bubbleWanted()) showBubble(out) else hideBubble(out)
    }

    private fun onButtonShown(shown: Boolean, out: MutableList<TakeEffect>) {
        hiddenToken++
        buttonShown = shown
        if (!shown) hideBubble(out)
        val recording = take.state == TakeState.OPEN
        when (val wait = hiddenWatch.stopInMs(shown, recording, clock())) {
            null -> if (recording) showBubble(out)
            0L -> stop(TRIGGER_KEYBOARD, out)
            else -> if (recording) out += TakeEffect.Schedule(wait, TakeEvent.HiddenCheckDue(hiddenToken))
        }
    }

    private fun stop(trigger: String, out: MutableList<TakeEffect>) {
        if (!isOpen || !take.requestStop()) return
        recordedMs += clock() - recordingSinceMs
        stopTriggers += trigger
        stopTrigger = trigger
        if (trigger == TRIGGER_MIC) flash(out) else out += TakeEffect.SetButton(buttonMode)
        out += TakeEffect.StopRecorder
        out += TakeEffect.StopEngine
        if (trigger == TRIGGER_KEYBOARD || trigger == TRIGGER_PACKAGE) {
            bubbleShown = false
            out += TakeEffect.HideBubble
        }
        out += TakeEffect.Recheck
    }

    private fun resume(out: MutableList<TakeEffect>) {
        if (!take.resume()) return
        resumes++
        buttonShown = true
        out += TakeEffect.CancelCleaner
        out += TakeEffect.ResumeEngine
        out += TakeEffect.StartRecorder
        scheduleCap(out)
        showBubble(out)
        out += TakeEffect.SetButton(buttonMode)
    }

    private fun onEngineFinished(delivery: Delivery, out: MutableList<TakeEffect>) {
        if (!isOpen || take.state != TakeState.STOPPING) return
        cleanup = "done"
        when (delivery) {
            Delivery.BLANK -> discard(DiscardReason.EMPTY, stopTrigger, out)
            Delivery.NO_FIELD -> unplaced(DiscardReason.NO_FIELD, out)
            Delivery.OTHER_PACKAGE -> unplaced(DiscardReason.PACKAGE, out)
            Delivery.INSERT -> {
                out += TakeEffect.Insert(stopTrigger)
                take.markInserted()
                end(out)
            }
        }
    }

    private fun unplaced(reason: DiscardReason, out: MutableList<TakeEffect>) {
        out += TakeEffect.CopyUnplaced(reason, stopTrigger)
        take.discard(reason)
        end(out)
    }

    private fun discard(reason: DiscardReason, trigger: String?, out: MutableList<TakeEffect>) {
        val recorded = recordedSoFarMs
        if (!take.discard(reason)) return
        recordedMs = recorded
        out += TakeEffect.StopRecorder
        out += TakeEffect.LogDiscard(reason, trigger)
        if (reason == DiscardReason.ERROR) flash(out)
        out += TakeEffect.CancelCleaner
        end(out)
    }

    private fun flash(out: MutableList<TakeEffect>) {
        flashing = true
        out += TakeEffect.SetButton(ButtonMode.FAILED)
        out += TakeEffect.Schedule(FAILED_HOLD_MS, TakeEvent.FlashEnded)
    }

    private fun end(out: MutableList<TakeEffect>) {
        phase = Phase.ENDED
        bubbleShown = false
        out += TakeEffect.Release
        out += TakeEffect.SetButton(buttonMode)
        out += TakeEffect.Recheck
        out += TakeEffect.ParkModels
    }

    companion object {
        const val TRIGGER_STOP = "stop"
        const val TRIGGER_CAP = "cap"
        const val TRIGGER_KEYBOARD = "keyboard"
        const val TRIGGER_PACKAGE = "package"
        const val TRIGGER_FIELD = "field"
        const val TRIGGER_SILENCE = "silence"
        const val TRIGGER_MIC = "mic"
        const val HIDDEN_GRACE_MS = 700L
        const val FAILED_HOLD_MS = 1_500L
    }
}
