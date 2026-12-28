package com.ezhou.sttbutton

import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors

/**
 * Every take in the edit log, kept in memory and brought up to date by reading only what the log has gained, so
 * opening the app costs the same however long the log is. [read] blocks; [refresh] does it on a thread.
 */
class TakeHistory(private val file: File) {
    class Snapshot(val takes: List<RecentTake>, val fields: List<SeenField>, val logBytes: Long)

    private val inFileOrder = ArrayList<RecentTake>()
    private val seenFields = LinkedHashMap<Pair<String, String?>, SeenField>()
    private var readTo = 0L
    private var head = ""

    /** The latest snapshot, or null before the first read. */
    @Volatile var latest: Snapshot? = null
        private set

    @Synchronized
    @Throws(IOException::class)
    fun read(): Snapshot {
        val length = if (file.isFile) file.length() else 0L
        latest?.takeIf { it.logBytes == length && readTo == length }?.let { return it }
        // The service drops the oldest lines of a full log, which moves everything after them.
        val firstLine = if (length > 0) file.bufferedReader().use { it.readLine().orEmpty() } else ""
        if (length < readTo || firstLine != head) {
            inFileOrder.clear()
            seenFields.clear()
            readTo = 0
        }
        head = firstLine
        if (length > readTo) readNew(length)
        return Snapshot(RecentTakes.newestFirst(inFileOrder), seenFields.values.toList(), length).also { latest = it }
    }

    private fun readNew(length: Long) {
        file.inputStream().use { from ->
            from.channel.position(readTo)
            UpTo(length - readTo, from).bufferedReader().forEachLine { line ->
                RecentTakes.parse(line)?.let(inFileOrder::add)
                SeenFields.parse(line)?.let { SeenFields.note(it, seenFields) }
            }
        }
        readTo = length
    }

    /** Ends after [left] bytes: the service can add a line while the log is read, and that one belongs to the next read. */
    private class UpTo(private var left: Long, from: InputStream) : FilterInputStream(from) {
        override fun read(): Int = if (left <= 0) -1 else super.read().also { if (it >= 0) left-- }

        override fun read(into: ByteArray, at: Int, length: Int): Int {
            if (left <= 0) return -1
            return super.read(into, at, minOf(length.toLong(), left).toInt()).also { if (it > 0) left -= it }
        }
    }

    /** [onRead] gets the snapshot, or null when the log could not be read, on the thread that read it. */
    fun refresh(onRead: (Snapshot?) -> Unit) {
        reader.execute {
            onRead(try {
                read()
            } catch (_: IOException) {
                null
            })
        }
    }

    companion object {
        private val reader = Executors.newSingleThreadExecutor { Thread(it, "take-history") }
        private var shared: TakeHistory? = null

        /** One for the process, so a rotated or reopened screen starts from what the last one read. */
        fun of(filesDir: File): TakeHistory = synchronized(this) {
            shared ?: TakeHistory(File(filesDir, "logs/edits.jsonl")).also { shared = it }
        }
    }
}
