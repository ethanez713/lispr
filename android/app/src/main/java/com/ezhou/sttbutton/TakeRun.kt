package com.ezhou.sttbutton

import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.ExecutorService

/** The field a take was started in, as the style rules read it. */
internal class TapField(
    val category: Category, val style: Style, val source: StyleSource,
    val inputType: Int?, val multiLine: Boolean?, val hint: String?, val viewId: String?,
)

/** Where a finished take's text goes, as the field stood when the engine finished. */
internal class PlannedText(val field: AccessibilityNodeInfo?, val fieldText: String?, val body: String)

/** What one take holds from its tap to its release. */
internal class TakeRun(
    val take: Take, val tapField: TapField, val models: Models, val engine: TakeEngine, val driver: TakeDriver,
    val recorder: Capture, val cost: TakeCost, val sampler: CostSampler, val previewText: PreviewText,
    val preview: PreviewRecognizer, val level: AudioLevel, val executor: ExecutorService,
    /** The field the take was started in. Text goes to the focused field, or to this one when nothing is. */
    val field: AccessibilityNodeInfo?,
    /** The document of a take written into its field, or null for one inserted at the stop. */
    val fieldDoc: FieldDocument?,
    /** The editor the take was begun in, how completely it could be read, and its text at the tap. */
    val fieldId: FieldId, val fieldRead: String, val textBefore: String,
) {
    var result: LiveResult? = null
    var placement: PlannedText? = null
    var stoppedAtMs = 0L

    /** Where the dictation sits in the field after the stop. */
    var writtenSpan: Span? = null

    /** The field went away mid-take, so the rest of the take collected in memory. */
    var detached = false
}
