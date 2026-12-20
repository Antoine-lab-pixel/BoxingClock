package com.antoinelabpixel.boxingclock.model

/** Events emitted by the pure timer engine. Audio is deliberately not owned here. */
enum class TimerEventType {
    START_BELL,
    END_BELL,
    CLAPPER,
    THIRTY_SECONDS,
    END_SESSION,
    CANCEL_PENDING_BELLS,
    STOP_ALL_SOUNDS
}

data class TimerEvent(
    val type: TimerEventType,
    val atMillis: Long,
    val bellCount: Int = 0
)

/** Serializable-by-construction snapshot used by the engine and, later, by background restore. */
data class TimerEngineSnapshot(
    val settings: TimerSettings,
    val state: TimerState,
    val deadlineMillis: Long?,
    val remainingMillis: Long,
    val clapperPlayed: Boolean,
    val thirtySecondsPlayed: Boolean
)

data class TimerEngineResult(
    val snapshot: TimerEngineSnapshot,
    val events: List<TimerEvent>
)

/**
 * Pure phase machine. Callers provide a monotonic timestamp in milliseconds;
 * no wall-clock or platform timer is used here.
 *
 * A running phase has an absolute deadline. A paused phase keeps its exact
 * remaining milliseconds, so repeated pause/resume does not round the session
 * up to the next whole second.
 */
class TimerEngine(settings: TimerSettings) {

    var current: TimerEngineSnapshot = initialSnapshot(settings)
        private set

    val state: TimerState
        get() = current.state

    val deadlineMillis: Long?
        get() = current.deadlineMillis

    /** Next phase boundary or pending sound cue that should wake the caller. */
    fun nextAlarmMillis(nowMillis: Long): Long? {
        if (!current.state.isRunning) return null
        val phaseDeadline = current.deadlineMillis ?: return null
        var candidate = phaseDeadline

        if (current.state.currentPhase == Phase.WORK) {
            if (current.settings.clapperEnabled && !current.clapperPlayed) {
                val cue = phaseDeadline - CLAPPER_OFFSET_MS
                if (cue > nowMillis && cue < candidate) candidate = cue
            }
            if (current.settings.thirtySecondsEnabled &&
                !current.thirtySecondsPlayed &&
                current.state.totalPhaseTime > 30
            ) {
                val cue = phaseDeadline - 30_000L
                if (cue > nowMillis && cue < candidate) candidate = cue
            }
        }
        return candidate
    }

    fun reset(
        newSettings: TimerSettings = current.settings,
        nowMillis: Long = 0L
    ): TimerEngineResult {
        current = initialSnapshot(newSettings)
        return result(listOf(event(TimerEventType.STOP_ALL_SOUNDS, nowMillis)))
    }

    /** Restores a snapshot after validating its settings and remaining time. */
    fun restore(snapshot: TimerEngineSnapshot) {
        current = snapshot.copy(
            settings = snapshot.settings.sanitized(),
            remainingMillis = snapshot.remainingMillis.coerceAtLeast(0L)
        )
    }

    fun start(nowMillis: Long): TimerEngineResult {
        if (current.state.isRunning) return result(emptyList())

        val events = mutableListOf<TimerEvent>()
        val isFirstWorkStart = !current.state.hasStarted &&
            current.state.currentPhase == Phase.WORK &&
            current.state.currentRound == 0

        if (isFirstWorkStart) {
            current = current.copy(
                state = current.state.copy(currentRound = 1),
                clapperPlayed = false,
                thirtySecondsPlayed = false
            )
            if (current.settings.bellEnabled) {
                events += event(
                    TimerEventType.START_BELL,
                    nowMillis,
                    current.settings.startBellCount
                )
            }
        }

        val remaining = current.remainingMillis.coerceAtLeast(0L)
        if (remaining == 0L) {
            current = current.copy(
                state = current.state.copy(isRunning = true, hasStarted = true),
                deadlineMillis = nowMillis,
                remainingMillis = 0L
            )
            val tickResult = tick(nowMillis)
            return result(events + tickResult.events)
        }

        current = current.copy(
            state = current.state.copy(
                isRunning = true,
                hasStarted = true,
                timeRemaining = ceilSeconds(remaining)
            ),
            deadlineMillis = nowMillis + remaining,
            remainingMillis = remaining
        )
        return result(events)
    }

