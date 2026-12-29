import CryptoKit
import Foundation
import Testing
@testable import DemeterCore

private let now = at("2026-12-28T20:00:00Z") // a Monday

/// A Mac made up here, with a key of its own.
private struct FakeMac {
    let key = P256.Signing.PrivateKey()
    var bridgeId = "mac-1"

    /// One of the Mac's limits, as it writes them.
    static func limit(
        _ provider: String, _ collector: String, _ limitId: String, _ minutes: Any = 10080, used: Any = 30,
        resetsAt: Date? = now + days(3), read: Date = now - 300
    ) -> [String: Any] {
        [
            "provider": provider, "collector": collector, "limit_id": limitId, "window_minutes": minutes, "used_percent": used,
            "resets_at": resetsAt.map { $0.timeIntervalSince1970 } ?? NSNull(), "observed_at": read.timeIntervalSince1970,
            "plan": NSNull(), "feed": "f", "feed_basis": "documented",
        ]
    }

    func file(
        _ seq: Int, _ limits: [[String: Any]] = [codex()], v: Int = 1, issuedAt: Date = now, pairing: Bool = true, signedBy other: P256.Signing.PrivateKey? = nil,
        tools: [[String: Any]] = [["id": "codex", "status": "ok", "detail": NSNull()]]
    ) -> Data {
        let payload = json([
            "v": v, "bridge_id": bridgeId, "seq": seq, "issued_at": issuedAt.timeIntervalSince1970, "windows": limits, "collectors": tools,
        ])
        let publicKey = key.publicKey.derRepresentation
        var file: [String: Any] = [
            "format": "demeter.bridge/1", "key_id": MacFile.keyId(of: publicKey), "payload": payload.base64EncodedString(),
            "sig": try! (other ?? key).signature(for: payload).derRepresentation.base64EncodedString(),
        ]
        if pairing {
            file["pairing"] = [
                "format": "demeter.bridge.pairing/1", "bridge_id": bridgeId, "name": "Mac mini", "public_key": publicKey.base64EncodedString(),
                "key_id": MacFile.keyId(of: publicKey), "created_at": 1_795_900_000,
            ]
        }
        return json(file)
    }
}

private func json(_ value: Any) -> Data { try! JSONSerialization.data(withJSONObject: value) }
private func changing(_ file: Data, _ change: (inout [String: Any]) -> Void) -> Data {
    var values = try! JSONSerialization.jsonObject(with: file) as! [String: Any]
    change(&values)
    return json(values)
}

private func codex(_ used: Any = 30, resetsAt: Date? = now + days(3), read: Date = now - minutes(5)) -> [String: Any] {
    FakeMac.limit("OPENAI", "codex", "codex", used: used, resetsAt: resetsAt, read: read)
}
private func claude(_ limitId: String, used: Any = 30, _ minutes: Int = 10080) -> [String: Any] {
    FakeMac.limit("ANTHROPIC", "claude", limitId, minutes, used: used)
}
private func antigravity() -> [String: Any] { FakeMac.limit("GOOGLE", "antigravity", "gemini") }

struct MacUpdatesTests {
    private var data = DemeterData()
    private let mac = FakeMac()

    private func limits(_ provider: Provider) -> [UsageWindow] {
        let ids = data.accounts.filter { $0.provider == provider }.map(\.id)
        return data.windowStates(zone: .gmt).map(\.window).filter { ids.contains($0.accountId) }.sorted { $0.label < $1.label }
    }

    @discardableResult
    private mutating func read(_ file: Data, at time: Date = now) -> MacReading { data.readMacFile(file, now: time, zone: .gmt) }

    private mutating func pair(_ mac: FakeMac) throws {
        guard case .newMac(let pairing) = read(mac.file(1)) else { throw CocoaError(.featureUnsupported) }
        data.pairMac(pairing, now: now)
    }

