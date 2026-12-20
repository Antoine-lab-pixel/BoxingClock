package com.antoinelabpixel.boxingclock

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.antoinelabpixel.boxingclock.model.TimerSettings

/** UI façade; the application-scoped session survives Activity recreation. */
class TimerViewModel(application: Application) : AndroidViewModel(application) {

    private val manager = TimerSessionManager.getInstance(application)

    val selectedPreset = manager.selectedPreset
    val allPresets = manager.allPresets
    val settings = manager.settings
    val timerState = manager.timerState
    val isMuted = manager.isMuted

    fun startTimer() {
        TimerService.start(getApplication<Application>())
    }

    fun pauseTimer() = manager.pause()

    fun resetTimer() = manager.reset()

    fun toggleMute() = manager.toggleMute()

    fun selectPreset(index: Int) = manager.selectPreset(index)

    fun updateSettings(newSettings: TimerSettings) = manager.updateSettings(newSettings)
}
