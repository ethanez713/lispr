package com.ezhou.sttbutton

import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeParseException

/** JSONL of the design's § Edit log; pull it with `adb exec-out run-as ... cat files/logs/edits.jsonl`. */
class EditLog(private val file: File, private val onFailure: (IOException) -> Unit = {}) {
    init {
        file.parentFile?.mkdirs()
    }

    fun write(event: String, id: String, vararg fields: Pair<String, Any?>, tsMs: Long? = null) = synchronized(this) {
        val ts = if (tsMs == null) Instant.now() else Instant.ofEpochMilli(tsMs)
        val line = JSONObject().put("event", event).put("ts", ts.toString())
        if (id.isNotEmpty()) line.put("id", id)
        for ((key, value) in fields) line.put(key, value ?: JSONObject.NULL)
        // A full disk costs the line, not the take it describes.
        try {
            file.appendText(line.toString() + "\n")
        } catch (e: IOException) {
            onFailure(e)
        }
    }

    /**
     * Drops the oldest lines so that [keepBytes] or [keepFor] of log stays, whichever is more. It waits
     * until the log is a tenth over, so that a full log is not rewritten at every start of the service.
     */
    fun prune(now: Instant, keepBytes: Long = KEEP_BYTES, keepFor: Duration = KEEP_FOR): Unit = synchronized(this) {
        val excess = file.length() - keepBytes
        if (excess <= keepBytes / 10) return
        try {
            val cut = file.bufferedReader(Charsets.ISO_8859_1).use { cutAt(it, excess, now.minus(keepFor)) }
            if (cut > 0) dropFirst(cut)
        } catch (e: IOException) {
            onFailure(e)
        }
    }

    /** The length of the leading whole lines that fit in [excess] and were all written before [keepSince]. */
    private fun cutAt(oneCharPerByte: BufferedReader, excess: Long, keepSince: Instant): Long {
        var cut = 0L
        while (true) {
            val line = oneCharPerByte.readLine() ?: return cut
            val next = cut + line.length + 1
            if (next > excess || writtenAt(line)?.isBefore(keepSince) == false) return cut
            cut = next
        }
    }

    private fun writtenAt(line: String): Instant? = try {
        TIMESTAMP.find(line)?.let { Instant.parse(it.groupValues[1]) }
    } catch (_: DateTimeParseException) {
        null
    }

    private fun dropFirst(bytes: Long) {
        val kept = File(file.path + ".part")
        file.inputStream().use { from ->
            from.channel.position(bytes)
            kept.outputStream().use { from.copyTo(it) }
        }
        if (!kept.renameTo(file)) throw IOException("could not replace ${file.name}")
    }

    companion object {
        private const val KEEP_BYTES = 100_000_000L
        private val KEEP_FOR = Duration.ofDays(90)
        private val TIMESTAMP = Regex("\"ts\":\"([^\"]+)\"")

        /** What the app's screens and the exit check read, so neither slows down as the log grows. */
        private const val RECENT_BYTES = 8_000_000L

        fun recentLines(file: File, maxBytes: Long = RECENT_BYTES): List<String> {
            if (!file.isFile) return emptyList()
            val skipped = file.length() - maxBytes
            return file.inputStream().use { from ->
                if (skipped > 0) from.channel.position(skipped)
                from.bufferedReader().readLines().drop(if (skipped > 0) 1 else 0)
            }
        }
    }
}
