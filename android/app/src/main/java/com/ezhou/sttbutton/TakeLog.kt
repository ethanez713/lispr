package com.ezhou.sttbutton

import android.os.SystemClock
import org.json.JSONObject
import java.util.Locale

private typealias Fields = Array<Pair<String, Any?>>

/** The edit log's lines about a take (design § Edit log). */
internal class TakeLog(private val log: EditLog) {
    fun started(takeId: String, vararg fields: Pair<String, Any?>) = log.write("start", takeId, *fields)

    fun inserted(session: TakeSession, run: TakeRun, trigger: String, body: String, outcome: Inserter.Outcome, caretBefore: Int, caretAfter: Int) =
        insert(
            session, run, trigger, body, outcome.textBefore,
            "insert_path" to outcome.path, "landed" to outcome.landed, "readback" to outcome.readback,
            "landed_count" to outcome.landedCount, "attempts" to outcome.attempts, "copied" to outcome.copied,
            "sel_before" to caretBefore, "sel_after" to caretAfter,
        )

    /** A take written into its field as it was spoken: nothing was inserted at the stop, so there is no readback. */
    fun written(session: TakeSession, run: TakeRun, trigger: String, body: String) = insert(
        session, run, trigger, body, run.textBefore,
        "insert_path" to "field", "field_read" to run.fieldRead, "readback" to null, "landed_count" to null,
        "attempts" to null, "sel_before" to null, "sel_after" to null,
        "writes" to run.fieldDoc?.writes, "writes_held" to run.driver.heldWrites, "held_max_ms" to run.driver.heldMaxMs,
        "edits_seen" to run.fieldDoc?.outsideEdits,
    )

    private fun insert(session: TakeSession, run: TakeRun, trigger: String, body: String, textBefore: String, vararg path: Pair<String, Any?>) {
        val result = checkNotNull(run.result)
        log.write(
            "insert", run.take.id, "pkg" to run.take.pkg, *fieldFields(run.tapField),
            "raw" to result.raw, "cleaned" to body, "text_before" to textBefore, *path,
            "asr_ms" to result.asrMs, "clean_ms" to result.cleanMs, "asr_backend" to "cpu", "clean_backend" to "cpu",
            "in_tokens" to result.inTokens, "out_tokens" to result.outTokens,
            "clean_mode" to result.cleanMode, "chunks" to result.chunks,
            "idle_cleans" to result.idleCleans, "idle_hits" to result.idleHits, "cue" to result.cue,
            "context_decodes" to result.contextDecodes, "context_fallbacks" to result.contextFallbacks,
            "drifts" to result.drifts, "rejects" to result.rejects,
            "corrections" to result.corrections, "corrections_kept" to result.correctionsKept,
            "asr_ms_after_stop" to result.asrMsAfterStop, "clean_ms_after_stop" to result.cleanMsAfterStop,
            "settle" to result.settle, "settle_ms" to result.settleMs, "settle_windows" to result.settleWindows,
            "stop_to_insert_ms" to SystemClock.elapsedRealtime() - run.stoppedAtMs,
            *endingFields(session, run, trigger, result.audioMs),
        )
    }

    fun unplaced(session: TakeSession, run: TakeRun, reason: DiscardReason, trigger: String, clip: String, copied: Boolean) {
        val result = checkNotNull(run.result)
        log.write(
            "clipboard", run.take.id, "pkg" to run.take.pkg, "reason" to reason.logName, "copied" to copied,
            "raw" to result.raw, "text" to clip, "unwritten_chars" to clip.length.takeIf { run.detached },
            "clean_mode" to result.cleanMode, *endingFields(session, run, trigger, result.audioMs),
        )
    }

    fun discarded(session: TakeSession, run: TakeRun, reason: DiscardReason, trigger: String?) =
        log.write("discard", run.take.id, "reason" to reason.logName, *endingFields(session, run, trigger, run.level.audioMs))

    fun job(takeId: String, record: JobRecord) = log.write(
        "job", takeId, "kind" to record.kind, "moment" to record.moment, "ms" to record.ms,
        "in" to record.input, "out" to record.output, "outcome" to record.outcome,
        "in_tokens" to record.inTokens, "out_tokens" to record.outTokens,
        "from_ms" to record.fromMs, "to_ms" to record.toMs, "context" to record.context,
        "reason" to record.reason, "wait_ms" to record.waitMs, "lag_ms" to record.lagMs,
    )

    fun edited(takeId: String, edit: TrackedEdit) =
        log.write("edit", takeId, "text_after" to edit.text, "span_start" to edit.span?.start, "span_end" to edit.span?.end)

    private fun endingFields(session: TakeSession, run: TakeRun, trigger: String?, audioMs: Long): Fields = arrayOf(
        *session.endingFields(trigger), "clean_policy" to run.engine.policyName,
        "audio_ms" to audioMs, "zero_ms" to run.level.zeroMs, "peak_dbfs" to run.level.peakDbfs,
        *run.cost.lap().toTypedArray(),
    )

    private fun fieldFields(field: TapField): Fields = arrayOf(
        "category" to field.category.name.lowercase(Locale.ROOT),
        "style" to styleJson(field.style),
        "style_source" to field.source.name.lowercase(Locale.ROOT),
        "field_input_type" to field.inputType,
        "field_multi_line" to field.multiLine,
        "field_hint" to field.hint,
        "field_view_id" to field.viewId,
    )

    private fun styleJson(style: Style) = JSONObject()
        .put("styling", style.styling)
        .put("structure", style.structure)
        .put("casual", style.casual)
        .put("lowercase_starts", style.lowercaseStarts)
        .put("keep_end", style.keepEnd)
        .put("clean_short", style.cleanShort)
}
