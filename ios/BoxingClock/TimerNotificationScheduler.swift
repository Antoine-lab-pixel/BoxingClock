import Foundation
import UserNotifications

protocol TimerAlertScheduling: AnyObject {
    func requestAuthorization() async -> Bool
    func refresh(snapshot: TimerEngineSnapshot, nowMillis: Int64, isMuted: Bool) async
    func cancelSessionAlerts() async
}

final class NullAlertScheduler: TimerAlertScheduling {
    func requestAuthorization() async -> Bool { true }
    func refresh(snapshot: TimerEngineSnapshot, nowMillis: Int64, isMuted: Bool) async {}
    func cancelSessionAlerts() async {}
}

/// Best-effort background alerts using a rolling window of local notifications.
/// iOS does not run this refresh while the app remains backgrounded. The window
/// is therefore rebuilt on events and when the app becomes active again.
final class TimerNotificationScheduler: TimerAlertScheduling {
    private let center: UNUserNotificationCenter
    private let bundle: Bundle
    private let fileManager: FileManager
    private let identifierPrefix = "boxingclock.session."

    // A refresh can await the notification center while a newer refresh starts.
    // Generations make the newest request win and let stale tasks remove only
    // their own late additions instead of deleting the new session's alerts.
    private let generationLock = NSLock()
    private var generation = 0
    private let soundCopyLock = NSLock()

    // Granted authorization never regresses within a process, so cache it and
    // skip the redundant await on every window rebuild. A denial is not cached:
    // the user can grant access later in Settings and the next refresh must
    // pick that up.
    private var cachedAuthorization: Bool?

    init(
        center: UNUserNotificationCenter = .current(),
        bundle: Bundle = .main,
        fileManager: FileManager = .default
    ) {
        self.center = center
        self.bundle = bundle
        self.fileManager = fileManager
    }

    func requestAuthorization() async -> Bool {
        let settings = await center.notificationSettings()
        switch settings.authorizationStatus {
        case .authorized, .provisional, .ephemeral:
            return true
        case .notDetermined:
            do {
                return try await center.requestAuthorization(options: [.alert, .sound, .badge])
            } catch {
                return false
            }
        case .denied:
            return false
        @unknown default:
            return false
        }
    }

    func cancelSessionAlerts() async {
        let generation = beginRefresh()
        await removeAllSessionAlerts(generation: generation)
    }

    private func cachedRequestAuthorization() async -> Bool {
        generationLock.lock()
        let cached = cachedAuthorization
        generationLock.unlock()
        if let cached { return cached }
        let granted = await requestAuthorization()
        if granted {
            generationLock.lock()
            cachedAuthorization = true
            generationLock.unlock()
        }
        return granted
    }

    func refresh(snapshot: TimerEngineSnapshot, nowMillis: Int64, isMuted: Bool) async {
        let generation = beginRefresh()
        guard isCurrent(generation) else { return }
        await removeAllSessionAlerts(generation: generation)
        guard isCurrent(generation) else { return }
        guard !isMuted, snapshot.state.isRunning else { return }
        guard await cachedRequestAuthorization(), isCurrent(generation) else { return }

        // Simulate a copy so scheduling never mutates the live session.
        let engine = TimerEngine(settings: snapshot.settings)
        engine.restore(snapshot)
        var cursor = nowMillis
        var scheduledCount = 0
        var inspectedAlarms = 0

        // The alarm bound also covers silent configurations and notification
        // center failures, where scheduledCount alone would never advance.
        while scheduledCount < Self.maximumPendingNotifications,
              inspectedAlarms < Self.maximumInspectedAlarms {
            guard isCurrent(generation) else { return }
            guard let next = engine.nextAlarmMillis(nowMillis: cursor) else { break }
            let tickAt = max(next, cursor)
            let result = engine.tick(nowMillis: tickAt)
            inspectedAlarms += 1

            for event in result.events where event.atMillis > nowMillis && isAudible(event.type) {
                guard isCurrent(generation) else { return }
                let strikes: Int
                switch event.type {
                case .startBell, .endBell:
                    strikes = min(max(event.bellCount, 1), 5)
                default:
                    strikes = 1
                }

                for strike in 0..<strikes {
                    guard isCurrent(generation) else { return }
                    if scheduledCount >= Self.maximumPendingNotifications { break }
                    let atMillis = event.atMillis + Int64(strike) * Self.bellIntervalMillis
                    let request = makeRequest(
                        event: event,
                        atMillis: atMillis,
                        nowMillis: nowMillis,
                        strike: strike,
                        generation: generation
                    )
                    do {
                        try await center.add(request)
                        if !isCurrent(generation) {
                            center.removePendingNotificationRequests(withIdentifiers: [request.identifier])
                            return
                        }
                        scheduledCount += 1
                    } catch {
                        // A failed request must not prevent later alerts from
                        // being scheduled within the remaining window.
                        guard isCurrent(generation) else { return }
                    }
                }
            }

            guard engine.state.isRunning else { break }
            guard let following = engine.nextAlarmMillis(nowMillis: tickAt),
                  following > cursor else { break }
            cursor = following
        }
    }

