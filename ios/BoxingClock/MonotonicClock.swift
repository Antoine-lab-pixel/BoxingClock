import Darwin
import Foundation

/// Absolute monotonic milliseconds, including device sleep and process restarts.
/// The Mach timebase conversion is required because tick units vary by hardware.
enum MonotonicClock {
    private static let timebase: mach_timebase_info_data_t = {
        var info = mach_timebase_info_data_t()
        mach_timebase_info(&info)
        return info
    }()

    static var milliseconds: Int64 {
        let ticks = mach_continuous_time()
        let numerator = UInt64(timebase.numer)
        let denominator = UInt64(timebase.denom)
        // Avoid overflowing ticks * numerator on long-running devices.
        let whole = ticks / denominator
        let remainder = ticks % denominator
        let nanoseconds = whole * numerator + (remainder * numerator) / denominator
        return Int64(nanoseconds / 1_000_000)
    }
}
