// Runs inside a copy of the iPhone app's Messaging package (scripts/interop.sh makes the copy), so
// everything here is the real iOS code. It writes a bundle for Android to read, and reads Android's.
import Foundation
import GRDB
import Testing
import EpistoliCore
import KeyExchange
import SealedCrypto
import SealedStorage
@testable import Messaging

private struct Manifest: Codable {
    var passphrase, senderCode, receiverCode, directID, groupID, groupTitle, invitationLink, invitation: String
    /// "sender|lamport|pgp|text" for every message, oldest first; attachments as "name:size:source:sha256".
    var direct, group: [String]
    var receiverFingerprint, senderName, receiverName: String
}

private struct Stores {
    let identities: IdentityStore, contacts: ContactStore, store: ConversationStore
    init() throws {
        identities = IdentityStore(store: MemorySecretStore(), wrapper: try SecureEnclaveKeyWrapper.ephemeral())
        var migrator = DatabaseMigrator()
        ContactStore.registerMigrations(in: &migrator)
        ConversationStore.registerMigrations(in: &migrator)
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("interop-\(UUID().uuidString).sqlite")
        let db = try SealedDatabase.open(at: url, key: try DatabaseKeyProvider(store: MemorySecretStore(), wrapper: SecureEnclaveKeyWrapper.ephemeral()).key(), migrator: migrator)
        contacts = ContactStore(db: db); store = ConversationStore(db: db)
    }
    func messenger(_ id: Identity, _ root: URL) -> Messenger {
        Messenger(identity: id, contacts: contacts, store: store, transport: LoopbackTransport(root: root, owner: id.address))
    }
    func lines(_ id: ConversationID, me: Identity) throws -> [String] {
        try store.messages(in: id).map { m in
            let text = switch m.content {
            case .text(let t): t
            case .attachment(let i): "\(i.name):\(i.size):\(i.source.rawValue):\(i.blobSHA256)"
            case .pgpSetting(let on): "pgp=\(on)"
            }
            return "\(m.sender.rawValue)|\(m.lamport)|\(m.pgp)|\(text)"
        }
    }
}

private let folder = URL(fileURLWithPath: ProcessInfo.processInfo.environment["EPISTOLI_INTEROP"]!)

@Suite(.serialized) struct InteropTests {
    @Test func writeForAndroid() async throws {
        let out = folder.appendingPathComponent("ios"), root = out.appendingPathComponent("loopback")
        try? FileManager.default.removeItem(at: out)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let a = try Stores(), b = try Stores(), c = try Stores()
        let maria = try a.identities.create(displayName: "Μαρία"), nikos = try b.identities.create(displayName: "Νίκος \"N\" O'Neil 👨‍👩‍👧")
        let eleni = try c.identities.create(displayName: "Ελένη")
        let codeA = try ContactCodec.code(for: maria), codeB = try ContactCodec.code(for: nikos)
        let nikosContact = try a.contacts.offer(ContactCodec.read(codeB, source: .scannedInPerson), from: maria).contact
        let eleniContact = try a.contacts.offer(ContactCodec.read(ContactCodec.code(for: eleni), source: .receivedOtherwise), from: maria).contact
        try b.contacts.offer(ContactCodec.read(codeA, source: .scannedInPerson), from: nikos)
        // The receiver's phone goes in the drawer: only the sealed backup remains.
        let passphrase = "harbor velvet candle ripple pebble lantern"
        try KeyBackup.seal(KeyBackupContents(identity: nikos, contacts: try b.contacts.all()), passphrase: passphrase).write(to: out.appendingPathComponent("backup.epkb"))

        let m = a.messenger(maria, root)
        let chat = try m.directConversation(with: nikosContact)
        try await m.send(text: "Καλημέρα! \"Quotes\" \\ / \u{2028} 👋🏽\nδεύτερη γραμμή", in: chat.id)
        try await m.send(attachment: OutgoingAttachment(data: Data((0..<200_000).map { UInt8($0 % 251) }), name: "Φωτογραφία.jpg", mime: "image/jpeg", source: .photos), in: chat.id)
        try await m.setPGP(false, in: chat.id)
        try await m.send(text: "Signed, not encrypted: ναι", in: chat.id)
        let group = try m.createGroup(title: "Οικογένεια", members: [nikosContact, eleniContact])
        try await m.send(text: "Dinner at 8", in: group.id)
        let link = "https://example.com/share/0abc?x=1&y=2"
        let invitation = try SealedCrypto.encrypt(Invitation(from: maria.address, conversation: chat.id, link: link).encoded(), to: [nikos.publicKey], signedBy: maria.privateKey)
        let manifest = Manifest(passphrase: passphrase, senderCode: codeA, receiverCode: codeB, directID: chat.id.rawValue, groupID: group.id.rawValue, groupTitle: "Οικογένεια",
                                invitationLink: link, invitation: invitation.base64EncodedString(), direct: try a.lines(chat.id, me: maria), group: try a.lines(group.id, me: maria),
                                receiverFingerprint: nikos.fingerprint.hex, senderName: maria.displayName, receiverName: nikos.displayName)
        try JSONEncoder().encode(manifest).write(to: out.appendingPathComponent("manifest.json"))
    }

