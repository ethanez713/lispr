package com.ezhou.sttbutton

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TakeSessionTest {
    private var now = 0L
    private val capMs = 300_000L

    private fun session() = TakeSession(Take("t", "app", 0), capMs) { now }

    private fun TakeSession.open(): List<TakeEffect> {
        val effects = mutableListOf<TakeEffect>()
        effects += on(TakeEvent.Tap(micGranted = true))
        effects += on(TakeEvent.RecorderStarted)
        return effects
    }

    private fun List<TakeEffect>.count(type: Class<out TakeEffect>) = count { type.isInstance(it) }

    private fun List<TakeEffect>.of(type: Class<out TakeEffect>) = filter { type.isInstance(it) }

    private fun TakeSession.stopByKeepingTheButtonHidden(): List<TakeEffect> {
        val hidden = on(TakeEvent.ButtonShown(false))
        now += TakeSession.HIDDEN_GRACE_MS
        return hidden + on(TakeEvent.ButtonShown(false))
    }

    @Test
    fun given_a_tap_stop_result_when_run_then_the_effects_come_in_order_and_the_text_is_inserted_once() {
        val s = session()
        val opening = s.open()
        assertEquals(
            listOf(TakeEffect.StartTake, TakeEffect.ShowBubble),
            opening.filter { it === TakeEffect.StartTake || it === TakeEffect.ShowBubble },
        )
        assertEquals(ButtonMode.RECORDING, s.buttonMode)
        assertTrue(opening.contains(TakeEffect.Schedule(capMs, TakeEvent.Cap(0))))

        val stopping = s.on(TakeEvent.Tap(true))
        assertEquals(
            listOf(TakeEffect.StopRecorder, TakeEffect.StopEngine),
            stopping.filter { it === TakeEffect.StopRecorder || it === TakeEffect.StopEngine },
        )
        assertEquals(ButtonMode.CLEANING, s.buttonMode)
        assertTrue(stopping.contains(TakeEffect.SetButton(ButtonMode.CLEANING)))

        val ending = s.on(TakeEvent.EngineFinished(Delivery.INSERT))
        assertEquals(listOf(TakeEffect.Insert("stop"), TakeEffect.Release), ending.take(2))
        assertEquals(TakeEffect.ParkModels, ending.last())
        assertTrue(s.finished)
        assertEquals(TakeState.INSERTED, s.take.state)
        assertEquals(ButtonMode.IDLE, s.buttonMode)
        assertEquals("done", s.cleanup)
    }

    @Test
    fun given_each_stop_trigger_when_it_arrives_then_the_take_stops_once_and_the_ending_line_names_it() {
        val triggers = listOf(
            TakeEvent.Cap(0) to "cap", TakeEvent.Silence to "silence", TakeEvent.MicFailed to "mic",
            TakeEvent.PackageChanged to "package", TakeEvent.Tap(true) to "stop",
        )
        for ((event, name) in triggers) {
            val s = session()
            s.open()
            val stop = s.on(event)
            assertEquals(name, 1, stop.count(TakeEffect.StopRecorder::class.java))
            assertEquals(name, 1, stop.count(TakeEffect.StopEngine::class.java))
            assertEquals(name, s.stopTrigger)
            assertTrue(name, s.on(TakeEvent.Cap(0)).isEmpty())
            assertEquals(listOf(TakeEffect.Insert(name)), s.on(TakeEvent.EngineFinished(Delivery.INSERT)).of(TakeEffect.Insert::class.java))
        }
    }

    @Test
    fun given_a_keyboard_stop_trigger_when_it_arrives_then_the_bubble_is_hidden_with_it() {
        val s = session()
        s.open()

        val effects = s.stopByKeepingTheButtonHidden()

        assertEquals("keyboard", s.stopTrigger)
        assertTrue(effects.contains(TakeEffect.HideBubble))
    }

    @Test
    fun given_the_field_going_away_when_the_take_is_open_then_it_stops_with_the_field_trigger_and_a_second_event_does_nothing() {
        val s = session()
        s.open()

        val effects = s.on(TakeEvent.FieldGone)

        assertEquals("field", s.stopTrigger)
        assertEquals(ButtonMode.CLEANING, s.buttonMode)
        assertTrue(effects.contains(TakeEffect.StopRecorder))
        assertTrue(effects.contains(TakeEffect.StopEngine))
        assertEquals(listOf("field"), s.triggers)
    }

    @Test
    fun given_the_field_sent_while_recording_or_cleaning_when_it_arrives_then_the_take_is_discarded_without_a_stop_and_a_clean() {
        val recording = session()
        recording.open()
        val whileRecording = recording.on(TakeEvent.FieldSent)

        val cleaning = session()
        cleaning.open()
        cleaning.on(TakeEvent.Tap(true))
        val whileCleaning = cleaning.on(TakeEvent.FieldSent)

        for ((s, effects) in listOf(recording to whileRecording, cleaning to whileCleaning)) {
            assertTrue(s.finished)
            assertTrue(effects.contains(TakeEffect.LogDiscard(DiscardReason.SENT, null)))
            assertTrue(effects.contains(TakeEffect.CancelCleaner))
            assertTrue(effects.contains(TakeEffect.ParkModels))
            assertFalse(effects.contains(TakeEffect.StopEngine))
        }
    }

    @Test
    fun given_a_take_already_inserted_when_the_field_sent_arrives_then_nothing_happens() {
        val s = session()
        s.open()
        s.on(TakeEvent.Tap(true))
        s.on(TakeEvent.EngineFinished(Delivery.INSERT))

        assertEquals(emptyList<TakeEffect>(), s.on(TakeEvent.FieldSent))
    }

    @Test
    fun given_a_mic_failure_when_it_stops_the_take_then_the_button_flashes() {
        val s = session()
        s.open()

        val effects = s.on(TakeEvent.MicFailed)

        assertTrue(effects.contains(TakeEffect.SetButton(ButtonMode.FAILED)))
        assertTrue(effects.contains(TakeEffect.Schedule(TakeSession.FAILED_HOLD_MS, TakeEvent.FlashEnded)))
        assertEquals(ButtonMode.FAILED, s.buttonMode)
        assertEquals(listOf(TakeEffect.SetButton(ButtonMode.CLEANING)), s.on(TakeEvent.FlashEnded))
    }

    @Test
    fun given_a_scheduled_event_after_its_state_has_passed_when_it_arrives_then_nothing_happens() {
        val s = session()
        s.open()
        s.on(TakeEvent.Tap(true))
        s.on(TakeEvent.EngineFinished(Delivery.INSERT))

        for (late in listOf(TakeEvent.Cap(0), TakeEvent.HiddenCheckDue(1), TakeEvent.Silence,
            TakeEvent.EngineFinished(Delivery.INSERT), TakeEvent.Error, TakeEvent.LanguageLeft)) {
            assertEquals(late.toString(), emptyList<TakeEffect>(), s.on(late))
        }
    }

    @Test
    fun given_a_tap_while_cleaning_when_the_stop_was_not_the_cap_then_the_recorder_restarts_on_the_same_take() {
        val s = session()
        s.open()
        s.on(TakeEvent.Tap(true))
        assertEquals(ButtonMode.CLEANING, s.buttonMode)

        val resuming = s.on(TakeEvent.Tap(true))

        assertEquals(ButtonMode.RECORDING, s.buttonMode)
        assertEquals(TakeState.OPEN, s.take.state)
        assertEquals(
            listOf(TakeEffect.ResumeEngine, TakeEffect.StartRecorder),
            resuming.filter { it === TakeEffect.ResumeEngine || it === TakeEffect.StartRecorder },
        )
        assertEquals(1, s.resumes)
        s.on(TakeEvent.Silence)
        s.on(TakeEvent.EngineFinished(Delivery.INSERT))
        assertEquals(ButtonMode.IDLE, s.buttonMode)
        val fields = s.endingFields(s.stopTrigger).toMap()
        assertEquals("silence", fields["trigger"])
        assertEquals(1, fields["resumes"])
        assertEquals("done", fields["cleanup"])
        val named = fields["triggers"] as org.json.JSONArray
        assertEquals(listOf("stop", "silence"), List(named.length()) { named.getString(it) })
    }

    @Test
    fun given_a_cap_stop_when_tapped_while_cleaning_then_the_tap_is_ignored() {
        val s = session()
        s.open()
        s.on(TakeEvent.Cap(0))
        assertEquals(ButtonMode.CLEANING, s.buttonMode)

        assertEquals(emptyList<TakeEffect>(), s.on(TakeEvent.Tap(true)))

        assertEquals(TakeState.STOPPING, s.take.state)
        assertEquals(0, s.resumes)
        assertEquals(listOf("cap"), s.triggers)
    }

    @Test
    fun given_a_resumed_take_when_its_recorded_time_reaches_the_cap_then_it_stops_and_the_first_cap_does_nothing() {
        val s = session()
        s.open()
        now = 100_000
        s.on(TakeEvent.Tap(true))
        now = 299_000
        val resuming = s.on(TakeEvent.Tap(true))

        assertTrue(resuming.contains(TakeEffect.Schedule(capMs - 100_000, TakeEvent.Cap(1))))
        now = capMs
        assertEquals(emptyList<TakeEffect>(), s.on(TakeEvent.Cap(0)))
        assertEquals(ButtonMode.RECORDING, s.buttonMode)
        now = 299_000 + capMs - 100_000
        s.on(TakeEvent.Cap(1))
        assertEquals("cap", s.stopTrigger)
    }

    @Test
    fun given_a_keyboard_stop_when_tapped_while_cleaning_then_the_bubble_returns_with_the_recording() {
        val s = session()
        s.open()
        val stopping = s.stopByKeepingTheButtonHidden()
        assertTrue(stopping.contains(TakeEffect.HideBubble))

        val resuming = s.on(TakeEvent.Tap(true))

        assertTrue(resuming.contains(TakeEffect.ShowBubble))
        assertEquals(ButtonMode.RECORDING, s.buttonMode)
    }

    @Test
    fun given_the_field_leaving_while_cleaning_when_the_engine_finishes_then_the_take_ends_with_cleanup_done() {
        val s = session()
        s.open()
        s.on(TakeEvent.Tap(true))
        s.on(TakeEvent.Tap(true))
        s.on(TakeEvent.Silence)

        val effects = s.on(TakeEvent.FieldGone)
        s.on(TakeEvent.EngineFinished(Delivery.NO_FIELD))

        assertEquals(emptyList<TakeEffect>(), effects)
        assertTrue(s.finished)
        val fields = s.endingFields("silence").toMap()
        assertEquals("done", fields["cleanup"])
        assertEquals(1, fields["resumes"])
        val named = fields["triggers"] as org.json.JSONArray
        assertEquals(listOf("stop", "silence"), List(named.length()) { named.getString(it) })
    }

    @Test
    fun given_a_tap_without_the_microphone_when_it_arrives_then_the_button_flashes_and_no_take_starts() {
        val s = session()

        val effects = s.on(TakeEvent.Tap(micGranted = false))

        assertFalse(effects.contains(TakeEffect.StartTake))
        assertTrue(effects.contains(TakeEffect.SetButton(ButtonMode.FAILED)))
        assertFalse(s.finished)
        assertEquals(emptyList<TakeEffect>(), s.on(TakeEvent.Tap(true)))
        s.on(TakeEvent.FlashEnded)
        assertTrue(s.finished)
    }

    @Test
    fun given_the_button_hidden_for_less_than_the_grace_when_it_returns_then_the_take_goes_on() {
        val s = session()
        s.open()

        now = 100
        val hidden = s.on(TakeEvent.ButtonShown(false))
        assertEquals(listOf(TakeEffect.HideBubble, TakeEffect.Schedule(700, TakeEvent.HiddenCheckDue(1))), hidden)
        now = 500
        val shown = s.on(TakeEvent.ButtonShown(true))
        assertEquals(listOf(TakeEffect.ShowBubble), shown)
        assertEquals(emptyList<TakeEffect>(), s.on(TakeEvent.HiddenCheckDue(1)))
        assertEquals(ButtonMode.RECORDING, s.buttonMode)
    }

    @Test
    fun given_the_button_hidden_for_longer_than_the_grace_when_checked_then_the_take_stops_with_keyboard() {
        val s = session()
        s.open()

        now = 100
        s.on(TakeEvent.ButtonShown(false))
        now = 600
        assertEquals(listOf(TakeEffect.Schedule(200, TakeEvent.HiddenCheckDue(2))), s.on(TakeEvent.ButtonShown(false)))
        now = 800
        assertEquals(listOf(TakeEffect.Recheck), s.on(TakeEvent.HiddenCheckDue(2)).also { assertEquals("stop", s.stopTrigger) })
        val stopped = s.on(TakeEvent.ButtonShown(false))

        assertEquals("keyboard", s.stopTrigger)
        assertEquals(1, stopped.count(TakeEffect.StopRecorder::class.java))
        assertEquals(TakeState.STOPPING, s.take.state)
    }

    @Test
    fun given_the_language_leaving_english_when_a_take_is_open_then_it_is_discarded_without_an_insert() {
        val s = session()
        s.open()

        val effects = s.on(TakeEvent.LanguageLeft)

        assertEquals(listOf(TakeEffect.LogDiscard(DiscardReason.LANGUAGE, null)), effects.of(TakeEffect.LogDiscard::class.java))
        assertEquals(1, effects.count(TakeEffect.StopRecorder::class.java))
        assertEquals(0, effects.count(TakeEffect.Insert::class.java))
        assertTrue(s.finished)
        assertEquals(emptyList<TakeEffect>(), s.on(TakeEvent.EngineFinished(Delivery.INSERT)))
    }

    @Test
    fun given_an_error_after_the_stop_when_it_arrives_then_the_take_is_discarded_once() {
        val s = session()
        s.open()
        s.on(TakeEvent.Tap(true))

        val first = s.on(TakeEvent.Error)
        val second = s.on(TakeEvent.Error)

        assertEquals(listOf(TakeEffect.LogDiscard(DiscardReason.ERROR, null)), first.of(TakeEffect.LogDiscard::class.java))
        assertTrue(first.contains(TakeEffect.SetButton(ButtonMode.FAILED)))
        assertEquals(emptyList<TakeEffect>(), second)
    }

    @Test
    fun given_a_result_with_no_words_when_it_arrives_then_the_take_writes_a_discard_with_its_trigger() {
        val s = session()
        s.open()
        s.on(TakeEvent.Silence)

        val effects = s.on(TakeEvent.EngineFinished(Delivery.BLANK))

        assertEquals(listOf(TakeEffect.LogDiscard(DiscardReason.EMPTY, "silence")), effects.of(TakeEffect.LogDiscard::class.java))
        assertEquals(0, effects.count(TakeEffect.Insert::class.java))
    }

    @Test
    fun given_a_result_with_nowhere_to_go_when_it_arrives_then_it_goes_to_the_clipboard() {
        for ((delivery, reason) in listOf(Delivery.NO_FIELD to DiscardReason.NO_FIELD, Delivery.OTHER_PACKAGE to DiscardReason.PACKAGE)) {
            val s = session()
            s.open()
            s.on(TakeEvent.Tap(true))

            val effects = s.on(TakeEvent.EngineFinished(delivery))

            assertEquals(listOf(TakeEffect.CopyUnplaced(reason, "stop")), effects.of(TakeEffect.CopyUnplaced::class.java))
            assertEquals(TakeState.DISCARDED, s.take.state)
        }
    }

    @Test
    fun given_the_recorder_failing_to_start_when_reported_then_the_take_is_discarded_with_an_error() {
        val s = session()
        s.on(TakeEvent.Tap(true))

        val effects = s.on(TakeEvent.RecorderStartFailed)

        assertEquals(listOf(TakeEffect.LogDiscard(DiscardReason.ERROR, null)), effects.of(TakeEffect.LogDiscard::class.java))
        assertTrue(effects.contains(TakeEffect.ParkModels))
    }

    @Test
    fun given_a_field_take_when_it_opens_and_resumes_then_the_bubble_stays_hidden() {
        val s = session()
        s.on(TakeEvent.Tap(true))
        s.on(TakeEvent.FieldTake)

        val opening = s.on(TakeEvent.RecorderStarted)
        assertFalse(opening.contains(TakeEffect.ShowBubble))
        s.on(TakeEvent.Tap(true))
        val resuming = s.on(TakeEvent.Tap(true))

        assertFalse(resuming.contains(TakeEffect.ShowBubble))
        assertEquals(ButtonMode.RECORDING, s.buttonMode)
        s.on(TakeEvent.ButtonShown(false))
        assertFalse(s.on(TakeEvent.ButtonShown(true)).contains(TakeEffect.ShowBubble))
    }

    @Test
    fun given_a_field_take_when_writes_are_held_then_the_bubble_shows_until_they_are_not() {
        val s = session()
        s.on(TakeEvent.Tap(true))
        s.on(TakeEvent.FieldTake)
        s.on(TakeEvent.RecorderStarted)

        val held = s.on(TakeEvent.WritesHeld(true))
        val released = s.on(TakeEvent.WritesHeld(false))

        assertTrue(held.contains(TakeEffect.ShowBubble))
        assertTrue(released.contains(TakeEffect.HideBubble))
    }

    @Test
    fun given_a_field_take_whose_button_is_hidden_when_writes_are_held_then_the_bubble_stays_hidden() {
        val s = session()
        s.on(TakeEvent.Tap(true))
        s.on(TakeEvent.FieldTake)
        s.on(TakeEvent.RecorderStarted)
        s.on(TakeEvent.ButtonShown(false))

        assertFalse(s.on(TakeEvent.WritesHeld(true)).contains(TakeEffect.ShowBubble))
        assertTrue(s.on(TakeEvent.ButtonShown(true)).contains(TakeEffect.ShowBubble))
    }

    @Test
    fun given_a_field_take_whose_field_went_away_when_it_resumes_then_the_bubble_shows_what_it_hears() {
        val s = session()
        s.on(TakeEvent.Tap(true))
        s.on(TakeEvent.FieldTake)
        s.on(TakeEvent.RecorderStarted)
        s.on(TakeEvent.FieldGone)

        assertTrue(s.on(TakeEvent.Tap(true)).contains(TakeEffect.ShowBubble))
    }

    @Test
    fun given_writes_held_on_a_take_that_is_not_in_a_field_when_the_bubble_is_hidden_then_it_stays_hidden() {
        val s = session()
        s.open()
        s.on(TakeEvent.ButtonShown(false))

        val held = s.on(TakeEvent.WritesHeld(true))

        assertFalse(held.contains(TakeEffect.ShowBubble))
    }

    @Test
    fun given_text_timing_when_noted_then_the_ending_line_names_the_provisional_writes_and_the_first_text() {
        val s = session()
        val before = s.endingFields(null).toMap()
        assertEquals(0, before["provisional_writes"])
        assertEquals(null, before["first_text_ms"])

        s.noteTextTiming(4, 320L)
        val after = s.endingFields("stop").toMap()

        assertEquals(4, after["provisional_writes"])
        assertEquals(320L, after["first_text_ms"])
    }

    private val everyEvent: List<TakeEvent> = listOf(
        TakeEvent.Tap(true), TakeEvent.ButtonShown(false), TakeEvent.ButtonShown(true), TakeEvent.Cap(0), TakeEvent.Silence,
        TakeEvent.MicFailed, TakeEvent.PackageChanged, TakeEvent.FieldGone, TakeEvent.FieldSent, TakeEvent.LanguageLeft,
        TakeEvent.Error, TakeEvent.EngineFinished(Delivery.INSERT), TakeEvent.EngineFinished(Delivery.BLANK),
        TakeEvent.EngineFinished(Delivery.NO_FIELD), TakeEvent.HiddenCheckDue(1),
    )

    @Test
    fun given_any_four_events_after_the_start_when_the_take_has_ended_then_the_recorder_is_stopped() {
        var sequences = 0
        fun walk(prefix: List<TakeEvent>) {
            now = 0
            val s = session()
            s.open()
            var recorderOn = true
            for ((i, event) in prefix.withIndex()) {
                now = 800L * (i + 1)
                for (effect in s.on(event)) {
                    if (effect === TakeEffect.StopRecorder) recorderOn = false
                    if (effect === TakeEffect.StartRecorder) recorderOn = true
                }
            }
            sequences++
            if (s.ended) assertFalse("recorder left running after $prefix", recorderOn)
            if (prefix.size < 4) for (event in everyEvent) walk(prefix + event)
        }
        walk(emptyList())
        assertTrue(sequences > 1_000)
    }

    @Test
    fun given_a_take_being_cleaned_when_the_cleanup_is_skipped_then_only_the_cleaner_is_cancelled() {
        val s = session()
        s.open()
        assertTrue(s.on(TakeEvent.SkipCleanup).isEmpty())

        s.on(TakeEvent.Tap(true))
        assertEquals(listOf(TakeEffect.CancelCleaner), s.on(TakeEvent.SkipCleanup))
        assertEquals(TakeState.STOPPING, s.take.state)

        s.on(TakeEvent.EngineFinished(Delivery.INSERT))
        assertTrue(s.on(TakeEvent.SkipCleanup).isEmpty())
    }

    @Test
    fun given_a_recording_when_time_passes_then_what_it_has_recorded_grows_until_it_stops() {
        val s = session()
        s.open()
        now += 4_000
        assertEquals(4_000, s.recordedSoFarMs)

        s.on(TakeEvent.Tap(true))
        now += 9_000
        assertEquals(4_000, s.recordedSoFarMs)
    }

    @Test
    fun given_a_recording_when_it_is_thrown_away_then_what_it_had_recorded_is_still_known() {
        val s = session()
        s.open()
        now += 7_000
        s.on(TakeEvent.Error)
        now += 1_000
        assertEquals(7_000, s.recordedSoFarMs)
    }
}
