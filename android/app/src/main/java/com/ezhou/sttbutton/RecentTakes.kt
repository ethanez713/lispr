package com.ezhou.sttbutton

import org.json.JSONException
import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeParseException

/** Where a take's text ended up. */
enum class TakeOutcome {
    INSERTED,

    /** Written, but the field was not seen to hold it, so it is on the clipboard as well. */
    UNCONFIRMED,

    /** On the clipboard only. */
    COPIED,

    /** In neither place: the log has the only copy. */
    LOST,
}

/** One dictation the app can show. [audioMs] and [styling] are null on lines that do not say. */
data class RecentTake(
    val at: Instant,
    val pkg: String,
    val text: String,
    val audioMs: Long? = null,
    val styling: String? = null,
    val outcome: TakeOutcome = TakeOutcome.INSERTED,
    val id: String? = null,
) {
    val words: Int by lazy { Pipeline.wordCount(text) }
    val missedItsField: Boolean get() = outcome == TakeOutcome.COPIED || outcome == TakeOutcome.LOST
}

/** Insert and clipboard lines from the edit log, newest first. A line that is not one of those, or that is incomplete, is skipped. */
object RecentTakes {
    fun fromLines(lines: List<String>): List<RecentTake> = newestFirst(lines.mapNotNull(::parse))

    /** [inFileOrder] settles two takes of the same instant. */
    fun newestFirst(inFileOrder: List<RecentTake>): List<RecentTake> = inFileOrder.asReversed().sortedByDescending { it.at }

    fun parse(line: String): RecentTake? {
        // Most of the log is model jobs, and parsing those as JSON is most of the cost of reading it.
        if (TAKE_EVENTS.none { it in line }) return null
        val obj = try {
            JSONObject(line)
        } catch (_: JSONException) {
            return null
        }
        val event = obj.optString("event")
        val text = when (event) {
            "insert" -> string(obj, "cleaned")
            "clipboard" -> string(obj, "text")
            else -> null
        } ?: return null
        val at = try {
            Instant.parse(string(obj, "ts") ?: return null)
        } catch (_: DateTimeParseException) {
            return null
        }
        val copied = obj.opt("copied") as? Boolean
        val outcome = when {
            event == "insert" -> if (copied == true) TakeOutcome.UNCONFIRMED else TakeOutcome.INSERTED
            copied == false -> TakeOutcome.LOST
            else -> TakeOutcome.COPIED
        }
        return RecentTake(
            at, string(obj, "pkg") ?: return null, text, (obj.opt("audio_ms") as? Number)?.toLong(),
            (obj.opt("style") as? JSONObject)?.let { string(it, "styling") }, outcome, string(obj, "id"),
        )
    }

    private fun string(obj: JSONObject, key: String): String? = obj.opt(key) as? String

    private val TAKE_EVENTS = listOf("\"insert\"", "\"clipboard\"")
}
