package com.antoinelabpixel.boxingclock

import android.content.Context
import android.os.SystemClock
import com.antoinelabpixel.boxingclock.model.Phase
import com.antoinelabpixel.boxingclock.model.TimerEngineSnapshot
import com.antoinelabpixel.boxingclock.model.TimerSettings
import com.antoinelabpixel.boxingclock.model.TimerState
import org.json.JSONObject

/** Small SharedPreferences snapshot for process-death recovery. */
class TimerSessionPersistence(context: Context) {

    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun save(snapshot: TimerEngineSnapshot, selectedPreset: Int, isMuted: Boolean) {
        val root = JSONObject()
            .put("settings", settingsJson(snapshot.settings))
            .put("state", stateJson(snapshot.state))
            .put("deadlineMillis", snapshot.deadlineMillis ?: JSONObject.NULL)
            .put("remainingMillis", snapshot.remainingMillis)
            .put("clapperPlayed", snapshot.clapperPlayed)
            .put("thirtySecondsPlayed", snapshot.thirtySecondsPlayed)
            .put("selectedPreset", selectedPreset)
            .put("isMuted", isMuted)
            .put("savedAtMillis", SystemClock.elapsedRealtime())
            .put("savedWallClockMillis", System.currentTimeMillis())
        preferences.edit().putString(KEY_SESSION, root.toString()).apply()
    }

    fun load(): StoredSession? {
        val raw = preferences.getString(KEY_SESSION, null) ?: return null
        return try {
            val root = JSONObject(raw)
            val savedAtMillis = root.getLong("savedAtMillis")
            val savedWallClockMillis = root.getLong("savedWallClockMillis")
            if (!hasContinuousClocks(savedAtMillis, savedWallClockMillis)) {
                clear()
                return null
            }
            val settings = settingsFromJson(root.getJSONObject("settings"))
            val state = stateFromJson(root.getJSONObject("state"))
            val snapshot = TimerEngineSnapshot(
                settings = settings,
                state = state,
                deadlineMillis = if (root.isNull("deadlineMillis")) {
                    null
                } else {
                    root.getLong("deadlineMillis")
                },
                remainingMillis = root.optLong(
                    "remainingMillis",
                    state.totalPhaseTime * 1000L
                ),
                clapperPlayed = root.optBoolean("clapperPlayed", false),
                thirtySecondsPlayed = root.optBoolean("thirtySecondsPlayed", false)
            )
            StoredSession(
                snapshot = snapshot,
                selectedPreset = root.optInt("selectedPreset", 0).coerceIn(0, 2),
                isMuted = root.optBoolean("isMuted", false)
            )
        } catch (_: Exception) {
            // A snapshot that cannot be parsed must not linger and be
            // re-parsed at every launch: drop it.
            clear()
            null
        }
    }

    fun clear() {
        preferences.edit().remove(KEY_SESSION).apply()
    }

    data class StoredSession(
        val snapshot: TimerEngineSnapshot,
        val selectedPreset: Int,
        val isMuted: Boolean
    )

    private fun settingsJson(settings: TimerSettings) = JSONObject()
        .put("preparationTime", settings.preparationTime)
        .put("workTime", settings.workTime)
        .put("restTime", settings.restTime)
        .put("rounds", settings.rounds)
        .put("bellEnabled", settings.bellEnabled)
        .put("startBellCount", settings.startBellCount)
        .put("endBellCount", settings.endBellCount)
        .put("endBellEnabled", settings.endBellEnabled)
        .put("clapperEnabled", settings.clapperEnabled)
        .put("thirtySecondsEnabled", settings.thirtySecondsEnabled)

    private fun settingsFromJson(json: JSONObject): TimerSettings {
        val defaults = TimerSettings()
        return TimerSettings(
            preparationTime = json.optInt("preparationTime", defaults.preparationTime),
            workTime = json.optInt("workTime", defaults.workTime),
            restTime = json.optInt("restTime", defaults.restTime),
            rounds = json.optInt("rounds", defaults.rounds),
            bellEnabled = json.optBoolean("bellEnabled", defaults.bellEnabled),
            startBellCount = json.optInt("startBellCount", defaults.startBellCount),
            endBellCount = json.optInt("endBellCount", defaults.endBellCount),
            endBellEnabled = json.optBoolean("endBellEnabled", defaults.endBellEnabled),
            clapperEnabled = json.optBoolean("clapperEnabled", defaults.clapperEnabled),
            thirtySecondsEnabled = json.optBoolean(
                "thirtySecondsEnabled",
                defaults.thirtySecondsEnabled
            )
        ).sanitized()
    }

    private fun stateJson(state: TimerState) = JSONObject()
        .put("currentPhase", state.currentPhase.name)
        .put("timeRemaining", state.timeRemaining)
        .put("totalPhaseTime", state.totalPhaseTime)
        .put("currentRound", state.currentRound)
        .put("isRunning", state.isRunning)
        .put("hasStarted", state.hasStarted)

    private fun stateFromJson(json: JSONObject): TimerState {
        val defaults = TimerState()
        return TimerState(
            currentPhase = Phase.valueOf(
                json.optString("currentPhase", defaults.currentPhase.name)
            ),
            timeRemaining = json.optInt("timeRemaining", defaults.timeRemaining),
            totalPhaseTime = json.optInt("totalPhaseTime", defaults.totalPhaseTime),
            currentRound = json.optInt("currentRound", defaults.currentRound),
            isRunning = json.optBoolean("isRunning", defaults.isRunning),
            hasStarted = json.optBoolean("hasStarted", defaults.hasStarted)
        )
    }

    companion object {
        private const val PREFERENCES_NAME = "boxing_timer_session"
        private const val KEY_SESSION = "session_snapshot"
        private const val MAX_CLOCK_SKEW_MILLIS = 5_000L

        /** Rejects rebooted devices and significant wall-clock corrections. */
        private fun hasContinuousClocks(savedAtMillis: Long, savedWallClockMillis: Long): Boolean {
            val monotonicDelta = SystemClock.elapsedRealtime() - savedAtMillis
            val wallDelta = System.currentTimeMillis() - savedWallClockMillis
            return monotonicDelta >= 0L &&
                wallDelta >= -MAX_CLOCK_SKEW_MILLIS &&
                Math.abs(wallDelta - monotonicDelta) <= MAX_CLOCK_SKEW_MILLIS
        }
    }
}
