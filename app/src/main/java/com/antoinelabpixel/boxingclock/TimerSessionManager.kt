package com.antoinelabpixel.boxingclock

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.antoinelabpixel.boxingclock.model.TimerEngine
import com.antoinelabpixel.boxingclock.model.TimerEngineResult
import com.antoinelabpixel.boxingclock.model.TimerEvent
import com.antoinelabpixel.boxingclock.model.TimerEventType
import com.antoinelabpixel.boxingclock.model.TimerSettings
import com.antoinelabpixel.boxingclock.model.TimerState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class TimerSessionManager private constructor(private val application: Application) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val repository = SettingsRepository(application)
    private val persistence = TimerSessionPersistence(application)
    private val engine = TimerEngine(TimerSettings())
    private val alarmManager: AlarmManager
        get() = application.getSystemService(AlarmManager::class.java)
    private val alarmPendingIntent: PendingIntent by lazy {
        val intent = Intent(application, TimerAlarmReceiver::class.java)
            .setAction(TimerAlarmReceiver.ACTION_TICK)
        PendingIntent.getBroadcast(
            application,
            ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
    private var lastPersistenceAt: Long? = null
    private var scheduledAlarmMillis: Long? = null
    private var isReady = false
    private val _isStartPending = MutableStateFlow(false)
    val isStartPending: StateFlow<Boolean> = _isStartPending.asStateFlow()

    private val _selectedPreset = MutableStateFlow(0)
    val selectedPreset: StateFlow<Int> = _selectedPreset.asStateFlow()

    private val _allPresets = MutableStateFlow(List(3) { TimerSettings() })
    val allPresets: StateFlow<List<TimerSettings>> = _allPresets.asStateFlow()

    private val _settings = MutableStateFlow(TimerSettings())
    val settings: StateFlow<TimerSettings> = _settings.asStateFlow()

    private val _timerState = MutableStateFlow(TimerState())
    val timerState: StateFlow<TimerState> = _timerState.asStateFlow()

    private val alarmAudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    // USAGE_ALARM is forced to the phone speaker/earpiece by Android, ignoring
    // Bluetooth output. When a Bluetooth device is connected, route cues
    // through the media stream instead — the same routing other timer apps
    // use, so bells ring on the Bluetooth speaker/headphones. Without
    // Bluetooth, keep the alarm stream (audible over music, own volume).
    private val mediaAudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    private val audioManager: AudioManager
        get() = application.getSystemService(AudioManager::class.java)

    private fun audioAttributesForCurrentOutput(): AudioAttributes =
        if (isBluetoothOutputConnected()) mediaAudioAttributes else alarmAudioAttributes

    private fun isBluetoothOutputConnected(): Boolean = try {
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { device ->
            device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                device.type == AudioDeviceInfo.TYPE_HEARING_AID
        }
    } catch (e: Exception) {
        false
    }

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    fun toggleMute() {
        val muted = !_isMuted.value
        _isMuted.value = muted
        if (muted) stopAllSounds()
        persistence.save(engine.current, _selectedPreset.value, _isMuted.value)
    }

    private var tickerJob: Job? = null
    private var bellJob: Job? = null
    private var mediaPlayer: MediaPlayer? = null
    // One player per bell strike so strikes overlap the previous ring's decay
    // instead of cutting it (bell.ogg rings for ~4s, audibly ~1.5s).
    private val bellPlayers = mutableListOf<MediaPlayer>()

    init {
        val restored = persistence.load()?.takeIf {
            it.snapshot.state.isRunning || it.snapshot.state.hasStarted
        }
        if (restored != null) {
            engine.restore(restored.snapshot)
            _selectedPreset.value = restored.selectedPreset
            _isMuted.value = restored.isMuted
            _settings.value = engine.current.settings
            _timerState.value = engine.current.state
            if (engine.state.isRunning) {
                // Catch up from the persisted monotonic deadline. Stale sound
                // events are filtered by shouldPlayCue.
                applyResult(engine.tick(nowMillis()))
                ensureTicker()
            } else {
                scheduleNextAlarm()
            }
            isReady = true
        }

        scope.launch {
            val presets = repository.allPresets.first().map { it.sanitized() }
            if (presets.isEmpty()) return@launch
            _allPresets.value = presets
            if (restored == null) {
                val selected = repository.selectedPreset.first().coerceIn(0, presets.lastIndex)
                _selectedPreset.value = selected
                resetEngine(presets[selected])
                isReady = true
                if (_isStartPending.value) {
                    start()
                }
            } else {
                _selectedPreset.value = _selectedPreset.value.coerceIn(0, presets.lastIndex)
            }
        }
    }

    fun selectPreset(index: Int) {
        _isStartPending.value = false
        if (!isReady || index !in _allPresets.value.indices) return
        _selectedPreset.value = index
        resetEngine(_allPresets.value[index])
        scope.launch {
            repository.saveSelectedPreset(index)
        }
    }

    fun updateSettings(newSettings: TimerSettings) {
        _isStartPending.value = false
        if (!isReady) return
        val index = _selectedPreset.value
        if (index !in _allPresets.value.indices) return
        val sanitized = newSettings.sanitized()
        _allPresets.value = _allPresets.value.toMutableList().also { it[index] = sanitized }
        resetEngine(sanitized)
        scope.launch {
            repository.savePreset(index, sanitized)
        }
    }

    fun start() {
        if (!isReady) {
            _isStartPending.value = true
            return
        }
        _isStartPending.value = false
        applyResult(engine.start(nowMillis()))
        ensureTicker()
    }

    fun pause() {
        _isStartPending.value = false
        if (!isReady) return
        applyResult(engine.pause(nowMillis()))
        tickerJob?.cancel()
        tickerJob = null
    }

    fun reset() {
        _isStartPending.value = false
        if (!isReady) return
        resetEngine(_settings.value)
    }

    private fun resetEngine(settings: TimerSettings) {
        tickerJob?.cancel()
        tickerJob = null
        applyResult(engine.reset(settings, nowMillis()))
    }

    private fun ensureTicker() {
        if (tickerJob?.isActive == true || !engine.state.isRunning) return
        tickerJob = scope.launch {
            while (engine.state.isRunning) {
                delay(TICK_INTERVAL_MS)
                applyResult(engine.tick(nowMillis()))
            }
        }
    }

    private fun applyResult(result: TimerEngineResult) {
        _settings.value = result.snapshot.settings
        _timerState.value = result.snapshot.state
        val now = nowMillis()

        result.events.forEach { event ->
            when (event.type) {
                TimerEventType.STOP_ALL_SOUNDS -> stopAllSounds()
                TimerEventType.CANCEL_PENDING_BELLS -> {
                    bellJob?.cancel()
                    bellJob = null
                }
                TimerEventType.START_BELL,
                TimerEventType.END_BELL -> {
                    if (shouldPlayCue(event, now)) playBellTimes(event.bellCount)
                }
                TimerEventType.CLAPPER -> {
                    if (shouldPlayCue(event, now)) playClapper()
                }
                TimerEventType.THIRTY_SECONDS -> {
                    if (shouldPlayCue(event, now)) playThirtySeconds()
                }
                TimerEventType.END_SESSION -> {
                    if (shouldPlayCue(event, now)) playEndRounds()
                }
            }
        }
        persistResult(result, now)
        scheduleNextAlarm()
    }

    private fun persistResult(result: TimerEngineResult, now: Long) {
        val lastSave = lastPersistenceAt
        if (result.events.isNotEmpty() ||
            !result.snapshot.state.isRunning ||
            lastSave == null ||
            now - lastSave >= 1_000L
        ) {
            persistence.save(result.snapshot, _selectedPreset.value, _isMuted.value)
            lastPersistenceAt = now
        }
    }

    private fun scheduleNextAlarm() {
        val next = engine.nextAlarmMillis(nowMillis())
        if (next == null) {
            if (scheduledAlarmMillis != null) {
                alarmManager.cancel(alarmPendingIntent)
                scheduledAlarmMillis = null
            }
            return
        }
        // The ticker calls this several times per second while the target is
        // unchanged; skip the binder round-trip until the deadline moves.
        if (next == scheduledAlarmMillis) return
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                alarmManager.canScheduleExactAlarms()
            ) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    next,
                    alarmPendingIntent
                )
            } else {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    next,
                    alarmPendingIntent
                )
            }
        } catch (_: SecurityException) {
            // Exact alarms can be revoked by the user or by platform policy.
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                next,
                alarmPendingIntent
            )
        }
        scheduledAlarmMillis = next
    }

    /** Suppress stale cues when a late tick catches up several phases.
     *  Bells keep a wider tolerance so an inexact alarm under Doze still rings. */
    private fun shouldPlayCue(event: TimerEvent, now: Long): Boolean =
        !_isMuted.value &&
            now - event.atMillis <= TimerEngine.cueLatenessLimitMillis(event.type)

    private fun nowMillis(): Long = SystemClock.elapsedRealtime()

    private fun playSound(resId: Int) {
        if (_isMuted.value) return
        // A non-bell cue cuts any bell sequence, as before.
        bellJob?.cancel()
        bellJob = null
        stopBellPlayers()
        try {
            mediaPlayer?.release()
            val player = MediaPlayer.create(
                application,
                resId,
                audioAttributesForCurrentOutput(),
                0
            ) ?: return
            mediaPlayer = player
            enableWakeLock(player)
            player.setOnCompletionListener {
                if (mediaPlayer === it) mediaPlayer = null
                it.release()
            }
            player.start()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to play cue $resId", e)
        }
    }

    /**
     * Plays [count] bell strikes, [BELL_INTERVAL_MS] apart, without blocking
     * the timer: the phase has already advanced and strikes ring over it.
     */
    private fun playBellTimes(count: Int) {
        if (_isMuted.value) return
        bellJob?.cancel()
        stopBellPlayers()
        val strikes = count.coerceIn(1, 5)
        bellJob = scope.launch {
            repeat(strikes) { index ->
                if (_isMuted.value) return@launch
                playBellStrike()
                if (index < strikes - 1) delay(BELL_INTERVAL_MS)
            }
        }
    }

    private fun playBellStrike() {
        if (_isMuted.value) return
        try {
            val player = MediaPlayer.create(application, R.raw.bell, audioAttributesForCurrentOutput(), 0)
                ?: return
            if (_isMuted.value) {
                player.release()
                return
            }
            enableWakeLock(player)
            bellPlayers.add(player)
            player.setOnCompletionListener {
                bellPlayers.remove(it)
                it.release()
            }
            player.start()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to play bell", e)
        }
    }

    /** Keeps the CPU awake during audible cues while the device is locked. */
    private fun enableWakeLock(player: MediaPlayer) {
        try {
            player.setWakeMode(application, PowerManager.PARTIAL_WAKE_LOCK)
        } catch (e: Exception) {
            // Audio still plays if the device policy refuses the wake lock.
            Log.w(TAG, "Unable to hold a wake lock during cue", e)
        }
    }

    private fun stopBellPlayers() {
        bellPlayers.toList().forEach {
            try {
                it.stop()
            } catch (e: Exception) {
                // Already stopped/released — releasing below is enough.
            }
            try {
                it.release()
            } catch (e: Exception) {
                // A completion callback may already have released it.
            }
        }
        bellPlayers.clear()
    }

    /** Immediately silences every player and cancels future bell strikes. */
    private fun stopAllSounds() {
        bellJob?.cancel()
        bellJob = null
        stopBellPlayers()
        mediaPlayer?.let { player ->
            try {
                player.stop()
            } catch (e: Exception) {
                // The player may already be stopped or released.
            }
            try {
                player.release()
            } catch (e: Exception) {
                // Releasing an already released player is harmless here.
            }
        }
        mediaPlayer = null
    }

    private fun playThirtySeconds() = playSound(R.raw.thirty_seconds)
    private fun playClapper() = playSound(R.raw.clapper)
    private fun playEndRounds() = playSound(R.raw.end)

    val isRunning: Boolean
        get() = engine.state.isRunning

    val hasActiveSession: Boolean
        get() = engine.state.isRunning || engine.state.hasStarted || _isStartPending.value

    /** Called by the foreground service or alarm receiver. */
    fun onAlarm() {
        if (!isReady) return
        applyResult(engine.tick(nowMillis()))
        ensureTicker()
    }

    companion object {
        private const val TAG = "BoxingClock"

        @Volatile
        private var instance: TimerSessionManager? = null

        fun getInstance(application: Application): TimerSessionManager =
            instance ?: synchronized(this) {
                instance ?: TimerSessionManager(application).also { instance = it }
            }

        private const val ALARM_REQUEST_CODE = 4202
        private const val TICK_INTERVAL_MS = 250L

        // Rapid real-bell rhythm: 0.3s between strikes, so 2-3 strikes land
        // in under a second and cut through gym noise.
        const val BELL_INTERVAL_MS = 300L
    }
}
