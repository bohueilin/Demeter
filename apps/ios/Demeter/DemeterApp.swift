import SwiftUI
import UserNotifications

@main
struct DemeterApp: App {
    @UIApplicationDelegateAdaptor private var delegate: AppDelegate

    var body: some Scene {
        WindowGroup {
            RootView().environment(AppModel.shared)
        }
        .backgroundTask(.appRefresh(MacFolder.refreshTask)) { await AppModel.shared.readMac() }
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {

    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        // Before launch ends, or the tap that opened Demeter is missed.
        UNUserNotificationCenter.current().delegate = self
        return true
    }

    /// Reminders show while Demeter is open, too.
    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter, willPresent notification: UNNotification,
        withCompletionHandler done: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        done([.banner, .list, .sound])
    }

    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
        withCompletionHandler done: @escaping () -> Void
    ) {
        if let tool = response.notification.request.content.userInfo[Reminders.toolKey] as? String {
            Task { @MainActor in AppModel.shared.openTool(tool) }
        }
        done()
    }
}
