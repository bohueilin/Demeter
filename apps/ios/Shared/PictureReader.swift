import DemeterCore
import Foundation
import ImageIO
import Vision

/// Reads the text in a picture, on the phone. The picture itself is never saved.
enum PictureReader {
    /// - Parameter known: when the picture was taken, if the caller knows and the file doesn't say.
    static func read(_ data: Data, known: ScreenImporter.Capture? = nil) async -> Picture {
        var request = RecognizeTextRequest()
        request.recognitionLanguages = [Locale.Language(identifier: "en-US")]
        request.usesLanguageCorrection = false // it "corrects" percentages and dates
        var found = try? await request.perform(on: data)
        // Vision's first request can fail where the next one works.
        if found == nil { found = try? await request.perform(on: data) }
        guard let found else { return .unreadable }
        let lines = found.compactMap { line -> OcrLine? in
            guard let text = line.topCandidates(1).first?.string else { return nil }
            let box = line.boundingBox.cgRect // from 0 to 1, starting at the bottom left
            return OcrLine(text, left: box.minX, top: 1 - box.maxY, right: box.maxX, bottom: 1 - box.minY)
        }
        // Without a date Demeter asks, because it can't tell how old the number is.
        return Picture(lines: lines, capture: capture(data) ?? known)
    }

    /// The date a picture's file says it was taken, as an iPhone writes into each screenshot.
    static func capture(_ data: Data) -> ScreenImporter.Capture? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let exif = properties[kCGImagePropertyExifDictionary] as? [CFString: Any],
              let taken = exif[kCGImagePropertyExifDateTimeOriginal] as? String else { return nil }
        let format = DateFormatter()
        format.locale = Locale(identifier: "en_US_POSIX")
        if let offset = exif[kCGImagePropertyExifOffsetTimeOriginal] as? String {
            format.dateFormat = "yyyy:MM:dd HH:mm:ssxxx"
            guard let at = format.date(from: taken + offset), let asGMT = format.date(from: taken + "+00:00") else { return nil }
            return .init(at: at, offset: Int(asGMT.timeIntervalSince(at)))
        }
        format.dateFormat = "yyyy:MM:dd HH:mm:ss"
        return format.date(from: taken).map { .init(at: $0) }
    }
}
