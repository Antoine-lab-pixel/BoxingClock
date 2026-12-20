import Foundation
import Observation

/// Main-thread confined SwiftUI wrapper around the pure monotonic `TimerEngine`.
/// The engine owns phase/deadline rules; this class owns observation and audio.
@Observable
final class TimerViewModel {

    // MARK: - Presets & settings

    private(set) var selectedPreset: Int = 0
    private(set) var allPresets: [TimerSettings] = Array(repeating: TimerSettings(), count: 3)
    private(set) var settings: TimerSettings = TimerSettings()

    // MARK: - Timer state

    private(set) var timerState: TimerState = TimerState()
    private(set) var isMuted: Bool = false

    /// In-app alarm volume (0.0–1.0), persisted and pushed to the player.
    /// Never touches the system volume — the closest iOS equivalent of the
    /// Android alarm-stream volume setting.
    var alarmVolume: Float = 1.0 {
        didSet {
            presetStore.saveAlarmVolume(alarmVolume)
            soundPlayer.volume = alarmVolume
        }
    }

    // MARK: - Dependencies

    private let soundPlayer: SoundPlaying
    private let presetStore: PresetStoring
    private let alertScheduler: TimerAlertScheduling
    private let sessionPersistence: TimerSessionPersistence?
    private let engine: TimerEngine
    private var lastPersistenceAt: Int64?
    private var alertRefreshTask: Task<Void, Never>?

    // MARK: - Tick engine

    private var tickTimer: Timer?

    // MARK: - Init

    init(soundPlayer: SoundPlaying = NullSoundPlayer(),
         presetStore: PresetStoring = InMemoryPresetStore(),
         alertScheduler: TimerAlertScheduling = NullAlertScheduler(),
         sessionPersistence: TimerSessionPersistence? = nil) {
        self.soundPlayer = soundPlayer
        self.presetStore = presetStore
        self.alertScheduler = alertScheduler
        self.sessionPersistence = sessionPersistence
        self.engine = TimerEngine(settings: TimerSettings())

        let loadedPresets = presetStore.loadPresets().map { $0.sanitized() }
        let presets = loadedPresets.count == 3
            ? loadedPresets
            : Array(repeating: TimerSettings(), count: 3)
        let selected = min(max(presetStore.loadSelectedPreset(), 0), presets.count - 1)
        allPresets = presets
        selectedPreset = selected
        settings = presets[selected]
        alarmVolume = presetStore.loadAlarmVolume()
        soundPlayer.volume = alarmVolume

        let restored = sessionPersistence?.load(nowMillis: nowMillis())
        if let restored, restored.snapshot.state.isRunning || restored.snapshot.state.hasStarted {
            engine.restore(restored.snapshot)
            selectedPreset = min(max(restored.selectedPreset, 0), presets.count - 1)
            isMuted = restored.isMuted
            settings = engine.current.settings
            timerState = engine.current.state
            if engine.state.isRunning {
                applyResult(engine.tick(nowMillis: nowMillis()))
                if engine.state.isRunning { startTicking() }
            } else {
                refreshBackgroundAlerts()
            }
        } else {
            resetEngine(presets[selected])
        }
    }

    // MARK: - Presets

    func selectPreset(_ index: Int) {
        guard allPresets.indices.contains(index) else { return }
        selectedPreset = index
        presetStore.saveSelectedPreset(index)
        resetEngine(allPresets[index])
    }

    func updateSettings(_ newSettings: TimerSettings) {
        let index = selectedPreset
        guard allPresets.indices.contains(index) else { return }
        let sanitized = newSettings.sanitized()
        allPresets[index] = sanitized
        presetStore.savePreset(sanitized, at: index)
        resetEngine(sanitized)
    }

    // MARK: - Mute

    func toggleMute() {
        isMuted.toggle()
        if isMuted {
            soundPlayer.stopAll()
        }
        sessionPersistence?.save(
            snapshot: engine.current,
            selectedPreset: selectedPreset,
            isMuted: isMuted,
            nowMillis: nowMillis()
        )
        refreshBackgroundAlerts()
    }

    // MARK: - Timer control