    private mutating func addLimit(
        _ provider: Provider, _ label: String, _ kind: WindowKind = .weekly, left: Int = 50, read: Date = now - days(1), id: String? = nil
    ) -> UsageWindow {
        let limit = UsageWindow(
            accountId: id ?? data.accounts.first { $0.provider == provider }?.id ?? data.addAccount(provider, name: provider.displayLabel, now: now)!,
            label: label, kind: kind, capacity: .known(remainingPercent: left), resetAt: now + days(2), observedAt: read, source: .screenshot
        )
        data.record(limit, now: now, zone: .gmt)
        return limit
    }

    /// A refused file leaves everything but the note about it as it was.
    private mutating func expectRefused(_ file: Data, _ why: MacFile.Problem, at time: Date = now) {
        let before = data
        #expect(read(file, at: time) == .refused(why.message))
        #expect(data.readings == before.readings)
        #expect(data.accounts == before.accounts)
        #expect(data.mac?.lastSeq == before.mac?.lastSeq)
        #expect(data.mac?.refusal == (before.mac == nil ? nil : why.message))
    }

    // MARK: Trust

    @Test("a file written by the real Mac helper: compare the code, then its numbers come in")
    mutating func realFile() throws {
        let file = Data(realMacFile.utf8), later = epoch(1_798_519_300)
        guard case .newMac(let pairing) = read(file, at: later) else { Issue.record("no pairing"); return }
        #expect(pairing.code == "F6BA ABEE F8EA 71AA 6C09 4B30 3879 23B2")
        #expect(pairing.name == "Example Mac")
        #expect(data == DemeterData()) // nothing before the person agrees
        data.pairMac(pairing, now: later)
        #expect(read(file, at: later) == .updated)

        #expect(limits(.openai).map(\.label) == ["Codex weekly"])
        #expect(limits(.openai).single.percentLeft == 83)
        #expect(limits(.openai).single.observedAt == epoch(1_798_519_258))
        #expect(limits(.anthropic).map(\.label) == ["Claude 5-hour", "Claude weekly (all models)", "Claude weekly (fable)"])
        #expect(limits(.anthropic).map(\.percentLeft) == [58, 34, 0])
        // Dated when the Mac read them, three hours before it wrote the file.
        #expect(limits(.anthropic).allSatisfy { $0.observedAt == epoch(1_798_508_463) && $0.source == .mac })
        #expect(limits(.google).map(\.label) == ["Antigravity 5-hour", "Antigravity weekly"])
        #expect(limits(.google).map(\.resetAt) == [nil, epoch(1_798_951_263)])
        #expect(data.mac?.tools.map(\.readAt) == [epoch(1_798_519_258), epoch(1_798_508_463), epoch(1_798_508_463)])
    }

    @Test("the pairing earns no trust: it must fit its own key and the file's")
    mutating func pairingIsChecked() {
        let stranger = FakeMac()
        for file in [
            mac.file(1, pairing: false),
            changing(mac.file(1)) { $0["pairing"] = "?" },
            changing(mac.file(1)) { var p = $0["pairing"] as! [String: Any]; p["public_key"] = stranger.key.publicKey.derRepresentation.base64EncodedString(); $0["pairing"] = p },
            changing(mac.file(1)) { $0["pairing"] = (try! JSONSerialization.jsonObject(with: stranger.file(1)) as! [String: Any])["pairing"] },
        ] {
            #expect(read(file) == .refused(MacFile.Problem.noPairing.message))
            #expect(data == DemeterData())
        }
    }

    @Test("a file signed with another key, or changed after it was signed, changes no number")
    mutating func notSigned() throws {
        try pair(mac)
        read(mac.file(1))
        expectRefused(mac.file(2, [codex(90)], signedBy: P256.Signing.PrivateKey()), .notSigned)
        let other = try JSONSerialization.jsonObject(with: mac.file(2, [codex(90)])) as! [String: Any]
        expectRefused(changing(mac.file(3)) { $0["payload"] = other["payload"] }, .notSigned)
        expectRefused(changing(mac.file(3)) { $0["sig"] = "AAAA" }, .notSigned)
        expectRefused(FakeMac().file(9, pairing: false), .unknownMac)
        // The Mac's name isn't signed, so changing it changes nothing.
        #expect(read(changing(mac.file(4, [codex(40)])) { $0["pairing"] = ["name": "Other"] }) == .updated)
    }

