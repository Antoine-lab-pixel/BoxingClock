package com.antoinelabpixel.boxingclock.model

enum class Phase {
    PREPARATION,
    WORK,
    REST
}

data class TimerSettings(
    val preparationTime: Int = 10, // seconds
    val workTime: Int = 180, // 3 minutes
    val restTime: Int = 60, // 1 minute
    val rounds: Int = 3, // 0 means infinite
    val bellEnabled: Boolean = true,
    val startBellCount: Int = 2, // bells when a round starts (prep/rest -> work), 1..5
    val endBellCount: Int = 3, // bells when a round ends (work -> rest), 1..5
    val endBellEnabled: Boolean = true,
    val clapperEnabled: Boolean = true,
    val thirtySecondsEnabled: Boolean = true
) {
    /**
     * Keeps persisted or programmatically supplied settings within the rules
     * supported by the timer. Work is mandatory; preparation and rest may be
     * disabled with zero.
     */
    fun sanitized(): TimerSettings = copy(
        preparationTime = preparationTime.coerceAtLeast(0),
        workTime = workTime.coerceAtLeast(1),
        restTime = restTime.coerceAtLeast(0),
        rounds = rounds.coerceIn(0, 20),
        startBellCount = startBellCount.coerceIn(1, 5),
        endBellCount = endBellCount.coerceIn(1, 5)
    )

    /** Initial snapshot, skipping a disabled preparation phase. */
    fun initialTimerState(): TimerState {
        val settings = sanitized()
        val hasPreparation = settings.preparationTime > 0
        val duration = if (hasPreparation) settings.preparationTime else settings.workTime
        return TimerState(
            currentPhase = if (hasPreparation) Phase.PREPARATION else Phase.WORK,
            timeRemaining = duration,
            totalPhaseTime = duration,
            currentRound = 0
        )
    }
}

data class TimerState(
    val currentPhase: Phase = Phase.PREPARATION,
    val timeRemaining: Int = 10,
    val totalPhaseTime: Int = 10, // Total duration of the current phase
    val currentRound: Int = 0,
    val isRunning: Boolean = false,
    val hasStarted: Boolean = false
)
