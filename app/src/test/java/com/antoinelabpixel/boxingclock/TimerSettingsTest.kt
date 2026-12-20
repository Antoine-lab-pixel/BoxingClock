package com.antoinelabpixel.boxingclock

import com.antoinelabpixel.boxingclock.model.Phase
import com.antoinelabpixel.boxingclock.model.TimerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TimerSettingsTest {

    @Test
    fun sanitized_enforcesWorkAndAllowsZeroPreparationAndRest() {
        val settings = TimerSettings(
            preparationTime = -10,
            workTime = 0,
            restTime = -5,
            rounds = 99,
            startBellCount = 0,
            endBellCount = 8
        ).sanitized()

        assertEquals(0, settings.preparationTime)
        assertEquals(1, settings.workTime)
        assertEquals(0, settings.restTime)
        assertEquals(20, settings.rounds)
        assertEquals(1, settings.startBellCount)
        assertEquals(5, settings.endBellCount)
    }

    @Test
    fun initialState_skipsDisabledPreparation() {
        val state = TimerSettings(
            preparationTime = 0,
            workTime = 120,
            restTime = 0
        ).initialTimerState()

        assertEquals(Phase.WORK, state.currentPhase)
        assertEquals(120, state.timeRemaining)
        assertEquals(120, state.totalPhaseTime)
        assertEquals(0, state.currentRound)
        assertFalse(state.isRunning)
        assertFalse(state.hasStarted)
    }

    @Test
    fun initialState_keepsEnabledPreparation() {
        val state = TimerSettings(
            preparationTime = 15,
            workTime = 120,
            restTime = 30
        ).initialTimerState()

        assertEquals(Phase.PREPARATION, state.currentPhase)
        assertEquals(15, state.timeRemaining)
        assertEquals(15, state.totalPhaseTime)
        assertEquals(0, state.currentRound)
    }

    @Test
    fun initialState_neverUsesZeroWorkDuration() {
        val state = TimerSettings(
            preparationTime = 0,
            workTime = 0,
            restTime = 0
        ).initialTimerState()

        assertEquals(Phase.WORK, state.currentPhase)
        assertEquals(1, state.timeRemaining)
        assertEquals(1, state.totalPhaseTime)
    }
}