    @Test("the same file again is nothing new, and an older one is refused")
    mutating func sequence() throws {
        try pair(mac)
        #expect(read(mac.file(5)) == .updated)
        let before = data
        #expect(read(mac.file(5)) == .nothingNew)
        #expect(read(mac.file(5, [codex(90, read: now)])) == .nothingNew)
        #expect(data == before)
        expectRefused(mac.file(4, [codex(90, read: now)]), .older)
        let notes = data.history.count
        read(mac.file(4))
        #expect(data.history.count == notes) // noted once
        read(mac.file(5))
        #expect(data.mac?.refusal == nil)
    }

    @Test("files from the future, of another version, or that can't be read")
    mutating func otherRefusals() throws {
        try pair(mac)
        expectRefused(mac.file(2, issuedAt: now + hours(25)), .future)
        expectRefused(mac.file(2, v: 2), .otherVersion)
        expectRefused(changing(mac.file(2)) { $0["format"] = "demeter.bridge/2" }, .otherVersion)
        expectRefused(Data("{".utf8), .unreadable)
        expectRefused(Data(), .unreadable)
        var again = mac
        again.bridgeId = "mac-2"
        expectRefused(again.file(2), .setUpAgain)
        #expect(read(mac.file(2, issuedAt: now + hours(23))) == .updated)
        #expect(data.mac?.lastFileAt == now) // a fast clock doesn't hide a later silence
    }

    @Test("a new key asks for its code again, keeps the limits where they are, and counts from the start")
    mutating func newPairing() throws {
        try pair(mac)
        read(mac.file(50))
        let limit = limits(.openai).single
        let next = FakeMac(bridgeId: "mac-2")
        guard case .newMac(let pairing) = read(next.file(1, [codex(60, read: now)])) else { Issue.record("not offered"); return }
        #expect(limits(.openai) == [limit])
        #expect(data.mac?.refusal == nil)
        data.pairMac(pairing, now: now)
        #expect(read(next.file(1, [codex(60, read: now)])) == .updated)
        #expect(limits(.openai).single.id == limit.id)
        #expect(limits(.openai).single.percentLeft == 40)
        expectRefused(mac.file(51, pairing: false), .unknownMac)
    }

    @Test("one bad entry is left out, the rest count")
    mutating func badEntries() throws {
        try pair(mac)
        let bad = [
            FakeMac.limit("NEWCO", "codex", "x"), codex("lots"), codex(140), FakeMac.limit("OPENAI", "codex", "y", 10.5),
            FakeMac.limit("OPENAI", "codex", "z", 0),
        ]
        #expect(read(mac.file(2, bad + [claude("all models")])) == .updated)
        #expect(data.accounts.map(\.provider) == [.anthropic])
        #expect(limits(.anthropic).count == 1)
    }

    // MARK: Where numbers go

    @Test("limits from screenshots are found by name, or as the only one of their length")
    mutating func placedOnExisting() throws {
        let all = addLimit(.anthropic, "All models"), fable = addLimit(.anthropic, "Fable only")
        let session = addLimit(.anthropic, "Current session", .session)
        let weekly = addLimit(.openai, "Weekly usage limit")
        try pair(mac)
        read(mac.file(1, [claude("fable", used: 10), claude("all models", used: 20), claude("session", used: 40, 300), codex(30)]))
        let left = Dictionary(uniqueKeysWithValues: (limits(.anthropic) + limits(.openai)).map { ($0.id, $0.percentLeft) })
        #expect(left == [all.id: 80, fable.id: 90, session.id: 60, weekly.id: 70])
        #expect(limits(.anthropic).map(\.label) == ["All models", "Current session", "Fable only"]) // the names stay
    }

