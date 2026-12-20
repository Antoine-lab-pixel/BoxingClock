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
}
