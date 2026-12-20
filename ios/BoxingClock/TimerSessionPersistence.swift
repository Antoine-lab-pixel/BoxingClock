import Foundation

struct StoredTimerSession: Codable {
    let snapshot: TimerEngineSnapshot
    let selectedPreset: Int
    let isMuted: Bool
    let savedAtMillis: Int64
    let savedWallClockMillis: Int64
}

/// Persists enough state to recover after process death. A clock discontinuity
/// (reboot or a significant wall-clock correction) invalidates the session
/// instead of risking a misleading countdown.
final class TimerSessionPersistence {
    private let defaults: UserDefaults
    private let key = "boxingclock.session.v1"

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    func save(
        snapshot: TimerEngineSnapshot,
        selectedPreset: Int,
        isMuted: Bool,
        nowMillis: Int64
    ) {
        let stored = StoredTimerSession(
            snapshot: snapshot,
            selectedPreset: selectedPreset,
            isMuted: isMuted,
            savedAtMillis: nowMillis,
            savedWallClockMillis: Self.wallClockMillis()
        )
        if let data = try? JSONEncoder().encode(stored) {
            defaults.set(data, forKey: key)
        }
    }

    func load(nowMillis: Int64) -> StoredTimerSession? {
        guard let data = defaults.data(forKey: key) else { return nil }
        guard let stored = try? JSONDecoder().decode(StoredTimerSession.self, from: data) else {
            // A snapshot that cannot be parsed must not linger: drop it.
            clear()
            return nil
        }

        let monotonicDelta = nowMillis - stored.savedAtMillis
        let wallDelta = Self.wallClockMillis() - stored.savedWallClockMillis
        let clockDiscontinuity = monotonicDelta < 0
            || wallDelta < -5_000
            || abs(wallDelta - monotonicDelta) > 5_000
        if clockDiscontinuity {
            clear()
            return nil
        }
        return stored
    }

    func clear() {
        defaults.removeObject(forKey: key)
    }

    private static func wallClockMillis() -> Int64 {
        Int64(Date().timeIntervalSince1970 * 1_000)
    }
}
