import Foundation

/// The three phases of a training session, mirroring the Android `Phase` enum.
enum Phase: String, Codable {
    case preparation
    case work
    case rest

    /// Short label used on the main screen (parity with Android).
    var title: String {
        switch self {
        case .preparation: "PREP"
        case .work: "WORK"
        case .rest: "REST"
        }
    }
}

/// One preset: the 10 configurable values, defaults identical to Android.
struct TimerSettings: Codable, Equatable {
    var preparationTime: Int = 10        // seconds
    var workTime: Int = 180              // 3 minutes
    var restTime: Int = 60               // 1 minute
    var rounds: Int = 3                  // 0 means infinite
    var bellEnabled: Bool = true
    var startBellCount: Int = 2        // bells when a round starts (prep/rest -> work), 1...5
    var endBellCount: Int = 3          // bells when a round ends (work -> rest), 1...5
    var endBellEnabled: Bool = true
    var clapperEnabled: Bool = true
    var thirtySecondsEnabled: Bool = true

}

extension TimerSettings {
    /// Keeps persisted or programmatically supplied settings within the rules
    /// supported by the timer. Work is mandatory; preparation and rest may be
    /// disabled with zero.
    func sanitized() -> TimerSettings {
        var copy = self
        copy.preparationTime = max(0, copy.preparationTime)
        copy.workTime = max(1, copy.workTime)
        copy.restTime = max(0, copy.restTime)
        copy.rounds = min(max(copy.rounds, 0), 20)
        copy.startBellCount = min(max(copy.startBellCount, 1), 5)
        copy.endBellCount = min(max(copy.endBellCount, 1), 5)
        return copy
    }

    /// Initial snapshot, skipping a disabled preparation phase.
    func initialTimerState() -> TimerState {
        let settings = sanitized()
        let hasPreparation = settings.preparationTime > 0
        let duration = hasPreparation ? settings.preparationTime : settings.workTime
        return TimerState(
            currentPhase: hasPreparation ? .preparation : .work,
            timeRemaining: duration,
            totalPhaseTime: duration,
            currentRound: 0,
            isRunning: false,
            hasStarted: false
        )
    }
}

/// Tolerant decoding (extension, so the memberwise init is preserved):
/// presets saved before the bell counts existed have no such keys — fall
/// back to the defaults instead of failing the whole decode (and resetting
/// every preset to defaults).
extension TimerSettings {
    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let defaults = TimerSettings()
        preparationTime = try container.decodeIfPresent(Int.self, forKey: .preparationTime) ?? defaults.preparationTime
        workTime = try container.decodeIfPresent(Int.self, forKey: .workTime) ?? defaults.workTime
        restTime = try container.decodeIfPresent(Int.self, forKey: .restTime) ?? defaults.restTime
        rounds = try container.decodeIfPresent(Int.self, forKey: .rounds) ?? defaults.rounds
        bellEnabled = try container.decodeIfPresent(Bool.self, forKey: .bellEnabled) ?? defaults.bellEnabled
        startBellCount = min(max(try container.decodeIfPresent(Int.self, forKey: .startBellCount) ?? defaults.startBellCount, 1), 5)
        endBellCount = min(max(try container.decodeIfPresent(Int.self, forKey: .endBellCount) ?? defaults.endBellCount, 1), 5)
        endBellEnabled = try container.decodeIfPresent(Bool.self, forKey: .endBellEnabled) ?? defaults.endBellEnabled
        clapperEnabled = try container.decodeIfPresent(Bool.self, forKey: .clapperEnabled) ?? defaults.clapperEnabled
        thirtySecondsEnabled = try container.decodeIfPresent(Bool.self, forKey: .thirtySecondsEnabled) ?? defaults.thirtySecondsEnabled
    }
}

/// Snapshot of the timer, mirroring the Android `TimerState`.
struct TimerState: Equatable, Codable {
    var currentPhase: Phase = .preparation
    var timeRemaining: Int = 10
    var totalPhaseTime: Int = 10         // total duration of the current phase
    var currentRound: Int = 0
    var isRunning: Bool = false
    var hasStarted: Bool = false

    /// `X / N`, or just `X` when rounds is infinite — parity with Android.
    func roundLabel(totalRounds: Int) -> String {
        totalRounds > 0 ? "\(currentRound) / \(totalRounds)" : "\(currentRound)"
    }
}