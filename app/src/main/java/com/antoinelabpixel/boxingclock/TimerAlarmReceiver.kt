package com.antoinelabpixel.boxingclock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Wakes the foreground service for the next phase boundary or sound cue. */
class TimerAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_TICK) return
        TimerService.startForAlarm(context)
    }

    companion object {
        const val ACTION_TICK = "com.antoinelabpixel.boxingclock.ALARM_TICK"
    }
}