    @Test("with any doubt a number gets a limit of its own")
    mutating func placedOnNew() throws {
        _ = addLimit(.anthropic, "Weekly limit") // could be either of the Mac's two
        _ = addLimit(.google, "Weekly limit") // the Gemini app's, not Antigravity's
        _ = addLimit(.openai, "One")
        _ = addLimit(.openai, "Two")
        try pair(mac)
        read(mac.file(1, [claude("all models"), claude("fable"), antigravity(), codex()]))
        #expect(limits(.anthropic).map(\.label) == ["Claude weekly (all models)", "Claude weekly (fable)", "Weekly limit"])
        #expect(limits(.google).map(\.label) == ["Antigravity weekly", "Weekly limit"])
        #expect(limits(.openai).map(\.label) == ["Codex weekly", "One", "Two"])
        #expect((limits(.anthropic) + limits(.google)).filter { $0.label == "Weekly limit" }.allSatisfy { $0.percentLeft == 50 })
    }

    @Test("with two accounts of a tool, neither one's own limit is overwritten, also once one is gone")
    mutating func twoAccounts() throws {
        let personal = addLimit(.openai, "Weekly usage limit", left: 20)
        let work = data.addAccount(.openai, name: "Work", now: now)!
        _ = addLimit(.openai, "Weekly usage limit", left: 80, id: work)
        try pair(mac)
        read(mac.file(1, [codex(19)]))
        #expect(limits(.openai).map(\.percentLeft).sorted { $0! < $1! } == [20, 80, 81])
        data.deleteAccount(personal.accountId, now: now)
        read(mac.file(2, [codex(77, read: now)]))
        #expect(limits(.openai).map(\.label) == ["Codex weekly", "Weekly usage limit"])
        #expect(limits(.openai).map(\.percentLeft) == [23, 80])
    }

    @Test("a limit of an unusual length never replaces another")
    mutating func unusualLength() throws {
        _ = addLimit(.openai, "GPT-5 messages (3-hour)", .custom)
        try pair(mac)
        read(mac.file(1, [FakeMac.limit("OPENAI", "codex", "codex", 1440)]))
        #expect(limits(.openai).map(\.label) == ["Codex 24-hour", "GPT-5 messages (3-hour)"])
    }

    @Test("a Mac whose clock runs ahead doesn't make its old reading beat a newer number")
    mutating func clockAhead() throws {
        try pair(mac)
        let limit = addLimit(.openai, "Weekly usage limit", read: now - minutes(15))
        read(mac.file(1, [codex(10, read: now + minutes(45))], issuedAt: now + hours(2)))
        #expect(limits(.openai).single.id == limit.id && limits(.openai).single.percentLeft == 50)
    }

    @Test("two of the Mac's limits never share one, and Codex's log updates the same limit as Codex")
    mutating func oneEach() throws {
        _ = addLimit(.openai, "Weekly usage limit")
        try pair(mac)
        read(mac.file(1))
        read(mac.file(2, [FakeMac.limit("OPENAI", "codex", "codex_other")]))
        read(mac.file(3, [FakeMac.limit("OPENAI", "codex-rollout", "codex", used: 77, read: now)]))
        #expect(limits(.openai).map(\.label) == ["Codex weekly (codex_other)", "Weekly usage limit"])
        #expect(limits(.openai).map(\.percentLeft) == [70, 23])
    }

    @Test("real numbers from the Mac replace an example's")
    mutating func samples() throws {
        data.addSamples(now: now)
        try pair(mac)
        read(mac.file(1))
        #expect(data.accounts.first { $0.provider == .openai }?.nickname == "ChatGPT")
        #expect(limits(.openai).map(\.label) == ["Codex weekly"])
    }

    @Test("a limit or tool the person removed stays removed, until they add the tool again")
    mutating func removed() throws {
        try pair(mac)
        read(mac.file(1, [codex(), claude("fable"), claude("all models")]))
        data.deleteWindow(limits(.anthropic).first { $0.label.has("fable") }!.id, now: now)
        data.deleteAccount(limits(.openai).single.accountId, now: now)
        #expect(read(mac.file(2, [codex(50, read: now), claude("fable", used: 50), FakeMac.limit("OPENAI", "codex", "codex", 300)])) == .nothingNew)
        #expect(limits(.anthropic).map(\.label) == ["Claude weekly (all models)"])
        #expect(limits(.openai).isEmpty && data.accounts.count == 1)

        data.addTools([.openai], now: now)
        read(mac.file(3, [codex(60, read: now)]))
        #expect(limits(.openai).single.percentLeft == 40)
    }

