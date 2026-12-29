import DemeterCore
import ImageIO
import UIKit
import UniformTypeIdentifiers

/// One picture another app shared.
enum SharedPicture {
    @MainActor static func read(_ item: NSItemProvider) async -> DemeterCore.Picture {
        guard let data = await load(item) else { return .unreadable }
        // When the file itself doesn't say, its name may: "Screenshot 2026-11-30 10-15-00".
        let named = item.suggestedName.flatMap { ScreenImporter.namedTime($0) }.map { ScreenImporter.Capture(at: $0) }
        return await PictureReader.read(autoreleasepool { shrunk(data) }, known: PictureReader.capture(data) ?? named)
    }

    /// Apps share a picture as a file, as data or, right after taking a screenshot, as an image.
    @MainActor private static func load(_ item: NSItemProvider) async -> Data? {
        await withCheckedContinuation { done in
            item.loadItem(forTypeIdentifier: UTType.image.identifier) { shared, _ in
                let data: Data? = switch shared {
                case let file as URL: try? Data(contentsOf: file, options: .mappedIfSafe)
                case let data as Data: data
                case let image as UIImage: image.pngData()
                default: nil
                }
                done.resume(returning: data)
            }
        }
    }

    /// iOS ends an extension that uses about 120 MB, and a camera picture can take more than that
    /// opened in full. Screenshots are smaller than this and stay as they are. The limit is on the
    /// whole picture, not its longest side, so the text of a tall page keeps its size.
    static func shrunk(_ data: Data) -> Data {
        let mostPixels = 7_000_000.0
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let size = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = size[kCGImagePropertyPixelWidth] as? Double, let height = size[kCGImagePropertyPixelHeight] as? Double,
              width * height > mostPixels,
              let small = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                  kCGImageSourceCreateThumbnailFromImageAlways: true,
                  kCGImageSourceCreateThumbnailWithTransform: true,
                  kCGImageSourceThumbnailMaxPixelSize: Int(max(width, height) * (mostPixels / (width * height)).squareRoot()),
              ] as CFDictionary)
        else { return data }
        return UIImage(cgImage: small).jpegData(compressionQuality: 0.9) ?? data
    }
}