    fun pause(nowMillis: Long): TimerEngineResult {
        if (!current.state.isRunning) return result(emptyList())

        val remaining = (current.deadlineMillis?.minus(nowMillis)
            ?: current.remainingMillis).coerceAtLeast(0L)
        current = current.copy(
            state = current.state.copy(
                isRunning = false,
                timeRemaining = ceilSeconds(remaining)
            ),
            deadlineMillis = null,
            remainingMillis = remaining
        )
        return result(
            listOf(event(TimerEventType.CANCEL_PENDING_BELLS, nowMillis))
        )
    }

    fun tick(nowMillis: Long): TimerEngineResult {
        if (!current.state.isRunning) return result(emptyList())
        val initialDeadline = current.deadlineMillis ?: return result(emptyList())
        val events = mutableListOf<TimerEvent>()

        if (nowMillis < initialDeadline) {
            val remaining = initialDeadline - nowMillis
            val previousSeconds = current.state.timeRemaining
            val newSeconds = ceilSeconds(remaining)
            events += cueEvents(previousSeconds, newSeconds, initialDeadline)
            current = current.copy(
                state = current.state.copy(timeRemaining = newSeconds),
                remainingMillis = remaining
            )
            return result(events)
        }

        // Catch up from the old deadlines rather than from "now". This keeps
        // the session accurate after a late tick or a background interruption.
        var transitions = 0
        while (current.state.isRunning &&
            current.deadlineMillis != null &&
            nowMillis >= current.deadlineMillis!! &&
            transitions < MAX_CATCH_UP_TRANSITIONS
        ) {
            val deadline = current.deadlineMillis!!
            events += advancePhase(deadline)
            transitions++
        }

        // A malicious/restored timestamp must not lock the engine in an
        // effectively infinite catch-up loop. Normal sessions never hit this.
        if (current.state.isRunning &&
            current.deadlineMillis != null &&
            nowMillis >= current.deadlineMillis!!
        ) {
            val duration = current.state.totalPhaseTime.coerceAtLeast(1) * 1000L
            current = current.copy(
                deadlineMillis = nowMillis + duration,
                remainingMillis = duration
            )
        }

        if (current.state.isRunning && current.deadlineMillis != null) {
            val deadline = current.deadlineMillis!!
            val remaining = (deadline - nowMillis).coerceAtLeast(0L)
            val previousSeconds = current.state.timeRemaining
            val newSeconds = ceilSeconds(remaining)
            events += cueEvents(previousSeconds, newSeconds, deadline)
            current = current.copy(
                state = current.state.copy(timeRemaining = newSeconds),
                remainingMillis = remaining
            )
        }
        return result(events)
    }

    private fun advancePhase(atMillis: Long): List<TimerEvent> {
        val settings = current.settings
        val events = mutableListOf<TimerEvent>()

        when (current.state.currentPhase) {
            Phase.PREPARATION -> {
                if (settings.bellEnabled) {
                    events += event(TimerEventType.START_BELL, atMillis, settings.startBellCount)
                }
                enterPhase(Phase.WORK, round = 1, durationSeconds = settings.workTime, atMillis)
            }

            Phase.WORK -> {
                val totalRounds = if (settings.rounds == 0) Int.MAX_VALUE else settings.rounds
                if (current.state.currentRound < totalRounds) {
                    if (settings.bellEnabled) {
                        events += event(TimerEventType.END_BELL, atMillis, settings.endBellCount)
                    }
                    if (settings.restTime > 0) {
                        enterPhase(
                            Phase.REST,
                            round = current.state.currentRound,
                            durationSeconds = settings.restTime,
                            atMillis
                        )
                    } else {
                        // With no rest, the end-of-round cue also marks the
                        // immediate next start; do not stack a second sequence.
                        enterPhase(
                            Phase.WORK,
                            round = current.state.currentRound + 1,
                            durationSeconds = settings.workTime,
                            atMillis
                        )
                    }
                } else {
                    current = initialSnapshot(settings)
                    events += event(TimerEventType.STOP_ALL_SOUNDS, atMillis)
                    if (settings.endBellEnabled) {
                        events += event(TimerEventType.END_SESSION, atMillis)
                    }
                }
            }

            Phase.REST -> {
                if (settings.bellEnabled) {
                    events += event(TimerEventType.START_BELL, atMillis, settings.startBellCount)
                }
                enterPhase(
                    Phase.WORK,
                    round = current.state.currentRound + 1,
                    durationSeconds = settings.workTime,
                    atMillis
                )
            }
        }
        return events
    }

