package com.ezhou.sttbutton

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.Instant

/** Append-only JSONL of the design's § Edit log; pull it with `adb exec-out run-as ... cat files/logs/edits.jsonl`. */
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
}