    private func beginRefresh() -> Int {
        generationLock.lock()
        defer { generationLock.unlock() }
        generation += 1
        return generation
    }

    private func isCurrent(_ candidate: Int) -> Bool {
        generationLock.lock()
        defer { generationLock.unlock() }
        return candidate == generation && !Task.isCancelled
    }

    private func removeAllSessionAlerts(generation: Int) async {
        let requests = await center.pendingNotificationRequests()
        // The pending list was captured before this check. If a newer refresh
        // started meanwhile, it owns cancellation and this stale task must not
        // remove any of the newer requests.
        guard isCurrent(generation) else { return }
        let identifiers = requests
            .map(\.identifier)
            .filter { $0.hasPrefix(identifierPrefix) }
        center.removePendingNotificationRequests(withIdentifiers: identifiers)
    }

    private func isAudible(_ type: TimerEventType) -> Bool {
        switch type {
        case .startBell, .endBell, .clapper, .thirtySeconds, .endSession:
            true
        case .cancelPendingBells, .stopAllSounds:
            false
        }
    }

    private func makeRequest(
        event: TimerEvent,
        atMillis: Int64,
        nowMillis: Int64,
        strike: Int,
        generation: Int
    ) -> UNNotificationRequest {
        let content = UNMutableNotificationContent()
        content.title = "BoxingClock"
        content.body = body(for: event.type)
        content.sound = notificationSound(for: event.type)
        content.interruptionLevel = .active

        let interval = max(0.05, Double(atMillis - nowMillis) / 1_000.0)
        let trigger = UNTimeIntervalNotificationTrigger(timeInterval: interval, repeats: false)
        let identifier = "\(identifierPrefix)\(generation)-\(UUID().uuidString)-\(strike)"
        return UNNotificationRequest(identifier: identifier, content: content, trigger: trigger)
    }

    private func body(for type: TimerEventType) -> String {
        switch type {
        case .startBell: NSLocalizedString("notification.start", comment: "")
        case .endBell: NSLocalizedString("notification.end", comment: "")
        case .clapper: NSLocalizedString("notification.clapper", comment: "")
        case .thirtySeconds: NSLocalizedString("notification.thirty", comment: "")
        case .endSession: NSLocalizedString("notification.endSession", comment: "")
        case .cancelPendingBells, .stopAllSounds: ""
        }
    }

    /// Notification sounds must be CAF/AIFF/WAV and live in the app bundle or
    /// Library/Sounds. Copy the bundled CAF into Library/Sounds when needed;
    /// fall back to the system sound if the resource is unavailable.
    private func notificationSound(for type: TimerEventType) -> UNNotificationSound {
        let name: String
        switch type {
        case .startBell, .endBell: name = "bell"
        case .clapper: name = "clapper"
        case .thirtySeconds: name = "thirty_seconds"
        case .endSession: name = "end"
        case .cancelPendingBells, .stopAllSounds: return .default
        }

        let fileName = "\(name).caf"
        guard let source = bundle.url(
            forResource: name,
            withExtension: "caf",
            subdirectory: "Resources/NotificationSounds"
        ) ?? bundle.url(forResource: name, withExtension: "caf"),
              let library = fileManager.urls(for: .libraryDirectory, in: .userDomainMask).first else {
            return .default
        }

        let directory = library.appendingPathComponent("Sounds", isDirectory: true)
        let destination = directory.appendingPathComponent(fileName)
        soundCopyLock.lock()
        defer { soundCopyLock.unlock() }
        do {
            try fileManager.createDirectory(at: directory, withIntermediateDirectories: true)
            if !fileManager.fileExists(atPath: destination.path) {
                try fileManager.copyItem(at: source, to: destination)
            }
            return UNNotificationSound(named: UNNotificationSoundName(rawValue: fileName))
        } catch {
            return .default
        }
    }

    private static let maximumPendingNotifications = 64
    private static let maximumInspectedAlarms = 256
    private static let bellIntervalMillis: Int64 = 300
}
