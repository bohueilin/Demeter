import DemeterCore
import UserNotifications

/// Hands Demeter's reminders to iOS. What they say and when they come is decided in DemeterCore.
enum Reminders {
    /// Which tool a reminder is about, so tapping it opens that tool.
    static let toolKey = "tool"

    static func permission() async -> UNAuthorizationStatus {
        await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
    }

    /// Makes the waiting notifications exactly these.
    static func replaceWaiting(with wanted: [PendingNotification]) async {
        let center = UNUserNotificationCenter.current()
        let waiting = await center.pendingNotificationRequests().map(\.identifier)
        center.removePendingNotificationRequests(withIdentifiers: Array(Set(waiting).subtracting(wanted.map(\.id))))
        for reminder in wanted {
            // iOS may have suspended Demeter in this loop, and hours may have passed since.
            if Task.isCancelled { return }
            if reminder.fireDate <= .now { continue }
            let content = UNMutableNotificationContent()
            content.title = reminder.title
            content.body = reminder.body
            content.sound = .default
            content.threadIdentifier = reminder.accountId
            content.userInfo = [toolKey: reminder.accountId]
            // An interval, not a clock time: it stays right when the person travels.
            let trigger = UNTimeIntervalNotificationTrigger(timeInterval: max(1, reminder.fireDate.timeIntervalSinceNow), repeats: false)
            // Fails only without permission, and then there is nothing to show.
            try? await center.add(UNNotificationRequest(identifier: reminder.id, content: content, trigger: trigger))
        }
    }

    static func sendTest() async {
        let content = UNMutableNotificationContent()
        content.title = "Reminders work"
        content.body = "Demeter tells you like this before a limit resets."
        content.sound = .default
        try? await UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "test", content: content, trigger: nil))
    }
}
