package com.ezhou.sttbutton

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The dictation service with files/sample/take.pcm, 16 kHz mono PCM16, played into it in place of the microphone. */
class SampleDictationService : DictationService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        running = this
    }

    override fun onDestroy() {
        running = null
        super.onDestroy()
    }

    override fun capture(file: File, onFailure: (Throwable) -> Unit, sink: (ShortArray, Int) -> Unit): Capture =
        FileCapture(File(filesDir, "sample/take.pcm"), file, onFailure, sink)

    companion object {
        var running: SampleDictationService? = null
            private set

        /** How the next captures go wrong, or null for ones that work. */
        @Volatile var fault: Fault? = null
    }
}

enum class Fault { NO_START, LOST_AFTER_4_S }

/** Plays [source] at the speed it was spoken, then silence until it is stopped. */
private class FileCapture(
    private val source: File,
    private val file: File,
    private val onFailure: (Throwable) -> Unit,
    private val sink: (ShortArray, Int) -> Unit,
) : Capture {
    private var thread: Thread? = null
    @Volatile private var running = false

    override fun start() {
        if (SampleDictationService.fault == Fault.NO_START) throw IOException("sample fault")
        file.parentFile?.mkdirs()
        val spoken = ByteBuffer.wrap(source.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        running = true
        thread = Thread {
            try {
                FileOutputStream(file, true).use { out -> play(spoken, out) }
            } catch (e: IOException) {
                onFailure(e)
            }
        }.apply { name = "sample-recorder"; start() }
    }

    private fun play(spoken: java.nio.ShortBuffer, out: FileOutputStream) {
        val startedMs = System.currentTimeMillis()
        var pieces = 0
        while (running) {
            val piece = ShortArray(Recorder.RATE / 10)
            spoken.get(piece, 0, minOf(piece.size, spoken.remaining()))
            pieces++
            Thread.sleep((startedMs + pieces * 100L - System.currentTimeMillis()).coerceAtLeast(0))
            out.write(ByteBuffer.allocate(piece.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { asShortBuffer().put(piece) }.array())
            sink(piece, piece.size)
            if (pieces == 40 && SampleDictationService.fault == Fault.LOST_AFTER_4_S) throw IOException("sample fault")
        }
    }

    override fun stop() {
        running = false
        thread?.join()
        thread = null
    }
}
