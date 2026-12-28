package com.ezhou.sttbutton

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * adb shell am broadcast -n com.ezhou.sttbutton.sample/com.ezhou.sttbutton.SampleStates --es bar <state>
 * adb shell am broadcast -n com.ezhou.sttbutton.sample/com.ezhou.sttbutton.SampleStates --es fault <fault, or none>
 *
 * bar shows the take bar in one state, with no take behind it: starting, writing, writing_skip, microphone_lost,
 * a [BarNotice] by name, or none. fault makes the takes that follow go wrong in one of the ways [Fault] names.
 */
class SampleStates : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        intent.getStringExtra("fault")?.let { name -> SampleDictationService.fault = Fault.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } }
        val bar = SampleDictationService.running?.bar ?: return
        when (val name = intent.getStringExtra("bar") ?: return) {
            "none" -> bar.hide()
            "starting" -> bar.show(BarState.Starting)
            "writing" -> bar.show(BarState.Writing(microphoneLost = false, canSkip = false))
            "writing_skip" -> bar.show(BarState.Writing(microphoneLost = false, canSkip = true))
            "microphone_lost" -> bar.show(BarState.Writing(microphoneLost = true, canSkip = true))
            else -> bar.show(BarState.Ended(BarNotice.valueOf(name.uppercase()), recordedMs = 12_000, canRetry = true))
        }
    }
}
