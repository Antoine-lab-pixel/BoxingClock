# BoxingClock
Simple Boxing clock / timer app that emphasizes readability. Built with Kotlin and Jetpack Compose for Android — and ported to iOS with SwiftUI (see [ios/](ios/)).

## Features

- **Prep / Work / Rest** phases with configurable durations — prep and rest can be disabled with `0`; work must be at least 1 second
- **Unlimited or fixed rounds** (∞ mode supported)
- **3 preset slots** — switch instantly between training configurations
- **Audio cues** — bell at each phase transition (adjustable 1–5 strikes per preset, separately for round start and round end), clapper starting at 11s left so its sound ends at 10s, 30s reminder, end bell (each individually toggleable)
- **Alarm stream audio** — sounds stay audible even while music is playing
- **Bluetooth output** — when a Bluetooth speaker/headphones are connected, cues route through the media stream so they ring there instead of the phone speaker (Android forces the alarm stream to the speaker)
- **Mute/unmute** button on the main screen
- **Alarm volume** control in settings
- **Screen stays on** while the timer is running
- Portrait and landscape support with edge-to-edge UI

## Tech stack

- Kotlin + Jetpack Compose (Material3)
- MVVM — application-scoped `TimerSessionManager`, pure `TimerEngine` and `StateFlow`
- DataStore for persistent settings and SharedPreferences for snapshot recovery
- `MediaPlayer` with `USAGE_ALARM` audio attributes — switched to `USAGE_MEDIA` when a Bluetooth output is connected (see above)
- Minimum SDK 24 — Target SDK 36

## Background and screen locking

- **Android:** a foreground service, persistent notification and alarms keep the session alive, with a wake lock during audible cues. Exact alarms need the system permission; without it, the fallback is inexact and Doze delays are possible. A reboot or significant clock correction invalidates the restored snapshot.
- **iOS:** background alerts use a rolling window of at most **64 local notifications**. The window is rebuilt on events and when the app opens, not while it remains backgrounded. Once it is exhausted, later alerts are not guaranteed until the next opening; unlimited rounds cannot be covered indefinitely in one absence. The countdown is recalculated on return and missed alerts are not replayed. Delivery depends on notification permission, silent/DND settings and system load.

See [the functional rules](docs/timer-functional-rules.md) and [the device validation checklist](docs/validation-checklist.md) for the remaining real-device checks.

## Build

Open in Android Studio and run on a device or emulator. Run `./gradlew testDebugUnitTest lintDebug assembleDebug` for the Android checks and `swift test --package-path ios` for the pure Swift engine tests.

## iOS

The iOS port is a native SwiftUI app using the same timer rules (see [ios/README.md](ios/README.md)). It is built directly in Xcode for personal use and is not distributed on the App Store. Its rolling background-notification window has the limits described above.
