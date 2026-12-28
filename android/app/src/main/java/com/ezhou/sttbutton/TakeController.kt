package com.ezhou.sttbutton

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Carries out takes for the accessibility service. Android's callbacks become [TakeEvent]s for a
 * [TakeSession], which decides; this class executes the [TakeEffect]s it returns and holds no decision of
 * its own. Everything here runs on the main thread except the recorder's, the models' and the worker's.
 */
class TakeController(
    private val service: DictationService,
    private val overlay: Overlay,
    private val bubble: BubbleOverlay,
    private val bar: BarOverlay,
) {
    private val tag = DictationService.TAG
    private val handler = Handler(Looper.getMainLooper())
    private val configBytes = service.assets.open("pipeline.json").use { it.readBytes() }
    private val cfg = PipelineConfig.fromAssets(service.assets, configBytes)
    private val configId by lazy {
        ConfigId.of(configBytes, ModelFiles.required.map { it to File(service.filesDir, it).length() })
    }
    private val logFile = File(service.filesDir, "logs/edits.jsonl")
    private val lines = EditLog(logFile) { Log.e(tag, "edit log line lost", it) }
    private val log = TakeLog(lines)
    private val audio = service.getSystemService(AudioManager::class.java)
    private val media = MediaPause(AndroidFocusPort(audio))
    private val inserter = Inserter(service)
    private val takesDir = File(service.filesDir, "takes")

    /** The latest take's session: open, ending, or flashing its failure on the button. */
    private var session: TakeSession? = null
    private val runs = HashMap<TakeSession, TakeRun>()
    private var fieldAtTap: AccessibilityNodeInfo? = null
    private var tapField = TapField(
        Category.DEFAULT, cfg.styles.getValue(Category.DEFAULT), StyleSource.DEFAULT, null, null, null, null,
    )
    private val bubbleQueued = AtomicBoolean(false)
    private var tracker: FieldTracker? = null

    /** Accessibility events this process has handled, so the log shows the traffic between takes. */
    private var eventsSeen = 0L
    private var parked: Models? = null
    private var shutDown = false

    /** What the bar says once the take has ended, or null when it simply closes. */
    private var notice: BarState.Ended? = null
    private val releaseParked = Runnable { releaseParkedNow() }

    private val open: TakeSession? get() = session?.takeIf { !it.ended }

    /** The open take's state for the trace log, NONE between takes. */
    val stateName: String get() = open?.take?.state?.name ?: "NONE"

    fun onTap() {
        val current = session?.takeIf { !it.finished }
        if (current != null) {
            dispatch(current, TakeEvent.Tap(micGranted()))
            return
        }
        val field = service.focusedField()
        val pkg = field?.packageName?.toString() ?: service.activePackage() ?: UNKNOWN_PACKAGE
        tapField = readTapField(pkg, field, styleBook())
        val fresh = TakeSession(Take(UUID.randomUUID().toString(), pkg, SystemClock.elapsedRealtime()), cfg.takeCapS * 1000L) {
            SystemClock.uptimeMillis()
        }
        session = fresh
        notice = null
        fieldAtTap = field
        dispatch(fresh, TakeEvent.Tap(micGranted()))
    }

    fun onBarAction(action: BarAction) {
        when (action) {
            BarAction.STOP -> open?.takeIf { it.take.state == TakeState.OPEN }?.let { dispatch(it, TakeEvent.Tap(micGranted())) }
            BarAction.SKIP_CLEANUP -> open?.let { dispatch(it, TakeEvent.SkipCleanup) }
            BarAction.RETRY -> {
                // The button ignores taps while it flashes a failure; asking for another take ends the flash.
                if (session?.ended == true) session = null
                onTap()
            }
            BarAction.OPEN_TAKES -> openApp(Tab.TAKES)
            BarAction.ALLOW_MICROPHONE -> openApp(Tab.SETUP, allowMicrophone = true)
        }
    }

    private fun openApp(tab: Tab, allowMicrophone: Boolean = false) {
        service.startActivity(MainActivity.intent(service, tab, allowMicrophone).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Built at the tap, so a settings change applies to the next take without a restart. */
    private fun styleBook() = StyleBook(
        cfg, StyleStore.load(service.getSharedPreferences(StyleStore.PREFS, Context.MODE_PRIVATE)).overrides(),
    )

    private fun readTapField(pkg: String, field: AccessibilityNodeInfo?, book: StyleBook): TapField {
        if (field == null) {
            // No input type to read. multiLine keeps that from classifying as a form, so only the package decides.
            val resolved = book.resolve(pkg, 0, true, null)
            return TapField(resolved.category, resolved.style, resolved.source, null, null, null, null)
        }
        val inputType = field.inputType
        val multiLine = FieldPolicy.multiLine(field.isMultiLine, inputType)
        val hint = field.hintText?.toString()
        val viewId = field.viewIdResourceName
        val resolved = book.resolve(pkg, inputType, multiLine, viewId)
        return TapField(resolved.category, resolved.style, resolved.source, inputType, multiLine, hint, viewId)
    }

    private fun micGranted(): Boolean {
        val granted = service.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!granted) Log.w(tag, "tap ignored: the microphone permission is not granted")
        return granted
    }

    /** Called with every placement: a take records only while its button is on screen. */
    fun onButtonShown(shown: Boolean) {
        val current = open
        if (current == null) {
            if (!shown) bubble.hide()
            return
        }
        dispatch(current, TakeEvent.ButtonShown(shown))
    }

    /** The keyboard setting changed to a language other than English. */
    fun onLanguageLeft() {
        open?.let { dispatch(it, TakeEvent.LanguageLeft) }
    }

    /** Band levels of the open take, or null when no take is open. */
    fun currentBands(): DoubleArray? = open?.let { runs[it] }?.level?.recentBands

    fun onAccessibilityEvent(event: AccessibilityEvent) {
        eventsSeen++
        open?.let { current ->
            val focused = service.focusedField()?.packageName?.toString()
            if (focused != null && current.take.pkg != UNKNOWN_PACKAGE && focused != current.take.pkg) dispatch(current, TakeEvent.PackageChanged)
        }
        tracker?.onEvent(event)
    }

    private fun sessionSnapshot(): InputSession = (service.inputMethod as? SessionInputMethod)?.snapshot() ?: InputSession.EMPTY

    private fun fieldRun(): TakeRun? = open?.let { runs[it] }?.takeIf { it.fieldDoc != null && !it.detached }

    /** The editor's text or selection changed: whatever made the change reaches the take's region. */
    fun onFieldChanged() {
        val run = fieldRun() ?: return
        if (!checkNotNull(run.fieldDoc).sync()) run.engine.detach()
    }

    /** Input started on an editor: another one than the take's ends its writes, the same one only syncs. */
    fun onInputStarted(session: InputSession, restarting: Boolean) {
        val run = fieldRun() ?: return
        if (run.fieldId.leftBy(session, restarting)) run.engine.detach() else onFieldChanged()
    }

    /** How long the open take has recorded, for the bar's clock. */
    fun recordedMs(): Long = open?.recordedSoFarMs ?: 0

    private fun dispatch(current: TakeSession, event: TakeEvent) {
        val run = runs[current]
        val wasEnded = current.ended
        for (effect in current.on(event)) execute(current, run, effect)
        if (current !== session) return
        if (!current.ended) syncBar(current) else if (!wasEnded) closeBar(current, event)
    }

    /** The bar comes and goes with the button, so a take finishing behind another screen has neither. */
    private fun syncBar(current: TakeSession) {
        val run = runs[current]
        if (run == null || !overlay.isShowing) {
            bar.hide()
            return
        }
        bar.avoid(inTheWay())
        bar.show(
            if (current.take.state == TakeState.OPEN) BarState.Recording
            else BarState.Writing(microphoneLost = current.stopTrigger == TakeSession.TRIGGER_MIC, canSkip = run.engine.cleaningForStop && writingLong(run)),
        )
    }

    /** Most cleanups are over before a button for skipping them could be read. */
    private fun writingLong(run: TakeRun) = SystemClock.elapsedRealtime() - run.stoppedAtMs >= OFFER_SKIP_MS

    private fun closeBar(current: TakeSession, event: TakeEvent) {
        if (event is TakeEvent.Tap && !event.micGranted) notice = BarState.Ended(BarNotice.MICROPHONE_BLOCKED)
        if (shutDown) notice = null
        notice?.let {
            bar.avoid(inTheWay())
            bar.show(it.copy(recordedMs = current.recordedSoFarMs, canRetry = overlay.isShowing))
        } ?: bar.hide()
    }

    private var inTheWayAtMs = 0L
    private var inTheWay = emptyList<Bounds>()

    /** The field being written into and a button dragged off the keyboard. Asking the app costs a call into its process, so not at every tick. */
    private fun inTheWay(): List<Bounds> {
        val now = SystemClock.uptimeMillis()
        if (now - inTheWayAtMs < IN_THE_WAY_MS) return inTheWay
        inTheWayAtMs = now
        inTheWay = listOfNotNull(
            service.focusedField()?.let { FieldBounds.toKeepClear(it, bar.area()) },
            overlay.lastShown?.takeIf { overlay.isShowing && overlay.isDragged },
        )
        return inTheWay
    }

    private fun execute(current: TakeSession, run: TakeRun?, effect: TakeEffect) {
        when (effect) {
            TakeEffect.StartTake -> startTake(current)
            TakeEffect.StopRecorder -> run?.let(::stopRecorder)
            TakeEffect.StopEngine -> run?.let { stopEngine(current, it) }
            TakeEffect.StartRecorder -> run?.let { startRecorder(current, it) }
            TakeEffect.ResumeEngine -> run?.let {
                it.driver.resume()
                postProvisional(it)
            }
            TakeEffect.CancelCleaner -> run?.models?.cleaner()?.cancel()
            TakeEffect.ShowBubble -> {
                bubble.show()
                scheduleBubble()
            }
            TakeEffect.HideBubble -> bubble.hide()
            // A failure's flash can outlast the take that follows it from the bar's Retry.
            is TakeEffect.SetButton -> if (current === session) overlay.setMode(effect.mode)
            TakeEffect.Recheck -> service.recheck()
            is TakeEffect.Insert -> run?.let { insert(current, it, effect.trigger) }
            is TakeEffect.CopyUnplaced -> run?.let { copyUnplaced(current, it, effect.reason, effect.trigger) }
            is TakeEffect.LogDiscard -> run?.let { logDiscard(current, it, effect.reason, effect.trigger) }
            TakeEffect.Release -> run?.let { release(current, it) }
            TakeEffect.ParkModels -> run?.let(::settleAndPark)
            is TakeEffect.Schedule -> handler.postDelayed({ dispatch(current, effect.event) }, effect.delayMs)
        }
    }

    private fun startTake(current: TakeSession) {
        val take = current.take
        tracker?.end()
        val field = fieldAtTap
        val warm = parked
        parked = null
        handler.removeCallbacks(releaseParked)
        val (fieldRead, fieldOffset) = readField()
        val mediaActive = audio.isMusicActive
        val mediaFocus = if (media.pause()) "granted" else "failed"
        log.started(take.id, "pkg" to take.pkg, "models_warm" to (warm != null), "config_id" to configId,
            "field_read" to fieldRead, "field_offset" to fieldOffset,
            "proc_cpu_ms" to Process.getElapsedCpuTime(),
            "proc_age_ms" to SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime(),
            "proc_events" to eventsSeen,
            "media_active" to mediaActive, "media_focus" to mediaFocus)
        val models = warm ?: Models.forFiles(service.filesDir, cfg)
        val bubbleText = BubbleText().apply { onChange = ::scheduleBubble }
        val taken = sessionSnapshot().field()
        val port = A11yEditorPort({ service.inputMethod?.currentInputConnection }, { sessionSnapshot().stillIn(taken) })
        val fieldDoc = FieldDocument(port) { SystemClock.uptimeMillis() }
            .takeIf { Documents.choose(port.read()) == DocumentKind.FIELD && it.sync() }
        val slicer = if (fieldDoc != null) Slicer.fromConfigForField(cfg) else Slicer.fromConfig(cfg)
        val engine = TakeEngine(
            fieldDoc ?: BufferDocument(), slicer, models.recognizer, models.cleaner(),
            if (fieldDoc != null) WholePolicy(cfg, tapField.style) else ChunkPolicy(cfg, tapField.style), cfg,
            style = tapField.style,
            jobs = { log.job(take.id, it) }, prepareCleaner = models::prepareCleaner,
            nowMs = SystemClock::elapsedRealtime, multiLine = tapField.multiLine ?: true,
        ).also {
            it.onText = if (fieldDoc != null) null else bubbleText::region
            it.onCovered = bubbleText::covered
            it.onDetached = {
                runs[current]?.detached = true
                it.onText = bubbleText::region
                dispatch(current, TakeEvent.FieldGone)
            }
            it.onSent = { dispatch(current, TakeEvent.FieldSent) }
        }
        val executor = Executors.newSingleThreadExecutor { Thread(it, "take-worker") }
        val driver = TakeDriver(
            engine, worker = { executor.execute(it) },
            onDone = { result -> runs[current]?.let { onEngineDone(current, it, result) } },
            onError = { e ->
                Log.e(tag, "take failed", e)
                dispatch(current, TakeEvent.Error)
            },
            onTick = {
                runs[current]?.let {
                    if (cfg.stopSilenceS?.let { limit -> engine.silenceS() >= limit } == true) dispatch(current, TakeEvent.Silence)
                    if (current === session && !current.ended) syncBar(current)
                }
            },
        )
        driver.onWritesHeld = { held -> dispatch(current, TakeEvent.WritesHeld(held)) }
        models.onCleanerLoaded = driver::wake
        val preview = PreviewRecognizer(models::awaitPreview, bubbleText::preview)
        val pcm = File(takesDir, "${take.id}.pcm")
        val level = AudioLevel()
        val recorder = service.capture(pcm, onFailure = { e ->
            Log.e(tag, "recording failed", e)
            handler.post { dispatch(current, TakeEvent.MicFailed) }
        }) { samples, length ->
            level.add(samples, length)
            val slices = slicer.feed(samples, length)
            engine.onAudio()
            if (slices.isNotEmpty()) driver.wake()
            preview.offer(samples, length, slicer.paused)
        }
        val cost = TakeCost(AndroidCostProbe(service)).also { it.start() }
        val run = TakeRun(
            take, tapField, models, engine, driver, recorder, cost, CostSampler(cost), bubbleText, preview, level, executor,
            field, fieldDoc, taken, fieldRead, textBefore = fieldDoc?.read()?.text.orEmpty(),
        )
        runs[current] = run
        try {
            recorder.start()
        } catch (e: Exception) {
            Log.e(tag, "recording failed to start", e)
            notice = BarState.Ended(BarNotice.MICROPHONE_UNAVAILABLE)
            dispatch(current, TakeEvent.RecorderStartFailed)
            return
        }
        holdMicrophone()
        pruneTakeAudio(pcm.name)
        Log.i(tag, "take start pkg=${take.pkg}")
        if (fieldDoc != null) dispatch(current, TakeEvent.FieldTake)
        driver.start()
        dispatch(current, TakeEvent.RecorderStarted)
    }

    /** Only once the recorder runs: a foreground service stopped before it could start, as a failed take would, crashes the app. */
    private fun holdMicrophone() {
        try {
            service.startForegroundService(RecordingService.recording(service, 0))
        } catch (e: Exception) {
            Log.e(tag, "microphone foreground service refused", e)
        }
    }

    /** How the focused field reads through the accessibility service's input connection, and the offset it reported. */
    private fun readField(): Pair<String, Int?> {
        val surrounding = try {
            service.inputMethod?.currentInputConnection?.getSurroundingText(FieldRead.WINDOW, FieldRead.WINDOW, 0)
        } catch (e: Exception) {
            null
        } ?: return FieldRead.NONE to null
        val text = surrounding.text?.toString().orEmpty()
        return FieldRead.classify(surrounding.offset, surrounding.selectionStart, surrounding.selectionEnd, text.length) to surrounding.offset
    }

    private fun stopRecorder(run: TakeRun) {
        media.resume()
        try {
            run.recorder.stop()
        } catch (e: Exception) {
            Log.w(tag, "recorder did not stop cleanly", e)
        }
    }

    private fun startRecorder(current: TakeSession, run: TakeRun) {
        media.pause()
        RecordingService.showRecording(service, current.recordedSoFarMs)
        try {
            run.recorder.start()
        } catch (e: Exception) {
            Log.e(tag, "recording failed to start", e)
            dispatch(current, TakeEvent.MicFailed)
        }
    }

    private fun stopEngine(current: TakeSession, run: TakeRun) {
        Log.i(tag, "take stop trigger=${current.stopTrigger}")
        run.stoppedAtMs = SystemClock.elapsedRealtime()
        RecordingService.showWriting(service)
        run.driver.stop()
    }

    private fun onEngineDone(current: TakeSession, run: TakeRun, result: LiveResult) {
        run.result = result
        val doc = run.fieldDoc
        val written = doc?.takeUnless { run.detached }?.read()
        if (doc != null && !run.detached && written == null) run.engine.detach()
        // That read can find the message sent, which has ended the take.
        if (current.ended) return
        when {
            doc == null -> deliverThroughLadder(current, run, result)
            written == null -> deliverUnwritten(current, run, result)
            else -> deliverWritten(current, run, doc, written)
        }
    }

    /** The field is gone: what was heard after the last write has nowhere to go but the clipboard. */
    private fun deliverUnwritten(current: TakeSession, run: TakeRun, result: LiveResult) {
        val body = shape(Pipeline.withoutSignOff(result.cleaned).trim(), run, casual = false, multiLine = null)
        run.placement = PlannedText(null, null, body)
        dispatch(current, TakeEvent.EngineFinished(if (body.isBlank()) Delivery.BLANK else Delivery.NO_FIELD))
    }

    /** The dictation is in the field already; the stop only sets it as the ladder would have set an insert. */
    private fun deliverWritten(current: TakeSession, run: TakeRun, doc: FieldDocument, state: DocState) {
        val end = run.engine.textEnd.coerceAtMost(state.text.length)
        val start = run.engine.textStart.coerceAtMost(end)
        val field = targetField(run)
        val dictated = state.text.substring(start, end)
        val shaped = Documents.finalText(
            dictated, run.textBefore, state.text, FieldPolicy.multiLine(field?.isMultiLine ?: true, field?.inputType ?: 0),
            cfg, run.tapField.style,
        )
        val reshaped = shaped != dictated && doc.replace(start, end, shaped)
        if (reshaped) run.engine.markFieldWrite()
        val body = if (reshaped) shaped else dictated
        run.writtenSpan = Span(start, start + body.length)
        run.placement = PlannedText(field, state.text, body.trim())
        dispatch(current, TakeEvent.EngineFinished(if (body.isBlank()) Delivery.BLANK else Delivery.INSERT))
    }

    private fun deliverThroughLadder(current: TakeSession, run: TakeRun, result: LiveResult) {
        val take = run.take
        val field = targetField(run)
        val target = field?.let { TargetField(it.packageName?.toString(), it.isPassword, it.inputType) }
        val takePkg = take.pkg.takeIf { it != UNKNOWN_PACKAGE }
        val writable = Delivery.of(result.cleaned, target, takePkg) == Delivery.INSERT
        val fieldText = if (field != null && writable) inserter.textOf(field) else null
        val signedOff = Pipeline.withoutSignOff(result.cleaned)
        val multiLine = field?.let { FieldPolicy.multiLine(it.isMultiLine, it.inputType) }
        val body = shape(signedOff, run, casual = fieldText != null && fieldText.isEmpty(), multiLine)
        run.placement = PlannedText(field, fieldText, body)
        dispatch(current, TakeEvent.EngineFinished(Delivery.of(body, target, takePkg)))
    }

    private fun shape(text: String, run: TakeRun, casual: Boolean, multiLine: Boolean?): String {
        val style = run.tapField.style
        val styled = Pipeline.styled(text, if (casual) style else style.copy(casual = false), cfg)
        val fitted = if (multiLine == null) styled else Pipeline.forField(styled, multiLine)
        return if (style.keepEnd) fitted else Pipeline.trimMessageEnd(fitted)
    }

    private fun insert(current: TakeSession, run: TakeRun, trigger: String) {
        if (run.fieldDoc != null && !run.detached) {
            logWritten(current, run, trigger)
            return
        }
        val take = run.take
        val placement = checkNotNull(run.placement)
        val field = checkNotNull(placement.field)
        val fieldText = checkNotNull(placement.fieldText)
        val caret = inserter.readCaret(field)
        val caretBefore = if (caret.known) caret.end else field.textSelectionEnd
        val body = Pipeline.continuing(placement.body, fieldText, caretBefore)
        val written = Pipeline.takeOpener(fieldText, caretBefore) + body
        val outcome = inserter.insert(field, written)
        if (outcome.copied) notice = BarState.Ended(BarNotice.COPIED_UNCONFIRMED)
        run.sampler.stop()
        val caretAfter = inserter.readCaret(field)
        stampTextTiming(current, run, writingNow = true)
        log.inserted(current, run, trigger, body, outcome, caretBefore, caretAfter.end)
        track(take, field, if (outcome.readback == "landed") written else null, caretAfter.end.takeIf { caretAfter.known })
    }

    private fun logWritten(current: TakeSession, run: TakeRun, trigger: String) {
        val take = run.take
        val placement = checkNotNull(run.placement)
        run.sampler.stop()
        stampTextTiming(current, run, writingNow = false)
        log.written(current, run, trigger, placement.body)
        val field = placement.field ?: return
        val caret = run.fieldDoc?.read()
        track(take, field, placement.body, caret?.selectionEnd, run.writtenSpan, caret?.text)
    }

    /**
     * The field the take was for is gone or belongs to another app, so the text has nowhere to go:
     * it is put on the clipboard and the user is told, instead of losing what they dictated.
     */
    private fun copyUnplaced(current: TakeSession, run: TakeRun, reason: DiscardReason, trigger: String) {
        val clip = checkNotNull(run.placement).body.trim()
        val copied = try {
            service.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("dictation", clip))
            true
        } catch (e: Exception) {
            Log.e(tag, "could not copy the dictation to the clipboard", e)
            false
        }
        notice = BarState.Ended(BarNotice.unplaced(reason, copied))
        stampTextTiming(current, run, writingNow = false)
        log.unplaced(current, run, reason, trigger, clip, copied)
    }

    private fun logDiscard(current: TakeSession, run: TakeRun, reason: DiscardReason, trigger: String?) {
        run.engine.dropProvisional()
        stampTextTiming(current, run, writingNow = false)
        if (reason == DiscardReason.ERROR && notice == null) {
            notice = BarState.Ended(if (run.engine.firstWriteMs == null) BarNotice.NOTHING_WRITTEN else BarNotice.CUT_SHORT)
        }
        log.discarded(current, run, reason, trigger)
    }

    private fun stampTextTiming(current: TakeSession, run: TakeRun, writingNow: Boolean) {
        val first = run.engine.firstWriteMs?.let { it - current.take.startedAtMs }
            ?: if (writingNow) SystemClock.elapsedRealtime() - current.take.startedAtMs else null
        current.noteTextTiming(run.engine.provisionalWrites, first)
    }

    private fun track(take: Take, field: AccessibilityNodeInfo, landed: String?, caretAfter: Int?, span: Span? = null, text: String? = null) {
        // The node can still hold the text from before the last write, so what the input connection read is preferred.
        val current = text ?: inserter.textOf(field)
        val existing = tracker
        if (existing != null && existing.takeId == take.id) existing.accept(current)
        else tracker = FieldTracker(take.id, service, inserter, field, current, landed, caretAfter, span) { trackingEnded(take.id, it) }
    }

    private fun trackingEnded(takeId: String, edited: TrackedEdit) {
        tracker = null
        log.edited(takeId, edited)
        if (edited.corrected && File(takesDir, "$takeId.pcm").exists()) File(takesDir, "$takeId.corrected").createNewFile()
    }

    private fun release(current: TakeSession, run: TakeRun) {
        run.models.onCleanerLoaded = null
        Log.i(tag, "take end state=${run.take.state} reason=${run.take.discardReason?.logName}")
        run.sampler.stop()
        bubble.hide()
        runs.remove(current)
        media.resume()
        RecordingService.stop(service)
    }

    /** The preview and the models are let go once no job is using them. */
    private fun settleAndPark(run: TakeRun) {
        run.executor.shutdown()
        run.driver.abandon {
            thread(name = "take-end") {
                run.preview.stop()
                handler.post { park(run.models) }
            }
        }
    }

    private fun targetField(run: TakeRun): AccessibilityNodeInfo? = service.focusedField() ?: run.field?.takeIf { it.refresh() }

    /** Redraws the bubble from the engine's and the preview thread's latest text, at most every [BUBBLE_MS]. */
    private fun scheduleBubble() {
        handler.post { open?.let { runs[it] }?.let(::postProvisional) }
        if (!bubbleQueued.compareAndSet(false, true)) return
        handler.postDelayed({
            bubbleQueued.set(false)
            open?.let { runs[it] }?.let { bubble.update(it.bubbleText.text()) }
        }, BUBBLE_MS)
    }

    /** The preview words no decode has covered. A field take writes them; the post keeps that on the main thread. */
    private fun postProvisional(run: TakeRun) {
        if (run.fieldDoc == null || run.detached) return
        run.engine.setProvisional(run.bubbleText.text().preview)
    }

    fun onTrimMemory(level: Int) {
        open?.let { runs[it] }?.cost?.noteTrim(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) releaseParkedNow()
    }

    /** Keeps a finished take's models for [WARM_MS] so a take that follows starts without loading them. */
    private fun park(models: Models) {
        if (shutDown || open != null || parked != null || !models.reusable) {
            closeInBackground(models)
            return
        }
        parked = models
        handler.postDelayed(releaseParked, WARM_MS)
    }

    private fun releaseParkedNow() {
        handler.removeCallbacks(releaseParked)
        parked?.let(::closeInBackground)
        parked = null
    }

    /** Closing joins the loader threads, so it must not run on the main thread. */
    private fun closeInBackground(models: Models) {
        thread(name = "models-close") { models.close() }
    }

    fun logProcessExits() = ExitReasons.record(service, lines, logFile)

    fun pruneLog() {
        thread(name = "log-prune") { lines.prune(Instant.now()) }
    }

    fun shutdown() {
        shutDown = true
        releaseParkedNow()
        open?.let { dispatch(it, TakeEvent.Error) }
        tracker?.end()
    }

    private fun pruneTakeAudio(recording: String) {
        val files = takesDir.listFiles()?.filter { it.isFile } ?: return
        val drop = TakeAudio.toDelete(files.map { TakeAudioFile(it.name, it.length(), it.lastModified()) }, inProgress = recording).toSet()
        for (file in files) if (file.name in drop) file.delete()
    }

    companion object {
        private const val UNKNOWN_PACKAGE = "unknown"
        private const val BUBBLE_MS = 100L
        private const val IN_THE_WAY_MS = 400L
        private const val OFFER_SKIP_MS = 1_000L
        private const val WARM_MS = 30_000L
    }
}