    @Test(.enabled(if: FileManager.default.fileExists(atPath: folder.appendingPathComponent("android/manifest.json").path)))
    func readFromAndroid() async throws {
        let from = folder.appendingPathComponent("android"), root = FileManager.default.temporaryDirectory.appendingPathComponent("interop-\(UUID().uuidString)")
        try FileManager.default.copyItem(at: from.appendingPathComponent("loopback"), to: root)
        let m = try JSONDecoder().decode(Manifest.self, from: Data(contentsOf: from.appendingPathComponent("manifest.json")))
        let phone = try Stores()
        let contents = try KeyBackup.open(Data(contentsOf: from.appendingPathComponent("backup.epkb")), passphrase: "Harbor-Velvet  candle ripple pebble LANTERN")
        let me = try KeyBackup.restore(contents, identities: phone.identities, contacts: phone.contacts)
        #expect(me.fingerprint.hex == m.receiverFingerprint && me.displayName == m.receiverName)
        // Codes made on Android: the same person, and this phone makes the very same code from the restored key.
        let sender = try ContactCodec.read(m.senderCode, source: .scannedInPerson), receiver = try ContactCodec.read(m.receiverCode, source: .scannedInPerson)
        #expect(sender.displayName == m.senderName && receiver.address == me.address && receiver.mailbox == me.mailbox)
        #expect(try ContactCodec.code(for: me) == m.receiverCode)
        #expect(try phone.contacts.all().contains { $0.address == sender.address && $0.isVerified && $0.displayName == m.senderName })

        let report = try await phone.messenger(me, root).receive()
        #expect(report.received == m.direct.count + m.group.count && report.rejected == 0 && report.waiting == 0, "\(report)")
        let direct = try #require(ConversationID(rawValue: m.directID)), group = try #require(ConversationID(rawValue: m.groupID))
        #expect(try phone.lines(direct, me: me) == m.direct)
        #expect(try phone.lines(group, me: me) == m.group)
        #expect(try phone.store.conversation(group)?.title == m.groupTitle)
        #expect(try phone.store.conversation(direct)?.pgp == false)
        for case .attachment(let info) in try phone.store.messages(in: direct).map(\.content) {
            #expect(try phone.store.attachmentData(info.blob) == Data((0..<200_000).map { UInt8($0 % 251) }))
        }
        let opened = try SealedCrypto.decrypt(try #require(Data(base64Encoded: m.invitation)), with: me.privateKey, verifyingSender: try PGPPublicKey(data: sender.publicKey))
        #expect(try Invitation.decode(opened).link == m.invitationLink)
        print("INTEROP: read Android's backup, codes and \(report.received) messages")
    }
}

private extension Contact { var isVerified: Bool { verification == .verified } }
