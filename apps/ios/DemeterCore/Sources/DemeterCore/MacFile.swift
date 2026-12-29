import CryptoKit
import Foundation

/// A Mac that says who it is. Nothing it sends is trusted until the person has compared `code`
/// with the one the Mac shows.
public struct MacPairing: Equatable, Sendable {
    public let name: String
    let bridgeId: String
    let publicKey: Data
    let keyId: String

    /// "7F3A 91C2 0B4D 88E1 5A2C 9D03 E6F7 1B28"
    public var code: String {
        stride(from: 0, to: keyId.count, by: 4).map { keyId.uppercased().dropFirst($0).prefix(4) }.joined(separator: " ")
    }
}

/// The one file the Mac helper leaves in the person's iCloud Drive: docs/bridge-protocol.md, with the
/// same rules as Android's BridgeProtocol.kt.
public struct MacFile {
    public static let name = "demeter-bridge.json"

    enum Problem: Error {
        case unreadable, otherVersion, noPairing, unknownMac, notSigned, setUpAgain, incomplete, alreadyRead, older, future

        var message: String {
            switch self {
            case .unreadable: "The file couldn't be read."
            case .otherVersion: "This version of Demeter can't read the file. Update Demeter or the Mac helper."
            case .noPairing: "The file doesn't say which Mac it is from. Update the Mac helper and set it up again."
            case .unknownMac: "It was signed by a Mac that isn't paired with this iPhone."
            case .notSigned: "Its signature doesn't match your paired Mac."
            case .setUpAgain: "The Mac helper was set up again. Turn off automatic updates here, then set them up again."
            case .incomplete: "The file is incomplete."
            case .alreadyRead, .older: "It isn't newer than the last one."
            case .future: "It is dated in the future. Check your Mac's clock."
            }
        }
    }

    /// What the Mac signed, checked.
    struct Contents {
        let seq: Int
        let issuedAt: Date
        let windows: [Window]
        let collectors: [Collector]
    }

    struct Collector: Decodable {
        let id: String
        let status: String
        let detail: String?
    }

    /// One limit as the Mac read it.
    struct Window: Decodable {
        let provider: Provider
        let source: MacSource
        let usedPercent: Double?
        let resetsAt: Date?
        let observedAt: Date

        private enum Key: String, CodingKey {
            case provider, collector, limitId, windowMinutes, usedPercent, resetsAt, observedAt
        }

        init(from decoder: Decoder) throws {
            let json = try decoder.container(keyedBy: Key.self)
            func valid<T>(_ value: T?, _ key: Key, _ isRight: (T) -> Bool) throws -> T? {
                if let value, !isRight(value) { throw DecodingError.dataCorruptedError(forKey: key, in: json, debugDescription: "Out of range") }
                return value
            }
            let name = try json.decode(String.self, forKey: .provider)
            guard let provider = Provider.allCases.first(where: { $0.rawValue.uppercased() == name }) else {
                throw DecodingError.dataCorruptedError(forKey: .provider, in: json, debugDescription: "Unknown tool")
            }
            self.provider = provider
            source = MacSource(
                provider: name, collector: try json.decode(String.self, forKey: .collector), limitId: try json.decode(String.self, forKey: .limitId),
                minutes: try valid(json.decodeIfPresent(Int.self, forKey: .windowMinutes), .windowMinutes) { $0 > 0 }
            )
            usedPercent = try valid(json.decodeIfPresent(Double.self, forKey: .usedPercent), .usedPercent, (0...100).contains)
            resetsAt = try valid(json.decodeIfPresent(Date.self, forKey: .resetsAt), .resetsAt) { $0.timeIntervalSince1970 > 0 }
            observedAt = try json.decode(Date.self, forKey: .observedAt)
        }
    }

    /// Whose key it says signed it. Only `open` proves that.
    let keyId: String
    /// Not signed, so it earns no trust. Nil when it is missing or doesn't fit its own key.
    let pairing: MacPairing?
    private let payload: Data
    private let signature: Data

    init(_ json: Data) throws(Problem) {
        struct Envelope: Decodable {
            let format: String
            let keyId, payload, sig: String?
            let pairing: Lenient<Pairing>?
        }
        struct Pairing: Decodable { let format, bridgeId, name, publicKey, keyId: String }

        guard let envelope = try? Self.decoder.decode(Envelope.self, from: json) else { throw .unreadable }
        guard envelope.format == "demeter.bridge/1" else { throw .otherVersion }
        guard let keyId = envelope.keyId, let payload = envelope.payload.flatMap({ Data(base64Encoded: $0) }),
              let signature = envelope.sig.flatMap({ Data(base64Encoded: $0) }) else { throw .unreadable }
        self.keyId = keyId
        self.payload = payload
        self.signature = signature
        pairing = envelope.pairing?.value.flatMap { said in
            guard said.format == "demeter.bridge.pairing/1", !said.name.trimmed.isEmpty, let key = Data(base64Encoded: said.publicKey),
                  (try? P256.Signing.PublicKey(derRepresentation: key)) != nil, Self.keyId(of: key) == said.keyId, said.keyId == keyId
            else { return nil }
            return MacPairing(name: said.name.trimmed, bridgeId: said.bridgeId, publicKey: key, keyId: said.keyId)
        }
    }

