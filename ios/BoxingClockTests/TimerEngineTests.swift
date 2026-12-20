import XCTest
@testable import BoxingClockCore

final class TimerEngineTests: XCTestCase {
    func testZeroPreparationStartsWorkAtRoundOne() {
        let engine = TimerEngine(settings: TimerSettings(
            preparationTime: 0,
            workTime: 60,
            restTime: 30,
            startBellCount: 2
        ))

        let result = engine.start(nowMillis: 1_000)

        XCTAssertEqual(result.snapshot.state.currentPhase, .work)
        XCTAssertEqual(result.snapshot.state.currentRound, 1)
        XCTAssertEqual(result.snapshot.state.timeRemaining, 60)
        XCTAssertEqual(result.snapshot.deadlineMillis, 61_000)
        XCTAssertTrue(result.snapshot.state.isRunning)
        XCTAssertTrue(result.snapshot.state.hasStarted)
        let bell = result.events.first { $0.type == .startBell }
        XCTAssertEqual(bell?.bellCount, 2)
        XCTAssertEqual(bell?.atMillis, 1_000)
    }

    func testZeroRestSkipsRestAndFinishesAfterLastRound() {
        let engine = TimerEngine(settings: TimerSettings(
            preparationTime: 0,
            workTime: 10,
            restTime: 0,
            rounds: 3,
            bellEnabled: false
        ))
        engine.start(nowMillis: 0)

        let second = engine.tick(nowMillis: 10_000)
        XCTAssertEqual(second.snapshot.state.currentPhase, .work)
        XCTAssertEqual(second.snapshot.state.currentRound, 2)
        XCTAssertEqual(second.snapshot.deadlineMillis, 20_000)

        let third = engine.tick(nowMillis: 20_000)
        XCTAssertEqual(third.snapshot.state.currentRound, 3)

        let finished = engine.tick(nowMillis: 30_000)
        XCTAssertFalse(finished.snapshot.state.isRunning)
        XCTAssertFalse(finished.snapshot.state.hasStarted)
        XCTAssertEqual(finished.snapshot.state.currentRound, 0)
        XCTAssertTrue(finished.events.contains { $0.type == .stopAllSounds })
        XCTAssertTrue(finished.events.contains { $0.type == .endSession })
    }

    func testPauseResumePreservesFractionalRemainingTime() {
        let engine = TimerEngine(settings: TimerSettings(
            preparationTime: 0,
            workTime: 10,
            restTime: 5,
            bellEnabled: false
        ))
        engine.start(nowMillis: 0)
        engine.tick(nowMillis: 2_500)

        let paused = engine.pause(nowMillis: 2_500)
        XCTAssertEqual(paused.snapshot.remainingMillis, 7_500)
        XCTAssertEqual(paused.snapshot.state.timeRemaining, 8)
        XCTAssertFalse(paused.snapshot.state.isRunning)

        let resumed = engine.start(nowMillis: 5_000)
        XCTAssertEqual(resumed.snapshot.deadlineMillis, 12_500)
        let rest = engine.tick(nowMillis: 12_500)
        XCTAssertEqual(rest.snapshot.state.currentPhase, .rest)
        XCTAssertEqual(rest.snapshot.state.timeRemaining, 5)
    }

    func testLateTickCatchesUpFromOriginalDeadlines() {
        let engine = TimerEngine(settings: TimerSettings(
            preparationTime: 0,
            workTime: 10,
            restTime: 5,
            rounds: 2,
            bellEnabled: false,
            endBellEnabled: false
        ))
        engine.start(nowMillis: 0)

        let result = engine.tick(nowMillis: 16_000)

        XCTAssertEqual(result.snapshot.state.currentPhase, .work)
        XCTAssertEqual(result.snapshot.state.currentRound, 2)
        XCTAssertEqual(result.snapshot.deadlineMillis, 25_000)
        XCTAssertEqual(result.snapshot.state.timeRemaining, 9)
        XCTAssertEqual(result.snapshot.remainingMillis, 9_000)
    }

    func testClapperAndNextAlarmKeepIntentionalOffsets() {
        let engine = TimerEngine(settings: TimerSettings(
            preparationTime: 0,
            workTime: 60,
            restTime: 30,
            bellEnabled: false,
            clapperEnabled: true,
            thirtySecondsEnabled: true
        ))
        engine.start(nowMillis: 0)

        XCTAssertEqual(engine.nextAlarmMillis(nowMillis: 0), 30_000)
        let thirty = engine.tick(nowMillis: 30_000)
        XCTAssertTrue(thirty.events.contains { $0.type == .thirtySeconds })
        XCTAssertEqual(engine.nextAlarmMillis(nowMillis: 30_000), 49_000)

        let clapper = engine.tick(nowMillis: 49_000)
        XCTAssertEqual(clapper.events.first { $0.type == .clapper }?.atMillis, 49_000)
        XCTAssertEqual(engine.nextAlarmMillis(nowMillis: 49_000), 60_000)
    }

    func testSnapshotCanBeRestoredWithoutChangingDeadline() {
        let engine = TimerEngine(settings: TimerSettings(
            preparationTime: 0,
            workTime: 30,
            restTime: 5
        ))
        engine.start(nowMillis: 1_000)
        engine.tick(nowMillis: 4_000)
        let snapshot = engine.current

        let restored = TimerEngine(settings: TimerSettings())
        restored.restore(snapshot)

        XCTAssertEqual(restored.current, snapshot)
        XCTAssertEqual(restored.deadlineMillis, snapshot.deadlineMillis)
    }

