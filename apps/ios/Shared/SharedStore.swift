import DemeterCore
import Foundation

/// The one file the app, the widget and the share extension all read and write.
enum SharedStore {
    static let store = DemeterStore(url: folder.appending(path: "demeter.json"))

    private static let folder: URL = {
        #if DEBUG
        // Tests and previews run on a folder of their own, never on real numbers.
        if let path = ProcessInfo.processInfo.environment["DEMETER_DATA_DIR"] { return URL(filePath: path) }
        #endif
        guard let group = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.com.demeter.app") else {
            fatalError("The App Group group.com.demeter.app is missing from this target's signing.")
        }
        return group
    }()
}