    private fun enterPhase(
        phase: Phase,
        round: Int,
        durationSeconds: Int,
        atMillis: Long
    ) {
        val durationMillis = durationSeconds.coerceAtLeast(1) * 1000L
        current = current.copy(
            state = current.state.copy(
                currentPhase = phase,
                currentRound = round,
                timeRemaining = durationSeconds.coerceAtLeast(1),
                totalPhaseTime = durationSeconds.coerceAtLeast(1),
                isRunning = true,
                hasStarted = true
            ),
            deadlineMillis = atMillis + durationMillis,
            remainingMillis = durationMillis,
            clapperPlayed = false,
            thirtySecondsPlayed = false
        )
    }

    private fun cueEvents(
        previousSeconds: Int,
        newSeconds: Int,
        phaseDeadlineMillis: Long
    ): List<TimerEvent> {
        if (current.state.currentPhase != Phase.WORK) return emptyList()

        val settings = current.settings
        val events = mutableListOf<TimerEvent>()
        var clapperPlayed = current.clapperPlayed
        var thirtySecondsPlayed = current.thirtySecondsPlayed

        // Intentional offset: the clapper starts at 11s and its sound ends at
        // 10s. Do not change this threshold to 10s.
        if (settings.clapperEnabled &&
            !clapperPlayed &&
            previousSeconds > 11 &&
            newSeconds <= 11
        ) {
            events += event(TimerEventType.CLAPPER, phaseDeadlineMillis - CLAPPER_OFFSET_MS)
            clapperPlayed = true
        }
        if (settings.thirtySecondsEnabled &&
            !thirtySecondsPlayed &&
            current.state.totalPhaseTime > 30 &&
            previousSeconds > 30 &&
            newSeconds <= 30
        ) {
            events += event(TimerEventType.THIRTY_SECONDS, phaseDeadlineMillis - 30_000L)
            thirtySecondsPlayed = true
        }

        current = current.copy(
            clapperPlayed = clapperPlayed,
            thirtySecondsPlayed = thirtySecondsPlayed
        )
        return events
    }

    private fun initialSnapshot(settings: TimerSettings): TimerEngineSnapshot {
        val sanitized = settings.sanitized()
        val state = sanitized.initialTimerState()
        return TimerEngineSnapshot(
            settings = sanitized,
            state = state,
            deadlineMillis = null,
            remainingMillis = state.totalPhaseTime * 1000L,
            clapperPlayed = false,
            thirtySecondsPlayed = false
        )
    }

    private fun result(events: List<TimerEvent>) = TimerEngineResult(current, events)

    private fun event(
        type: TimerEventType,
        atMillis: Long,
        bellCount: Int = 0
    ) = TimerEvent(type, atMillis, bellCount)

    companion object {
        const val CLAPPER_OFFSET_MS = 11_000L
        private const val MAX_CATCH_UP_TRANSITIONS = 10_000

        // Bells tolerate a late delivery: with inexact alarms under Doze the
        // tick can arrive seconds late and the bell must still ring. Short
        // cues keep the strict bound so a multi-phase catch-up never replays
        // a burst of stale strikes.
        private const val MAX_BELL_LATENESS_MS = 3_000L
        private const val MAX_SHORT_CUE_LATENESS_MS = 1_000L

        /** Maximum accepted lateness before a cue is dropped instead of played. */
        fun cueLatenessLimitMillis(type: TimerEventType): Long = when (type) {
            TimerEventType.CLAPPER, TimerEventType.THIRTY_SECONDS -> MAX_SHORT_CUE_LATENESS_MS
            else -> MAX_BELL_LATENESS_MS
        }

        fun ceilSeconds(millis: Long): Int {
            if (millis <= 0L) return 0
            val seconds = millis / 1000L + if (millis % 1000L == 0L) 0L else 1L
            return seconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
    }
}