    func startTimer() {
        guard !engine.state.isRunning else { return }
        applyResult(engine.start(nowMillis: nowMillis()))
        if engine.state.isRunning {
            startTicking()
        }
    }

    func pauseTimer() {
        applyResult(engine.pause(nowMillis: nowMillis()))
        stopTicking()
    }

    func resetTimer() {
        resetEngine(settings)
    }

    private func resetEngine(_ newSettings: TimerSettings) {
        stopTicking()
        applyResult(engine.reset(newSettings, nowMillis: nowMillis()))
    }

    // MARK: - Application lifecycle

    /// Stop only the UI ticker. The monotonic engine deadline remains active
    /// and the already scheduled notifications continue to cover the window.
    func appDidEnterBackground() {
        sessionPersistence?.save(
            snapshot: engine.current,
            selectedPreset: selectedPreset,
            isMuted: isMuted,
            nowMillis: nowMillis()
        )
        refreshBackgroundAlerts()
        stopTicking()
    }

    /// Catch up from the absolute deadline, then rebuild the rolling window.
    func appDidBecomeActive() {
        applyResult(engine.tick(nowMillis: nowMillis()))
        if engine.state.isRunning {
            startTicking()
        }
        refreshBackgroundAlerts()
    }

    func refreshBackgroundAlerts() {
        alertRefreshTask?.cancel()
        let snapshot = engine.current
        let now = nowMillis()
        let muted = isMuted
        alertRefreshTask = Task {
            await alertScheduler.refresh(snapshot: snapshot, nowMillis: now, isMuted: muted)
        }
    }

    // MARK: - Tick

    private func startTicking() {
        stopTicking()
        guard engine.state.isRunning else { return }
        tickTimer = Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { [weak self] _ in
            self?.tick()
        }
    }

    private func stopTicking() {
        tickTimer?.invalidate()
        tickTimer = nil
    }

    private func tick() {
        applyResult(engine.tick(nowMillis: nowMillis()))
        if !engine.state.isRunning {
            stopTicking()
        }
    }

    private func applyResult(_ result: TimerEngineResult) {
        let previousState = timerState
        settings = result.snapshot.settings
        timerState = result.snapshot.state
        let now = nowMillis()

        for event in result.events {
            switch event.type {
            case .stopAllSounds:
                soundPlayer.stopAll()
            case .cancelPendingBells:
                soundPlayer.cancelPendingBells()
            case .startBell, .endBell:
                if shouldPlayCue(event, now: now) {
                    soundPlayer.playBell(count: event.bellCount)
                }
            case .clapper:
                if shouldPlayCue(event, now: now) {
                    soundPlayer.playClapper()
                }
            case .thirtySeconds:
                if shouldPlayCue(event, now: now) {
                    soundPlayer.playThirtySeconds()
                }
            case .endSession:
                if shouldPlayCue(event, now: now) {
                    soundPlayer.playEndRounds()
                }
            }
        }

        persistResult(result, now: now)
        let shouldRefresh = !result.events.isEmpty
            || previousState.isRunning != result.snapshot.state.isRunning
            || previousState.currentPhase != result.snapshot.state.currentPhase
            || previousState.currentRound != result.snapshot.state.currentRound
        if shouldRefresh {
            refreshBackgroundAlerts()
        }
    }

    private func persistResult(_ result: TimerEngineResult, now: Int64) {
        guard let sessionPersistence else { return }
        let lastSave = lastPersistenceAt
        if !result.events.isEmpty
            || !result.snapshot.state.isRunning
            || lastSave == nil
            || now - (lastSave ?? now) >= 1_000 {
            sessionPersistence.save(
                snapshot: result.snapshot,
                selectedPreset: selectedPreset,
                isMuted: isMuted,
                nowMillis: now
            )
            lastPersistenceAt = now
        }
    }

    /// Suppress stale cues when a late tick catches up several phases.
    /// Bells keep a wider tolerance so a late background delivery still rings.
    private func shouldPlayCue(_ event: TimerEvent, now: Int64) -> Bool {
        !isMuted && now - event.atMillis <= TimerEngine.cueLatenessLimitMillis(for: event.type)
    }

    private func nowMillis() -> Int64 {
        MonotonicClock.milliseconds
    }

    deinit {
        stopTicking()
    }
}
