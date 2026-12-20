package com.antoinelabpixel.boxingclock

import com.antoinelabpixel.boxingclock.model.Phase
import com.antoinelabpixel.boxingclock.model.TimerEngine
import com.antoinelabpixel.boxingclock.model.TimerEventType
import com.antoinelabpixel.boxingclock.model.TimerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerEngineTest {

    @Test
    fun zeroPreparationStartsWorkAtRoundOne() {
        val engine = TimerEngine(
            TimerSettings(
                preparationTime = 0,
                workTime = 60,
                restTime = 30,
                startBellCount = 2
            )
        )

        val result = engine.start(1_000L)

        assertEquals(Phase.WORK, result.snapshot.state.currentPhase)
        assertEquals(1, result.snapshot.state.currentRound)
        assertEquals(60, result.snapshot.state.timeRemaining)
        assertEquals(61_000L, result.snapshot.deadlineMillis)
        assertTrue(result.snapshot.state.isRunning)
        assertTrue(result.snapshot.state.hasStarted)
        val startBell = result.events.single { it.type == TimerEventType.START_BELL }
        assertEquals(2, startBell.bellCount)
        assertEquals(1_000L, startBell.atMillis)
    }

    @Test
    fun zeroRestSkipsRestAndFinishesAfterLastRound() {
        val engine = TimerEngine(
            TimerSettings(
                preparationTime = 0,
                workTime = 10,
                restTime = 0,
                rounds = 3,
                bellEnabled = false
            )
        )
        engine.start(0L)

        val secondRound = engine.tick(10_000L)
        assertEquals(Phase.WORK, secondRound.snapshot.state.currentPhase)
        assertEquals(2, secondRound.snapshot.state.currentRound)
        assertEquals(20_000L, secondRound.snapshot.deadlineMillis)

        val thirdRound = engine.tick(20_000L)
        assertEquals(Phase.WORK, thirdRound.snapshot.state.currentPhase)
        assertEquals(3, thirdRound.snapshot.state.currentRound)

        val finished = engine.tick(30_000L)
        assertFalse(finished.snapshot.state.isRunning)
        assertFalse(finished.snapshot.state.hasStarted)
        assertEquals(0, finished.snapshot.state.currentRound)
        assertTrue(finished.events.any { it.type == TimerEventType.STOP_ALL_SOUNDS })
        assertTrue(finished.events.any { it.type == TimerEventType.END_SESSION })
    }

    @Test
    fun pauseResumePreservesFractionalRemainingTime() {
        val engine = TimerEngine(
            TimerSettings(
                preparationTime = 0,
                workTime = 10,
                restTime = 5,
                bellEnabled = false
            )
        )
        engine.start(0L)
        engine.tick(2_500L)

        val paused = engine.pause(2_500L)
        assertEquals(7_500L, paused.snapshot.remainingMillis)
        assertEquals(8, paused.snapshot.state.timeRemaining)
        assertFalse(paused.snapshot.state.isRunning)
        assertTrue(paused.events.any { it.type == TimerEventType.CANCEL_PENDING_BELLS })

        val resumed = engine.start(5_000L)
        assertEquals(12_500L, resumed.snapshot.deadlineMillis)

        val rest = engine.tick(12_500L)
        assertEquals(Phase.REST, rest.snapshot.state.currentPhase)
        assertEquals(5, rest.snapshot.state.timeRemaining)
    }

    @Test
    fun lateTickCatchesUpFromOriginalDeadlines() {
        val engine = TimerEngine(
            TimerSettings(
                preparationTime = 0,
                workTime = 10,
                restTime = 5,
                rounds = 2,
                bellEnabled = false,
                endBellEnabled = false
            )
        )
        engine.start(0L)

        val result = engine.tick(16_000L)

        assertEquals(Phase.WORK, result.snapshot.state.currentPhase)
        assertEquals(2, result.snapshot.state.currentRound)
        assertEquals(25_000L, result.snapshot.deadlineMillis)
        assertEquals(9, result.snapshot.state.timeRemaining)
        assertEquals(9_000L, result.snapshot.remainingMillis)
    }

    @Test
    fun clapperKeepsIntentionalElevenSecondOffset() {
        val engine = TimerEngine(
            TimerSettings(
                preparationTime = 0,
                workTime = 20,
                restTime = 5,
                bellEnabled = false,
                clapperEnabled = true,
                thirtySecondsEnabled = false
            )
        )
        engine.start(0L)

        val result = engine.tick(9_000L)

        val clapper = result.events.single { it.type == TimerEventType.CLAPPER }
        assertEquals(9_000L, clapper.atMillis)
        assertEquals(11, result.snapshot.state.timeRemaining)
        assertTrue(result.snapshot.clapperPlayed)
        assertTrue(engine.tick(9_500L).events.none { it.type == TimerEventType.CLAPPER })
    }

    @Test
    fun resetStopsAudioAndRestoresInitialSnapshot() {
        val engine = TimerEngine(
            TimerSettings(preparationTime = 0, workTime = 10, restTime = 0)
        )
        engine.start(0L)

        val result = engine.reset(nowMillis = 5_000L)

        assertEquals(Phase.WORK, result.snapshot.state.currentPhase)
        assertEquals(0, result.snapshot.state.currentRound)
        assertFalse(result.snapshot.state.isRunning)
        assertFalse(result.snapshot.state.hasStarted)
        assertEquals(10_000L, result.snapshot.remainingMillis)
        assertEquals(TimerEventType.STOP_ALL_SOUNDS, result.events.single().type)
    }

    @Test
    fun nextAlarmUsesCueDeadlinesBeforePhaseDeadline() {
        val engine = TimerEngine(
            TimerSettings(
                preparationTime = 0,
                workTime = 60,
                restTime = 30,
                bellEnabled = false,
                clapperEnabled = true,
                thirtySecondsEnabled = true
            )
        )
        engine.start(0L)

        assertEquals(30_000L, engine.nextAlarmMillis(0L))
        engine.tick(30_000L)
        assertEquals(49_000L, engine.nextAlarmMillis(30_000L))
        engine.tick(49_000L)
        assertEquals(60_000L, engine.nextAlarmMillis(49_000L))
    }

    @Test
    fun snapshotCanBeRestoredWithoutChangingTheDeadline() {
        val engine = TimerEngine(
            TimerSettings(preparationTime = 0, workTime = 30, restTime = 5)
        )
        engine.start(1_000L)
        engine.tick(4_000L)
        val snapshot = engine.current

        val restored = TimerEngine(TimerSettings())
        restored.restore(snapshot)

        assertEquals(snapshot, restored.current)
        assertEquals(snapshot.deadlineMillis, restored.deadlineMillis)
    }
}
