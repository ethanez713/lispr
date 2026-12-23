package com.ezhou.sttbutton

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TakeDriverTest {
    /** Runs posted tasks when told to, in order. Delayed tasks are kept apart. */
    private class QueuedPoster : Poster {
        val tasks = ArrayDeque<Runnable>()
        val delayed = mutableListOf<Runnable>()
        override val isCurrent = true
        override fun post(task: Runnable) { tasks += task }
        override fun postDelayed(task: Runnable, delayMs: Long) { delayed += task }
        override fun remove(task: Runnable) { delayed -= task }
        override fun nowMs() = 0L

        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }

    private val cfg = Fixtures.config
    private val poster = QueuedPoster()
    private val work = ArrayDeque<Runnable>()
    private val results = mutableListOf<LiveResult>()
    private val errors = mutableListOf<Throwable>()
    private var hears: () -> String = { "one two three four five six." }

    private val slicer = Slicer.fromConfig(cfg)
    private val engine = TakeEngine(
        BufferDocument(), slicer,
        object : Recognizer { override fun recognize(request: RecognizeRequest) = Recognized(hears(), null) },
        object : Cleaner {
            override fun countTokens(text: String) = Pipeline.wordCount(text)
            override fun clean(request: CleanRequest) = CleanResult(request.target.uppercase(), 1)
            override fun cancel() = Unit
        },
        WholePolicy(cfg), cfg,
    )
    private val driver = TakeDriver(engine, { work += it }, { results += it }, { errors += it }, main = poster)

    private fun speak() {
        slicer.feed(Fixtures.signal(JSONArray("""[["silence",0.3],["noise",3.0,8000],["silence",3.0]]""")))
    }

    private fun runToTheEnd() {
        poster.runAll()
        while (work.isNotEmpty()) {
            work.removeFirst().run()
            poster.runAll()
        }
    }

    @Test
    fun given_a_stop_when_its_jobs_have_run_then_the_result_arrives_once_and_the_tick_ends() {
        driver.start()
        speak()

        driver.stop()
        runToTheEnd()

        assertEquals(1, results.size)
        assertTrue(results.single().raw.startsWith("one two three"))
        assertTrue(poster.delayed.isEmpty())
    }

    @Test
    fun given_a_resume_before_the_queued_stop_has_run_when_the_queue_runs_then_the_take_is_still_open() {
        driver.start()
        speak()

        driver.stop()
        driver.resume()
        runToTheEnd()

        assertFalse(engine.stopping)
        assertTrue(results.isEmpty())
        driver.stop()
        runToTheEnd()
        assertEquals(1, results.size)
    }

    @Test
    fun given_a_take_abandoned_mid_job_when_the_job_returns_then_it_settles_once_and_reports_nothing() {
        var settled = 0
        driver.start()
        speak()
        poster.runAll()
        assertEquals(1, work.size)

        driver.abandon { settled++ }
        assertEquals(0, settled)
        runToTheEnd()

        assertEquals(1, settled)
        assertTrue(results.isEmpty())
    }

    @Test
    fun given_a_job_that_throws_when_it_returns_then_the_error_is_reported_once_and_no_result_follows() {
        hears = { error("no model") }
        driver.start()
        speak()

        driver.stop()
        runToTheEnd()

        assertEquals(listOf("no model"), errors.map { it.message })
        assertTrue(results.isEmpty())
    }
}
