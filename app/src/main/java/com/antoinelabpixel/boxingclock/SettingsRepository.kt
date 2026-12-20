package com.antoinelabpixel.boxingclock

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.antoinelabpixel.boxingclock.model.TimerSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "boxing_settings")

class SettingsRepository(private val context: Context) {

    companion object {
        val SELECTED_PRESET = intPreferencesKey("selected_preset")

        fun prepKey(i: Int) = intPreferencesKey("preset_${i}_prep")
        fun workKey(i: Int) = intPreferencesKey("preset_${i}_work")
        fun restKey(i: Int) = intPreferencesKey("preset_${i}_rest")
        fun roundsKey(i: Int) = intPreferencesKey("preset_${i}_rounds")
        fun bellKey(i: Int) = booleanPreferencesKey("preset_${i}_bell")
        fun startBellCountKey(i: Int) = intPreferencesKey("preset_${i}_start_bell_count")
        fun endBellCountKey(i: Int) = intPreferencesKey("preset_${i}_end_bell_count")
        fun endBellKey(i: Int) = booleanPreferencesKey("preset_${i}_end_bell")
        fun clapperKey(i: Int) = booleanPreferencesKey("preset_${i}_clapper")
        fun thirtySecondsKey(i: Int) = booleanPreferencesKey("preset_${i}_thirty_seconds")
    }

    val selectedPreset: Flow<Int> = context.dataStore.data.map { prefs ->
        (prefs[SELECTED_PRESET] ?: 0).coerceIn(0, 2)
    }

    val allPresets: Flow<List<TimerSettings>> = context.dataStore.data.map { prefs ->
        (0..2).map { i ->
            val defaults = TimerSettings()
            TimerSettings(
                preparationTime = prefs[prepKey(i)] ?: defaults.preparationTime,
                workTime = prefs[workKey(i)] ?: defaults.workTime,
                restTime = prefs[restKey(i)] ?: defaults.restTime,
                rounds = prefs[roundsKey(i)] ?: defaults.rounds,
                bellEnabled = prefs[bellKey(i)] ?: defaults.bellEnabled,
                startBellCount = prefs[startBellCountKey(i)] ?: defaults.startBellCount,
                endBellCount = prefs[endBellCountKey(i)] ?: defaults.endBellCount,
                endBellEnabled = prefs[endBellKey(i)] ?: defaults.endBellEnabled,
                clapperEnabled = prefs[clapperKey(i)] ?: defaults.clapperEnabled,
                thirtySecondsEnabled = prefs[thirtySecondsKey(i)] ?: defaults.thirtySecondsEnabled
            ).sanitized()
        }
    }

    suspend fun savePreset(index: Int, settings: TimerSettings) {
        if (index !in 0..2) return
        val sanitized = settings.sanitized()
        context.dataStore.edit { prefs ->
            prefs[prepKey(index)] = sanitized.preparationTime
            prefs[workKey(index)] = sanitized.workTime
            prefs[restKey(index)] = sanitized.restTime
            prefs[roundsKey(index)] = sanitized.rounds
            prefs[bellKey(index)] = sanitized.bellEnabled
            prefs[startBellCountKey(index)] = sanitized.startBellCount
            prefs[endBellCountKey(index)] = sanitized.endBellCount
            prefs[endBellKey(index)] = sanitized.endBellEnabled
            prefs[clapperKey(index)] = sanitized.clapperEnabled
            prefs[thirtySecondsKey(index)] = sanitized.thirtySecondsEnabled
        }
    }

    suspend fun saveSelectedPreset(index: Int) {
        context.dataStore.edit { prefs ->
            prefs[SELECTED_PRESET] = index.coerceIn(0, 2)
        }
    }
}
