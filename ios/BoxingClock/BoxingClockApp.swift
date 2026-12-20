import SwiftUI
import UIKit

@main
struct BoxingClockApp: App {
    @Environment(\.scenePhase) private var scenePhase

    // Shared across screens and lifecycle transitions. Notifications cover a
    // rolling window while the UI ticker is stopped in the background.
    @State private var viewModel = TimerViewModel(
        soundPlayer: AlarmSoundPlayer(),
        presetStore: UserDefaultsPresetStore(),
        alertScheduler: TimerNotificationScheduler(),
        sessionPersistence: TimerSessionPersistence()
    )

    var body: some Scene {
        WindowGroup {
            NavigationStack {
                MainScreen(viewModel: viewModel)
            }
            .onChange(of: scenePhase) { _, phase in
                switch phase {
                case .active:
                    viewModel.appDidBecomeActive()
                case .background:
                    viewModel.appDidEnterBackground()
                default:
                    break
                }
            }
            .onChange(of: viewModel.timerState.isRunning) { _, isRunning in
                UIApplication.shared.isIdleTimerDisabled = isRunning
            }
            .onAppear {
                // onChange does not fire for a session restored as already running.
                UIApplication.shared.isIdleTimerDisabled = viewModel.timerState.isRunning
                viewModel.appDidBecomeActive()
            }
        }
    }
}