    // MARK: Which number counts

    @Test("a newer screenshot wins over the Mac's older reading, and updates the limit the Mac made")
    mutating func newerScreenshot() throws {
        try pair(mac)
        read(mac.file(1, [claude("all models"), claude("fable"), claude("session", 300)]))
        let ids = Set(limits(.anthropic).map(\.id))
        let picture = Picture(lines: Screens.claude, capture: .init(at: now))
        #expect(data.savePictures([picture], now: now, zone: .gmt).saved.count == 1)
        #expect(Set(limits(.anthropic).map(\.id)) == ids)
        #expect(limits(.anthropic).map(\.label) == ["All models", "Current session", "Fable only"])
        let shown = limits(.anthropic)
        #expect(read(mac.file(2, [claude("all models", used: 99)])) == .nothingNew)
        #expect(limits(.anthropic) == shown)
        #expect(data.mac?.lastSeq == 2)
    }

    @Test("undoing the picture that made a limit lets the Mac bring it")
    mutating func undonePicture() throws {
        let id = data.savePictures([Picture(lines: Screens.claude, capture: .init(at: now))], now: now, zone: .gmt).saved.single.importId
        try pair(mac)
        read(mac.file(1, [claude("all models")])) // older than the picture
        data.undoImport(id, now: now)
        #expect(limits(.anthropic).isEmpty)
        read(mac.file(2, [claude("all models")]))
        #expect(limits(.anthropic).map(\.label) == ["Claude weekly (all models)"])
    }

    @Test("a number read after its own reset is from the cycle before")
    mutating func endedCycle() throws {
        try pair(mac)
        #expect(read(mac.file(1, [codex(resetsAt: now - hours(1), read: now - minutes(5))])) == .nothingNew)
        #expect(limits(.openai).isEmpty)
    }

    @Test("the file doesn't grow with every update, only with every reset")
    mutating func staysSmall() throws {
        try pair(mac)
        for i in 1...50 {
            let time = now + hours(Double(i))
            read(mac.file(i, [codex(i, resetsAt: now + days(9), read: time)], issuedAt: time), at: time)
        }
        #expect(data.readings.count == 1)
        #expect(limits(.openai).single.percentLeft == 50)
        read(mac.file(60, [codex(1, resetsAt: now + days(16), read: now + days(10))], issuedAt: now + days(10)), at: now + days(10))
        #expect(data.readings.count == 2)
    }

    @Test("the same number again is saved only once it is half an hour younger")
    mutating func unchanged() throws {
        try pair(mac)
        read(mac.file(1, [codex(read: now - minutes(40))]))
        #expect(read(mac.file(2, [codex(read: now - minutes(20))])) == .nothingNew)
        #expect(read(mac.file(3, [codex(read: now)])) == .updated)
    }

    // MARK: What the person sees

    @Test("silence is said after a day, not after one missed update")
    mutating func silence() throws {
        try pair(mac)
        read(mac.file(1))
        let paired = try #require(data.mac)
        #expect(paired.silence(now: now + hours(23), zone: .gmt) == nil)
        #expect(paired.silence(now: now + hours(25), zone: .gmt) == "No new numbers from your Mac since Monday.")
        #expect(paired.silence(now: now + days(8), zone: .gmt) == "No new numbers from your Mac since Dec 28.")
        read(Data("{".utf8), at: now + hours(25)) // a broken file is not news
        #expect(data.mac?.silence(now: now + hours(25), zone: .gmt) != nil)
    }

    @Test("what each of the Mac's tools said")
    mutating func tools() throws {
        try pair(mac)
        read(mac.file(1, tools: [
            ["id": "codex", "status": "ok", "detail": "Read from its log."], ["id": "codex-rollout", "status": "ok", "detail": NSNull()], ["id": "claude", "status": "unavailable", "detail": "No usage report for this login."],
            ["id": "antigravity", "status": "error", "detail": NSNull()],
        ]))
        #expect(data.mac?.tools.map(\.name) == ["ChatGPT (Codex)", "Claude", "Gemini (Antigravity)"])
        #expect(data.mac?.tools.map(\.detail) == ["Read from its log.", "No usage report for this login.", "No numbers this time."])
        #expect(data.mac?.tools.map(\.readAt) == [now - minutes(5), nil, nil])
    }

