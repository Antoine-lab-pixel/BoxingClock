package com.antoinelabpixel.boxingclock

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.antoinelabpixel.boxingclock.model.Phase
import com.antoinelabpixel.boxingclock.model.TimerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Locale

/** Keeps the application-scoped timer alive while the UI is not visible. */
class TimerService : Service() {

    private lateinit var manager: TimerSessionManager
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wasActive = false
    private var destroyed = false

    override fun onCreate() {
        super.onCreate()
        manager = TimerSessionManager.getInstance(application)
        createNotificationChannel()

        serviceScope.launch {
            combine(manager.timerState, manager.isStartPending) { state, startPending ->
                state to startPending
            }.collect { (state, startPending) ->
                if (state.isRunning || state.hasStarted || startPending) {
                    wasActive = true
                    showForeground(state)
                } else if (wasActive) {
                    // Also covers a pending start cancelled before settings
                    // finished loading, which emits no timer-state change.
                    wasActive = false
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        serviceScope.launch {
            manager.isMuted.collect {
                if (wasActive) showForeground(manager.timerState.value)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                // Android requires startForeground promptly after a background
                // start. Start the engine only after the notification exists.
                showForeground(manager.timerState.value)
                manager.start()
            }
            ACTION_TICK -> {
                // A stale alarm can arrive after reset or automatic completion.
                // Do not leave a permanent "Ready" foreground notification.
                if (manager.hasActiveSession) {
                    showForeground(manager.timerState.value)
                    manager.onAlarm()
                } else if (wasActive) {
                    // Already in the foreground: drop the notification instead
                    // of re-showing a transient "Ready" flash.
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    // A startForegroundService start must still enter the
                    // foreground once before stopping, or the system raises
                    // an exception.
                    showForeground(manager.timerState.value)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            ACTION_PAUSE -> manager.pause()
            ACTION_RESET -> {
                manager.reset()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_MUTE -> manager.toggleMute()
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (manager.hasActiveSession && !destroyed) {
            showForeground(manager.timerState.value)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        destroyed = true
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun showForeground(state: TimerState) {
        if (destroyed) return
        val notification = buildNotification(state)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(state: TimerState): android.app.Notification {
        val content = when {
            state.isRunning -> "${phaseLabel(state.currentPhase)} · ${formatTime(state.timeRemaining)}"
            state.hasStarted -> getString(
                R.string.notification_paused,
                formatTime(state.timeRemaining)
            )
            else -> getString(R.string.notification_ready)
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(activityPendingIntent())

        if (state.isRunning) {
            builder.addAction(
                0,
                getString(R.string.notification_pause),
                servicePendingIntent(ACTION_PAUSE, REQUEST_PAUSE)
            )
        } else if (state.hasStarted) {
            builder.addAction(
                0,
                getString(R.string.notification_resume),
                servicePendingIntent(ACTION_START, REQUEST_RESUME)
            )
        }
        if (state.isRunning || state.hasStarted) {
            builder.addAction(
                0,
                getString(R.string.notification_reset),
                servicePendingIntent(ACTION_RESET, REQUEST_RESET)
            )
        }
        builder.addAction(
            0,
            getString(
                if (manager.isMuted.value) R.string.notification_unmute
                else R.string.notification_mute
            ),
            servicePendingIntent(ACTION_MUTE, REQUEST_MUTE)
        )
        return builder.build()
    }

    private fun activityPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            this,
            REQUEST_OPEN,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, TimerService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_description)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun phaseLabel(phase: Phase): String = when (phase) {
        Phase.PREPARATION -> "PREP"
        Phase.WORK -> "WORK"
        Phase.REST -> "REST"
    }

    private fun formatTime(seconds: Int): String =
        if (seconds >= 60) String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
        else "${seconds}s"

    companion object {
        private const val CHANNEL_ID = "boxing_timer"
        private const val NOTIFICATION_ID = 4201
        private const val ACTION_START = "com.antoinelabpixel.boxingclock.START"
        private const val ACTION_TICK = "com.antoinelabpixel.boxingclock.TICK"
        private const val ACTION_PAUSE = "com.antoinelabpixel.boxingclock.PAUSE"
        private const val ACTION_RESET = "com.antoinelabpixel.boxingclock.RESET"
        private const val ACTION_MUTE = "com.antoinelabpixel.boxingclock.MUTE"
        private const val REQUEST_OPEN = 0
        private const val REQUEST_RESUME = 1
        private const val REQUEST_PAUSE = 2
        private const val REQUEST_RESET = 3
        private const val REQUEST_MUTE = 4

        fun start(context: Context) {
            val intent = Intent(context, TimerService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun startForAlarm(context: Context): Boolean {
            val intent = Intent(context, TimerService::class.java).setAction(ACTION_TICK)
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (_: RuntimeException) {
                // Inexact alarms do not always grant a background FGS start.
                // The receiver then emits the cue directly.
                false
            }
        }
    }
}
