import Foundation

/// The four alarm sounds of the app, plus the in-app volume knob.
/// Previews and tests use the null player.
protocol SoundPlaying: AnyObject {
    /// Playback volume, 0.0–1.0 — never the system volume.
    var volume: Float { get set }

    /// Strike the bell `count` times (round-start / round-end sequences).
    func playBell(count: Int)
    func playClapper()
    func playThirtySeconds()
    func playEndRounds()

    /// Cancels strikes that have not started yet, leaving current ring(s) alone.
    func cancelPendingBells()

    /// Immediately stops all current sounds and cancels all pending strikes.
    func stopAll()
}

/// No-op player — used in previews and tests, and before the audio layer
/// exists. Volume is accepted and ignored.
final class NullSoundPlayer: SoundPlaying {
    var volume: Float = 1.0

    func playBell(count: Int) {}
    func playClapper() {}
    func playThirtySeconds() {}
    func playEndRounds() {}
    func cancelPendingBells() {}
    func stopAll() {}
}
