package com.ezhou.sttbutton

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** The thread a [TakeDriver] runs its engine on. */
interface Poster {
    val isCurrent: Boolean
    fun post(task: Runnable)
    fun postDelayed(task: Runnable, delayMs: Long)
    fun remove(task: Runnable)
    fun nowMs(): Long
}

class MainPoster : Poster {
    private val handler = Handler(Looper.getMainLooper())
    override val isCurrent get() = Looper.myLooper() == handler.looper
    override fun post(task: Runnable) { handler.post(task) }
    override fun postDelayed(task: Runnable, delayMs: Long) { handler.postDelayed(task, delayMs) }
    override fun remove(task: Runnable) = handler.removeCallbacks(task)
    override fun nowMs() = SystemClock.uptimeMillis()
}

/**
 * Runs a [TakeEngine] on the main thread: asks it for a job, hands [Job.run] to [worker], applies the
 * result and asks again. Woken by slices landing, a tick while the take is open (pauses, the silence
 * stop and a provisional preview the engine has not written yet; [onTick] runs on it), a document edit
 * and [stop]; [onDone] gets the result once the engine has nothing left after the stop. A result that
 * would write while the engine says writes are held waits for a later tick; the stop does not wait.
 */
class TakeDriver(
    private val engine: TakeEngine,
    private val worker: (Runnable) -> Unit,
    private val onDone: (LiveResult) -> Unit,
    private val onError: (Throwable) -> Unit,
    private val onTick: () -> Unit = {},
    private val tickMs: Long = TICK_MS,
    private val main: Poster = MainPoster(),
) {
    private val queued = AtomicBoolean(false)
    private val stopRequest = AtomicInteger(0)
    @Volatile private var running = false
    private var ended = false
    private var parked = false
    private var settled: (() -> Unit)? = null
    private var waiting: Pair<Job, Result<JobResult>>? = null
    private var heldSince = 0L
    private var writesHeldNoted: Boolean? = null

    /** Main thread, when [TakeEngine.writesHeld] changes. */
    var onWritesHeld: ((Boolean) -> Unit)? = null

    /** Results that waited for the user's typing, and the longest wait. */
    var heldWrites = 0
        private set
    var heldMaxMs = 0L
        private set
    private val tick = object : Runnable {
        override fun run() {
            if (ended) return
            onTick()
            engine.flushProvisional()
            noteWritesHeld()
            pump()
            main.postDelayed(this, tickMs)
        }
    }

    /** Any thread. */
    fun start() {
        engine.onWoken = ::wake
        main.postDelayed(tick, tickMs)
        wake()
    }

    /** Any thread. */
    fun wake() {
        if (queued.compareAndSet(false, true)) main.post {
            queued.set(false)
            pump()
        }
    }

    /** Any thread but the main one: returns once no job is in flight and the engine has asked for none since. */
    fun settle() {
        while (true) {
            while (running) Thread.sleep(SETTLE_POLL_MS)
            val ran = java.util.concurrent.CountDownLatch(1)
            main.post {
                pump()
                ran.countDown()
            }
            ran.await()
            if (!running) return
        }
    }

    /** Any thread: the take stops, what is left is recognized and cleaned, and [onDone] follows. A [resume] before the stop has run calls it off. */
    fun stop() {
        val request = stopRequest.incrementAndGet()
        main.post {
            if (ended || request != stopRequest.get()) return@post
            engine.markStop()
            engine.stop()
            pump()
        }
    }

    /** Any thread. Undoes [stop] so the open take keeps going; a clean already in flight is dropped when it returns. */
    fun resume() {
        stopRequest.incrementAndGet()
        if (main.isCurrent) applyResume() else main.post(::applyResume)
    }

    /** Nothing more is asked of the engine; [onSettled] runs on the main thread once no job is in flight. */
    fun abandon(onSettled: () -> Unit) {
        if (main.isCurrent) park(onSettled) else main.post { park(onSettled) }
    }

    private fun park(onSettled: () -> Unit) {
        if (parked) return
        parked = true
        ended = true
        main.remove(tick)
        if (running) settled = onSettled else onSettled()
    }

    private fun applyResume() {
        if (ended) return
        engine.resume()
        pump()
    }

    private fun noteWritesHeld() {
        val held = engine.writesHeld()
        if (held == writesHeldNoted) return
        writesHeldNoted = held
        onWritesHeld?.invoke(held)
    }

    private fun pump() {
        if (ended || running) return
        try {
            engine.flushProvisional()
            noteWritesHeld()
            waiting?.let { (job, outcome) ->
                if (engine.writesHeld()) {
                    if (heldSince == 0L) heldSince = main.nowMs()
                    return
                }
                if (heldSince != 0L) {
                    heldWrites++
                    heldMaxMs = maxOf(heldMaxMs, main.nowMs() - heldSince)
                    heldSince = 0L
                }
                waiting = null
                engine.complete(job, outcome.getOrThrow())
                if (ended) return
            }
            val job = engine.next()
            // Planning reads the field, which can show that the message was sent and end the take.
            if (ended) return
            if (job == null) {
                if (engine.stopping) finishNow()
                return
            }
            running = true
            worker(Runnable {
                val outcome = runCatching { job.run() }
                main.post { jobDone(job, outcome) }
            })
        } catch (e: Throwable) {
            fail(e)
        }
    }

    private fun jobDone(job: Job, outcome: Result<JobResult>) {
        running = false
        if (ended) {
            settled?.invoke()
            settled = null
            return
        }
        waiting = job to outcome
        pump()
    }

    private fun finishNow() {
        if (ended) return
        ended = true
        main.remove(tick)
        onDone(engine.result())
    }

    private fun fail(e: Throwable) {
        ended = true
        main.remove(tick)
        onError(e)
    }

    private companion object {
        const val TICK_MS = 100L
        const val SETTLE_POLL_MS = 2L
    }
}