    static func keyId(of publicKey: Data) -> String {
        SHA256.hash(data: publicKey).prefix(16).map { String(format: "%02x", $0) }.joined()
    }

    /// What the file says, once it is sure to come from `mac` and to be newer than the last one.
    func open(from mac: PairedMac, now: Date) throws(Problem) -> Contents {
        struct Version: Decodable { let v: Int }
        struct Payload: Decodable {
            let bridgeId: String?
            let seq: Int?
            let issuedAt: Date?
            let windows: [Lenient<Window>]?
            let collectors: [Lenient<Collector>]?
        }

        guard keyId == mac.keyId else { throw .unknownMac }
        guard let key = try? P256.Signing.PublicKey(derRepresentation: mac.publicKey),
              let signature = try? P256.Signing.ECDSASignature(derRepresentation: signature),
              key.isValidSignature(signature, for: payload) else { throw .notSigned }

        // The version first: a newer file may not fit today's types at all.
        guard let version = try? Self.decoder.decode(Version.self, from: payload) else { throw .unreadable }
        guard version.v == 1 else { throw .otherVersion }
        guard let said = try? Self.decoder.decode(Payload.self, from: payload) else { throw .unreadable }
        guard said.bridgeId == mac.bridgeId else { throw .setUpAgain }
        guard let seq = said.seq, let issuedAt = said.issuedAt else { throw .incomplete }
        if seq == mac.lastSeq { throw .alreadyRead }
        if seq < mac.lastSeq { throw .older }
        if issuedAt > now + .day { throw .future }

        var seen: Set<String> = []
        return Contents(
            seq: seq, issuedAt: issuedAt,
            windows: (said.windows ?? []).compactMap(\.value).filter { seen.insert($0.source.key).inserted },
            collectors: (said.collectors ?? []).compactMap(\.value)
        )
    }

    private static var decoder: JSONDecoder {
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        decoder.dateDecodingStrategy = .secondsSince1970
        return decoder
    }

    /// One bad entry never sinks the rest.
    private struct Lenient<Value: Decodable>: Decodable {
        let value: Value?
        init(from decoder: Decoder) { value = try? Value(from: decoder) }
    }
}

/// Which of the Mac's limits a number belongs to.
struct MacSource: Codable, Equatable, Sendable {
    /// As the Mac writes it: "ANTHROPIC".
    let provider: String
    let collector: String
    let limitId: String
    let minutes: Int?

    /// Codex read from its log instead of from Codex itself is still the same limit.
    var tool: String { collector == "codex-rollout" ? "codex" : collector }

    var key: String { "\(provider)/\(tool)/\(limitId)/\(minutes.map(String.init) ?? "none")" }

    var kind: WindowKind {
        switch minutes ?? 0 {
        case 240...360: .session
        case 10_000...10_200: .weekly
        case 40_000...46_000: .monthly
        default: .custom
        }
    }

    /// The word that tells it apart from the tool's other limits of its length: Claude's "fable" week
    /// belongs to "Fable only". Nil when it has none.
    var ownName: String? {
        switch tool {
        case "antigravity": "Antigravity"
        case "claude": ["weekly", "session", "five_hour", "seven_day", "default"].contains(limitId) ? nil : limitId
        default: nil
        }
    }

    /// "Codex weekly", "Claude weekly (fable)", "Antigravity 5-hour"
    var label: String {
        let product = switch tool {
        case "codex": "Codex"
        case "claude": "Claude"
        case "antigravity": "Antigravity"
        default: Provider.allCases.first { $0.rawValue.uppercased() == provider }?.displayLabel ?? provider
        }
        let span = switch (kind, minutes) {
        case (.session, _): "5-hour"
        case (.weekly, _): "weekly"
        case (.monthly, _): "monthly"
        case (_, let minutes?): minutes % 60 == 0 ? "\(minutes / 60)-hour" : "\(minutes)-minute"
        default: "limit"
        }
        let isPlain = ["default", "codex", "session"].contains(limitId) || tool == "antigravity"
        return "\(product) \(span)" + (isPlain ? "" : " (\(limitId))")
    }
}
