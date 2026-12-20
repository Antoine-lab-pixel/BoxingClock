import Foundation

/// Events emitted by the pure timer engine. Audio is deliberately not owned here.
enum TimerEventType: Equatable {
    case startBell
    case endBell
    case clapper
    case thirtySeconds
    case endSession
    case cancelPendingBells
    case stopAllSounds
}

struct TimerEvent: Equatable {
    let type: TimerEventType
    let atMillis: Int64
    let bellCount: Int

    init(type: TimerEventType, atMillis: Int64, bellCount: Int = 0) {
        self.type = type
        self.atMillis = atMillis
        self.bellCount = bellCount
    }
}

struct TimerEngineSnapshot: Equatable, Codable {
    var settings: TimerSettings
    var state: TimerState
    var deadlineMillis: Int64?
    var remainingMillis: Int64
    var clapperPlayed: Bool
    var thirtySecondsPlayed: Bool
}

struct TimerEngineResult {
    let snapshot: TimerEngineSnapshot
    let events: [TimerEvent]
}

/// Pure phase machine. Callers provide a monotonic timestamp in milliseconds;
/// no wall-clock or platform timer is used here.
final class TimerEngine {
    private(set) var current: TimerEngineSnapshot

    init(settings: TimerSettings) {
        current = Self.initialSnapshot(settings)
    }

    var state: TimerState { current.state }
    var deadlineMillis: Int64? { current.deadlineMillis }

    /// Next phase boundary or pending sound cue that should wake the caller.
    func nextAlarmMillis(nowMillis: Int64) -> Int64? {
        guard current.state.isRunning, let phaseDeadline = current.deadlineMillis else {
            return nil
        }
        var candidate = phaseDeadline

        if current.state.currentPhase == .work {
            if current.settings.clapperEnabled, !current.clapperPlayed {
                let cue = phaseDeadline - Self.clapperOffsetMillis
                if cue > nowMillis, cue < candidate { candidate = cue }
            }
            if current.settings.thirtySecondsEnabled,
               !current.thirtySecondsPlayed,
               current.state.totalPhaseTime > 30 {
                let cue = phaseDeadline - 30_000
                if cue > nowMillis, cue < candidate { candidate = cue }
            }
        }
        return candidate
    }

    func reset(_ newSettings: TimerSettings? = nil, nowMillis: Int64 = 0) -> TimerEngineResult {
        current = Self.initialSnapshot(newSettings ?? current.settings)
        return result([event(.stopAllSounds, at: nowMillis)])
    }

    /// Restores a snapshot after validating its settings and remaining time.
    func restore(_ snapshot: TimerEngineSnapshot) {
        current = snapshot
        current.settings = snapshot.settings.sanitized()
        current.remainingMillis = max(0, snapshot.remainingMillis)
    }

    func start(nowMillis: Int64) -> TimerEngineResult {
        guard !current.state.isRunning else { return result([]) }

        var events: [TimerEvent] = []
        let isFirstWorkStart = !current.state.hasStarted
            && current.state.currentPhase == .work
            && current.state.currentRound == 0

        if isFirstWorkStart {
            current.state.currentRound = 1
            current.clapperPlayed = false
            current.thirtySecondsPlayed = false
            if current.settings.bellEnabled {
                events.append(event(.startBell, at: nowMillis, count: current.settings.startBellCount))
            }
        }

        let remaining = max(0, current.remainingMillis)
        if remaining == 0 {
            current.state.isRunning = true
            current.state.hasStarted = true
            current.deadlineMillis = nowMillis
            current.remainingMillis = 0
            let tickResult = tick(nowMillis: nowMillis)
            return result(events + tickResult.events)
        }

        current.state.isRunning = true
        current.state.hasStarted = true
        current.state.timeRemaining = Self.ceilSeconds(remaining)
        current.deadlineMillis = nowMillis + remaining
        current.remainingMillis = remaining
        return result(events)
    }

    func pause(nowMillis: Int64) -> TimerEngineResult {
        guard current.state.isRunning else { return result([]) }

        let remaining = max(0, (current.deadlineMillis ?? (nowMillis + current.remainingMillis)) - nowMillis)
        current.state.isRunning = false
        current.state.timeRemaining = Self.ceilSeconds(remaining)
        current.deadlineMillis = nil
        current.remainingMillis = remaining
        return result([event(.cancelPendingBells, at: nowMillis)])
    }

    func tick(nowMillis: Int64) -> TimerEngineResult {
        guard current.state.isRunning, let initialDeadline = current.deadlineMillis else {
            return result([])
        }
        var events: [TimerEvent] = []

        if nowMillis < initialDeadline {
            let remaining = initialDeadline - nowMillis
            let previousSeconds = current.state.timeRemaining
            let newSeconds = Self.ceilSeconds(remaining)
            events.append(contentsOf: cueEvents(previous: previousSeconds, new: newSeconds, deadline: initialDeadline))
            current.state.timeRemaining = newSeconds
            current.remainingMillis = remaining
            return result(events)
        }

        // Catch up from the old deadlines rather than from "now". This keeps
        // the session accurate after a late tick or a background interruption.
        var transitions = 0
        while current.state.isRunning,
              let deadline = current.deadlineMillis,
              nowMillis >= deadline,
              transitions < Self.maxCatchUpTransitions {
            events.append(contentsOf: advancePhase(at: deadline))
            transitions += 1
        }

        // A malicious/restored timestamp must not lock the engine in an
        // effectively infinite catch-up loop. Normal sessions never hit this.
        if current.state.isRunning,
           let deadline = current.deadlineMillis,
           nowMillis >= deadline {
            let duration = Int64(max(1, current.state.totalPhaseTime)) * 1_000
            current.deadlineMillis = nowMillis + duration
            current.remainingMillis = duration
        }

        if current.state.isRunning, let deadline = current.deadlineMillis {
            let remaining = max(0, deadline - nowMillis)
            let previousSeconds = current.state.timeRemaining
            let newSeconds = Self.ceilSeconds(remaining)
            events.append(contentsOf: cueEvents(previous: previousSeconds, new: newSeconds, deadline: deadline))
            current.state.timeRemaining = newSeconds
            current.remainingMillis = remaining
        }
        return result(events)
    }