    @Test("turned off, the numbers stay")
    mutating func forget() throws {
        try pair(mac)
        read(mac.file(1))
        data.forgetMac(now: now)
        #expect(data.mac == nil)
        #expect(limits(.openai).count == 1)
    }

    @Test("a file saved before automatic updates still opens, and one saved with them reads back the same")
    mutating func savedFiles() throws {
        var old = try JSONSerialization.jsonObject(with: JSONEncoder().encode(data)) as! [String: Any]
        old["mac"] = nil
        #expect(try JSONDecoder().decode(DemeterData.self, from: json(old)) == data)
        #expect(try JSONDecoder().decode(DemeterData.self, from: Data(version1File.utf8)).accounts.count == 1)
        try pair(mac)
        read(mac.file(1))
        #expect(try JSONDecoder().decode(DemeterData.self, from: JSONEncoder().encode(data)) == data)
    }
}

/// As Demeter 1.0.0 saved it, before automatic updates.
private let version1File = #"""
{"version":1,"accounts":[{"id":"a","provider":"anthropic","nickname":"Claude","createdAt":805000000}],"rules":[],"pending":[],"history":[],
"autoReminders":true,"imports":[],"readings":[{"rowId":1,"isSample":false,"deleted":false,"window":{"id":"w","accountId":"a","label":"Weekly limit",
"kind":"weekly","capacity":{"known":{"remainingPercent":72}},"resetAt":805200000,"resetTimeShown":true,"windowDuration":604800,"observedAt":805000000,
"source":"screenshot","confirmation":"unreviewed"}}]}
"""#

/// Written and signed by apps/bridge with a key made for this test and thrown away. The numbers are made up.
private let realMacFile = #"""
{
  "format": "demeter.bridge/1",
  "key_id": "f6baabeef8ea71aa6c094b30387923b2",
  "payload": "eyJ2IjoxLCJicmlkZ2VfaWQiOiI1ODQyNzI1ZC1jZmMwLTRiZTQtYjNmOC05ZTc0MjNhMWYxMTkiLCJzZXEiOjcsImlzc3VlZF9hdCI6MTc5ODUxOTI2Mywid2luZG93cyI6W3sicHJvdmlkZXIiOiJPUEVOQUkiLCJjb2xsZWN0b3IiOiJjb2RleCIsImxpbWl0X2lkIjoiY29kZXgiLCJ3aW5kb3dfbWludXRlcyI6MTAwODAsInVzZWRfcGVyY2VudCI6MTcuMCwicmVzZXRzX2F0IjoxNzk4Nzc4NDYzLCJvYnNlcnZlZF9hdCI6MTc5ODUxOTI1OCwicGxhbiI6InBsdXMiLCJmZWVkIjoiY29kZXgtYXBwLXNlcnZlciIsImZlZWRfYmFzaXMiOiJkb2N1bWVudGVkIn0seyJwcm92aWRlciI6IkFOVEhST1BJQyIsImNvbGxlY3RvciI6ImNsYXVkZSIsImxpbWl0X2lkIjoic2Vzc2lvbiIsIndpbmRvd19taW51dGVzIjozMDAsInVzZWRfcGVyY2VudCI6NDIuMCwicmVzZXRzX2F0IjoxNzk4NTI2NDYzLCJvYnNlcnZlZF9hdCI6MTc5ODUwODQ2MywicGxhbiI6bnVsbCwiZmVlZCI6ImNsYXVkZS11c2FnZS1yZXBvcnQiLCJmZWVkX2Jhc2lzIjoiZG9jdW1lbnRlZCJ9LHsicHJvdmlkZXIiOiJBTlRIUk9QSUMiLCJjb2xsZWN0b3IiOiJjbGF1ZGUiLCJsaW1pdF9pZCI6ImFsbCBtb2RlbHMiLCJ3aW5kb3dfbWludXRlcyI6MTAwODAsInVzZWRfcGVyY2VudCI6NjYuMCwicmVzZXRzX2F0IjoxNzk4NjkyMDYzLCJvYnNlcnZlZF9hdCI6MTc5ODUwODQ2MywicGxhbiI6bnVsbCwiZmVlZCI6ImNsYXVkZS11c2FnZS1yZXBvcnQiLCJmZWVkX2Jhc2lzIjoiZG9jdW1lbnRlZCJ9LHsicHJvdmlkZXIiOiJBTlRIUk9QSUMiLCJjb2xsZWN0b3IiOiJjbGF1ZGUiLCJsaW1pdF9pZCI6ImZhYmxlIiwid2luZG93X21pbnV0ZXMiOjEwMDgwLCJ1c2VkX3BlcmNlbnQiOjEwMC4wLCJyZXNldHNfYXQiOjE3OTg2OTIwNjMsIm9ic2VydmVkX2F0IjoxNzk4NTA4NDYzLCJwbGFuIjpudWxsLCJmZWVkIjoiY2xhdWRlLXVzYWdlLXJlcG9ydCIsImZlZWRfYmFzaXMiOiJkb2N1bWVudGVkIn0seyJwcm92aWRlciI6IkdPT0dMRSIsImNvbGxlY3RvciI6ImFudGlncmF2aXR5IiwibGltaXRfaWQiOiJnZW1pbmkiLCJ3aW5kb3dfbWludXRlcyI6MTAwODAsInVzZWRfcGVyY2VudCI6MS4wLCJyZXNldHNfYXQiOjE3OTg5NTEyNjMsIm9ic2VydmVkX2F0IjoxNzk4NTA4NDYzLCJwbGFuIjpudWxsLCJmZWVkIjoiYW50aWdyYXZpdHktdXNhZ2UiLCJmZWVkX2Jhc2lzIjoiZG9jdW1lbnRlZCJ9LHsicHJvdmlkZXIiOiJHT09HTEUiLCJjb2xsZWN0b3IiOiJhbnRpZ3Jhdml0eSIsImxpbWl0X2lkIjoiZ2VtaW5pIiwid2luZG93X21pbnV0ZXMiOjMwMCwidXNlZF9wZXJjZW50IjowLjAsInJlc2V0c19hdCI6bnVsbCwib2JzZXJ2ZWRfYXQiOjE3OTg1MDg0NjMsInBsYW4iOm51bGwsImZlZWQiOiJhbnRpZ3Jhdml0eS11c2FnZSIsImZlZWRfYmFzaXMiOiJkb2N1bWVudGVkIn1dLCJjb2xsZWN0b3JzIjpbeyJpZCI6ImNvZGV4Iiwic3RhdHVzIjoib2siLCJkZXRhaWwiOm51bGx9LHsiaWQiOiJjbGF1ZGUiLCJzdGF0dXMiOiJvayIsImRldGFpbCI6bnVsbH0seyJpZCI6ImFudGlncmF2aXR5Iiwic3RhdHVzIjoib2siLCJkZXRhaWwiOm51bGx9XX0=",
  "sig": "MEUCIACEUJKSe9a33IoxqjR7bSqOKYUZi43GXHQsq4Fa4OlzAiEAkP7FbbN8+9WsVyi/iWJ8RAidIBcSHV6rN+16YF8//8Q=",
  "pairing": {
    "format": "demeter.bridge.pairing/1",
    "bridge_id": "5842725d-cfc0-4be4-b3f8-9e7423a1f119",
    "name": "Example Mac",
    "public_key": "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEzK6X1I9K6yAgk3TZbQcXyVWmAP9hRwEgQQmA2QUE1TKfxHCsjdjMOOC7wVZm2DpQDpXF2MtJWISZ0+SC9Niv0w==",
    "key_id": "f6baabeef8ea71aa6c094b30387923b2",
    "created_at": 1798432863
  }
}
"""#