    func testZeroRoundsRunsInfiniteRoundsWithoutSessionEnd() {
        let engine = TimerEngine(settings: TimerSettings(
            preparationTime: 0,
            workTime: 2,
            restTime: 0,
            rounds: 0,
            bellEnabled: false
        ))
        engine.start(nowMillis: 0)

        var latest = engine.tick(nowMillis: 2_000)
        var now: Int64 = 2_000
        for _ in 0..<50 {
            now += 2_000
            latest = engine.tick(nowMillis: now)
        }

        XCTAssertEqual(latest.snapshot.state.currentRound, 52)
        XCTAssertTrue(latest.snapshot.state.isRunning)
        XCTAssertFalse(latest.events.contains { $0.type == .endSession })
    }

    func testThirtySecondsCueIsSkippedWhenWorkIsShort() {
        let engine = TimerEngine(settings: TimerSettings(
            preparationTime: 0,
            workTime: 30,
            restTime: 0,
            rounds: 2,
            bellEnabled: false,
            clapperEnabled: true,
            thirtySecondsEnabled: true
        ))
        engine.start(nowMillis: 0)

        let result = engine.tick(nowMillis: 20_000)

        XCTAssertFalse(result.events.contains { $0.type == .thirtySeconds })
    }

    func testClapperIsSkippedWhenWorkIsShort() {
        let engine = TimerEngine(settings: TimerSettings(
            preparationTime: 0,
            workTime: 11,
            restTime: 0,
            rounds: 2,
            bellEnabled: false,
            clapperEnabled: true
        ))
        engine.start(nowMillis: 0)

        let result = engine.tick(nowMillis: 5_000)

        XCTAssertFalse(result.events.contains { $0.type == .clapper })
    }

    func testEndBellDisabledSuppressesSessionEndBell() {
        let engine = TimerEngine(settings: TimerSettings(
            preparationTime: 0,
            workTime: 5,
            restTime: 0,
            rounds: 1,
            bellEnabled: false,
            endBellEnabled: false
        ))
        engine.start(nowMillis: 0)

        let finished = engine.tick(nowMillis: 5_000)

        XCTAssertTrue(finished.events.contains { $0.type == .stopAllSounds })
        XCTAssertFalse(finished.events.contains { $0.type == .endSession })
    }

    func testCatchUpIsCappedAndResynchronizesInsteadOfLoopingForever() {
        let engine = TimerEngine(settings: TimerSettings(
            preparationTime: 0,
            workTime: 1,
            restTime: 0,
            rounds: 0,
            bellEnabled: false
        ))
        engine.start(nowMillis: 0)

        // 20,000 s late: far beyond maxCatchUpTransitions one-second phases.
        let result = engine.tick(nowMillis: 20_000_000)

        XCTAssertTrue(result.snapshot.state.isRunning)
        XCTAssertTrue(result.snapshot.state.currentRound <= 10_001)
        XCTAssertTrue((result.snapshot.deadlineMillis ?? 0) > 20_000_000)
    }

    func testLateBellStillEmittedWithinToleranceButOldCatchUpBellsAreNot() {
        let engine = TimerEngine(settings: TimerSettings(
            preparationTime: 0,
            workTime: 10,
            restTime: 5,
            rounds: 2,
            endBellEnabled: false
        ))
        engine.start(nowMillis: 0)

        // 2 s late: within the bell tolerance, the end-of-round bell keeps
        // its original timestamp so the view model can still ring it.
        let late = engine.tick(nowMillis: 12_000)
        let bell = late.events.first { $0.type == .endBell }
        XCTAssertEqual(bell?.atMillis, 10_000)

        // Multi-phase catch-up: the first round's bell is far in the past and
        // must be droppable by the lateness rule.
        let engine2 = TimerEngine(settings: TimerSettings(
            preparationTime: 0,
            workTime: 10,
            restTime: 5,
            rounds: 2,
            endBellEnabled: false
        ))
        engine2.start(nowMillis: 0)
        let caughtUp = engine2.tick(nowMillis: 25_000)
        let staleBell = caughtUp.events.first { $0.type == .endBell }
        XCTAssertEqual(staleBell?.atMillis, 10_000)
        if let atMillis = staleBell?.atMillis {
            XCTAssertTrue(25_000 - atMillis >
                TimerEngine.cueLatenessLimitMillis(for: .endBell))
        }
    }

    func testBellsTolerateMoreLatenessThanShortCues() {
        XCTAssertEqual(TimerEngine.cueLatenessLimitMillis(for: .startBell), 3_000)
        XCTAssertEqual(TimerEngine.cueLatenessLimitMillis(for: .endBell), 3_000)
        XCTAssertEqual(TimerEngine.cueLatenessLimitMillis(for: .endSession), 3_000)
        XCTAssertEqual(TimerEngine.cueLatenessLimitMillis(for: .clapper), 1_000)
        XCTAssertEqual(TimerEngine.cueLatenessLimitMillis(for: .thirtySeconds), 1_000)
    }
}
