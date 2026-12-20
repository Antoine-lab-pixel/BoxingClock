package com.antoinelabpixel.boxingclock

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Wakes the foreground service for the next phase boundary or sound cue. */
class TimerAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_TICK) return
        val appContext = context.applicationContext as Application
        if (TimerService.startForAlarm(appContext)) return

        // The FGS start was denied. Emit the cue directly, but off the main
        // thread: playing it performs disk I/O (MediaPlayer.create) and the
        // receiver must return quickly to avoid an ANR.
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                TimerSessionManager.getInstance(appContext).onAlarm()
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_TICK = "com.antoinelabpixel.boxingclock.ALARM_TICK"
    }
}