    private func advancePhase(at atMillis: Int64) -> [TimerEvent] {
        let settings = current.settings
        let phase = current.state.currentPhase
        let round = current.state.currentRound
        var events: [TimerEvent] = []

        switch phase {
        case .preparation:
            if settings.bellEnabled {
                events.append(event(.startBell, at: atMillis, count: settings.startBellCount))
            }
            enterPhase(.work, round: 1, durationSeconds: settings.workTime, at: atMillis)

        case .work:
            let totalRounds = settings.rounds == 0 ? Int.max : settings.rounds
            if round < totalRounds {
                if settings.bellEnabled {
                    events.append(event(.endBell, at: atMillis, count: settings.endBellCount))
                }
                if settings.restTime > 0 {
                    enterPhase(.rest, round: round, durationSeconds: settings.restTime, at: atMillis)
                } else {
                    // With no rest, the end-of-round cue also marks the
                    // immediate next start; do not stack a second sequence.
                    enterPhase(.work, round: round + 1, durationSeconds: settings.workTime, at: atMillis)
                }
            } else {
                current = Self.initialSnapshot(settings)
                events.append(event(.stopAllSounds, at: atMillis))
                if settings.endBellEnabled {
                    events.append(event(.endSession, at: atMillis))
                }
            }

        case .rest:
            if settings.bellEnabled {
                events.append(event(.startBell, at: atMillis, count: settings.startBellCount))
            }
            enterPhase(.work, round: round + 1, durationSeconds: settings.workTime, at: atMillis)
        }
        return events
    }

    private func enterPhase(_ phase: Phase, round: Int, durationSeconds: Int, at atMillis: Int64) {
        let duration = max(1, durationSeconds)
        let durationMillis = Int64(duration) * 1_000
        current.state.currentPhase = phase
        current.state.currentRound = round
        current.state.timeRemaining = duration
        current.state.totalPhaseTime = duration
        current.state.isRunning = true
        current.state.hasStarted = true
        current.deadlineMillis = atMillis + durationMillis
        current.remainingMillis = durationMillis
        current.clapperPlayed = false
        current.thirtySecondsPlayed = false
    }

    private func cueEvents(previous: Int, new: Int, deadline: Int64) -> [TimerEvent] {
        guard current.state.currentPhase == .work else { return [] }

        let settings = current.settings
        var events: [TimerEvent] = []
        var clapperPlayed = current.clapperPlayed
        var thirtySecondsPlayed = current.thirtySecondsPlayed

        // Intentional offset: the clapper starts at 11s and its sound ends at
        // 10s. Do not change this threshold to 10s.
        if settings.clapperEnabled,
           !clapperPlayed,
           previous > 11,
           new <= 11 {
            events.append(event(.clapper, at: deadline - Self.clapperOffsetMillis))
            clapperPlayed = true
        }
        if settings.thirtySecondsEnabled,
           !thirtySecondsPlayed,
           current.state.totalPhaseTime > 30,
           previous > 30,
           new <= 30 {
            events.append(event(.thirtySeconds, at: deadline - 30_000))
            thirtySecondsPlayed = true
        }

        current.clapperPlayed = clapperPlayed
        current.thirtySecondsPlayed = thirtySecondsPlayed
        return events
    }

    private static func initialSnapshot(_ settings: TimerSettings) -> TimerEngineSnapshot {
        let sanitized = settings.sanitized()
        let state = sanitized.initialTimerState()
        return TimerEngineSnapshot(
            settings: sanitized,
            state: state,
            deadlineMillis: nil,
            remainingMillis: Int64(state.totalPhaseTime) * 1_000,
            clapperPlayed: false,
            thirtySecondsPlayed: false
        )
    }

    private func result(_ events: [TimerEvent]) -> TimerEngineResult {
        TimerEngineResult(snapshot: current, events: events)
    }

    private func event(_ type: TimerEventType, at atMillis: Int64, count: Int = 0) -> TimerEvent {
        TimerEvent(type: type, atMillis: atMillis, bellCount: count)
    }

    static func ceilSeconds(_ millis: Int64) -> Int {
        guard millis > 0 else { return 0 }
        let seconds = millis / 1_000 + (millis % 1_000 == 0 ? 0 : 1)
        return Int(min(seconds, Int64(Int.max)))
    }

    // Bells tolerate a late delivery: with inexact background delivery the
    // tick can arrive seconds late and the bell must still ring. Short cues
    // keep the strict bound so a multi-phase catch-up never replays a burst
    // of stale strikes.
    private static let maxBellLatenessMillis: Int64 = 3_000
    private static let maxShortCueLatenessMillis: Int64 = 1_000

    /// Maximum accepted lateness before a cue is dropped instead of played.
    static func cueLatenessLimitMillis(for type: TimerEventType) -> Int64 {
        switch type {
        case .clapper, .thirtySeconds: return maxShortCueLatenessMillis
        default: return maxBellLatenessMillis
        }
    }

    private static let maxCatchUpTransitions = 10_000
    private static let clapperOffsetMillis: Int64 = 11_000
}
