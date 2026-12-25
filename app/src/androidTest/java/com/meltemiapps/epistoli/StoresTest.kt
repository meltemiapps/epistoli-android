package com.meltemiapps.epistoli

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.crypto.SealedCrypto
import com.meltemiapps.epistoli.crypto.SealedCryptoException
import com.meltemiapps.epistoli.drive.*
import com.meltemiapps.epistoli.keys.*
import com.meltemiapps.epistoli.messaging.*
import com.meltemiapps.epistoli.storage.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Base64
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CryptoTest {
    private val key = SealedCrypto.generateIdentity("a"); private val pub = SealedCrypto.publicKey(key)
    private val other = SealedCrypto.generateIdentity("b"); private val otherPub = SealedCrypto.publicKey(other)

    @Test fun encryptsSignsAndChecksBoth() {
        val sealed = SealedCrypto.encrypt("hi".toByteArray(), listOf(otherPub), key)
        assertEquals("hi", String(SealedCrypto.decrypt(sealed, other, pub)))
        assertFalse(sealed.contains("hi there"))
        throws<SealedCryptoException.DecryptionFailed> { SealedCrypto.decrypt(sealed, key, pub) }
        throws<SealedCryptoException.SignatureInvalid> { SealedCrypto.decrypt(sealed, other, otherPub) }
        for (i in listOf(sealed.size / 2, sealed.size - 1)) throws<SealedCryptoException> { SealedCrypto.decrypt(sealed.clone().also { it[i] = (it[i] + 1).toByte() }, other, pub) }
        assertEquals(0, SealedCrypto.decrypt(SealedCrypto.encrypt(ByteArray(0), listOf(otherPub), key), other, pub).size)
    }

    @Test fun hiddenRecipientNamesNobody() {
        val sealed = SealedCrypto.encryptHidden("hi".toByteArray(), otherPub, key)
        assertEquals("hi", String(SealedCrypto.decrypt(sealed, other, pub)))
        val id = hexToBytes(otherPub.fingerprint.hex)!!
        assertFalse(sealed.contains(id.takeLast(8).toByteArray()) || sealed.contains(hexToBytes(pub.fingerprint.hex)!!.takeLast(8).toByteArray()))
    }

    @Test fun detachedSignatures() {
        val data = "envelope".toByteArray(); val signature = SealedCrypto.sign(data, key)
        SealedCrypto.verify(data, signature, pub)
        throws<SealedCryptoException.SignatureInvalid> { SealedCrypto.verify(data, signature, otherPub) }
        throws<SealedCryptoException.SignatureInvalid> { SealedCrypto.verify("envelopf".toByteArray(), signature, pub) }
        throws<SealedCryptoException> { SealedCrypto.verify(data, signature.clone().also { it[it.size - 5] = (it[it.size - 5] + 1).toByte() }, pub) }
    }

    @Test fun privateAndJunkKeysAreRefused() {
        throws<SealedCryptoException> { SealedCrypto.importPublicKey(key.data) }
        for (junk in listOf(ByteArray(0), ByteArray(40), "KEY".toByteArray())) throws<SealedCryptoException> { SealedCrypto.importPublicKey(junk) }
        assertEquals(pub, SealedCrypto.importPublicKey(pub.data))
    }

    @Test fun version() = assertTrue(SealedCrypto.libraryVersion, "3.5.2" in SealedCrypto.libraryVersion)

    /** The scanner must find the key in every encoding, or the leak tests below prove nothing. */
    @Test fun leakScannerFindsPlantedKeys(): Unit = Phone("Me").use { p ->
        val scanner = LeakScanner(p.me); val raw = p.me.privateKey.data; val pad = "prefix ".toByteArray()
        assertTrue("binary" in scanner.find(pad + raw + pad))
        assertTrue("hex" in scanner.find(raw.toHex().toByteArray()) && "hex" in scanner.find(raw.toHex().uppercase().toByteArray()))
        for (n in 0..2) assertTrue("base64" in scanner.find(Base64.getEncoder().encode(ByteArray(n) + raw)))
        assertTrue("armour" in scanner.find("-----BEGIN PGP PRIVATE KEY BLOCK-----".toByteArray()))
        assertTrue(scanner.find(p.me.publicKey.data).isEmpty() && scanner.find(Base64.getEncoder().encode(p.me.publicKey.data)).isEmpty())
    }
}

@RunWith(AndroidJUnit4::class)
class StorageTest {
    @Test fun keystoreKeysWrapAndBelongToOneInstallation() {
        val a = KeystoreKeyWrapper(context, "test-a"); val b = KeystoreKeyWrapper(context, "test-b")
        try {
            val secret = ByteArray(1500) { it.toByte() }
            val wrapped = a.wrap(secret)
            assertFalse(wrapped.contentEquals(a.wrap(secret)))
            assertArrayEquals(secret, KeystoreKeyWrapper(context, "test-a").unwrap(wrapped))
            throws<SealedStorageException> { b.unwrap(wrapped) }
            throws<SealedStorageException> { a.unwrap(wrapped.clone().also { it[20] = (it[20] + 1).toByte() }) }
            throws<SealedStorageException> { a.unwrap(ByteArray(3)) }
            assertNotEquals("", AppModel.describe(a.protection()))
        } finally { KeystoreKeyWrapper.delete("test-a"); KeystoreKeyWrapper.delete("test-b") }
        assertFalse(KeystoreKeyWrapper.exists("test-a"))
    }

    @Test fun databaseIsEncryptedAndAWrongKeyNeverDestroysIt() {
        val file = File(context.cacheDir, "db-${UUID.randomUUID()}/x.sqlite"); val key = ByteArray(32) { 7 }
        SealedDatabase.open(file, key).use { it.execute("INSERT INTO conversation (id, owner, title, pgp, lamport, createdAt, lastActivity) VALUES ('c','x:y','a very secret title',1,0,0,0)") }
        val bytes = file.readBytes()
        assertTrue(bytes.isNotEmpty() && !bytes.contains("SQLite format") && !bytes.contains("secret title") && !bytes.contains("CREATE TABLE"))
        throws<SealedStorageException> { SealedDatabase.open(file, ByteArray(32) { 8 }) }
        SealedDatabase.open(file, key).use { db -> assertEquals("a very secret title", db.first("SELECT title FROM conversation") { it.text("title") }) }
        file.parentFile!!.deleteRecursively()
    }

    /** A database from 1.0.0 (1), which had none of the Drive tables, keeps what is in it. */
    @Test fun databaseOfTheFirstVersionIsBroughtUpToDate() {
        val file = File(context.cacheDir, "db-${UUID.randomUUID()}/x.sqlite"); val key = ByteArray(32) { 7 }
        SealedDatabase.open(file, key).use { db ->
            db.execute("INSERT INTO conversation (id, owner, title, pgp, lamport, createdAt, lastActivity) VALUES ('c','x:y','kept',1,0,0,0)")
            for (t in db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND (name LIKE 'drive%' OR name = 'formerAddress')") { it.text("name") }.also { assertEquals(6, it.size) }) db.execute("DROP TABLE $t")
            db.execute("PRAGMA user_version = 1")
        }
        SealedDatabase.open(file, key).use { db ->
            assertEquals("kept", db.first("SELECT title FROM conversation") { it.text("title") }); val state = StoredDriveState(db); state.account = DriveAccount("1", null); assertEquals("1", state.account!!.id)
        }
        file.parentFile!!.deleteRecursively()
    }

    @Test fun identitySurvivesARestartAndIsStoredOnlyWrapped(): Unit = Phone("  Μαρία  ").use { p ->
        assertEquals("Μαρία", p.me.displayName)
        p.env.close(); p.env = Environment.open(context, p.options)
        val loaded = p.env.identities.load()!!
        assertTrue(loaded.fingerprint == p.me.fingerprint && loaded.address == p.me.address && loaded.mailbox == p.me.mailbox && loaded.privateKey.data.contentEquals(p.me.privateKey.data))
        throws<EmptyNameException> { p.env.identities.create("  ") }
        val replaced = p.env.identities.replaceKey(p.me)
        assertTrue(replaced.address == p.me.address && replaced.mailbox == p.me.mailbox && replaced.fingerprint != p.me.fingerprint)
    }

    /** Everything the app keeps: files, preferences, database. Only the Keystore can open the key. */
    @Test fun noFileHoldsThePrivateKeyOrPlaintext() {
        val root = sharedFolder()
        Phone("Μαρία", root).use { a -> Phone("Νίκος", root).use { b ->
            befriend(a, b)
            a.messenger.send("the spare key is under the blue pot", a.chat(b)); b.messenger.receive()
            a.env.keyBackup.seal(a.contents(), DemoData.PASSPHRASE).let { a.env.backups.save(it); a.env.ledger.record(a.contents(), it) }
            for (p in listOf(a, b)) {
                val (found, files) = LeakScanner(p.me).find(context.dataDir)
                assertTrue("$found", found.isEmpty()); assertTrue(files > 5)
            }
            for (f in context.dataDir.walkTopDown().filter { it.isFile }) { val data = f.readBytes(); for (s in listOf("blue pot", "Νίκος", DemoData.PASSPHRASE)) assertFalse("$s in $f", data.contains(s) && !f.path.contains("/code_cache/")) }
        } }
    }

    /** As shipped, over Drive: messages, sent and received, are only in the database, PGP on or off. What waits in Drive isn't on the phone. */
    @Test fun messagesAreOnlyInTheDatabase() {
        val root = sharedFolder(); val server = driveServer(root); val a = Phone("Eleni", root, server); val b = Phone("Nikos", root, server)
        try {
            befriend(a, b); val chat = a.chat(b)
            for (pgp in listOf(true, false)) {
                a.messenger.setPgp(pgp, chat); a.messenger.send("plain words 7391", chat)
                a.messenger.send(OutgoingAttachment("attached words 7391 ".repeat(5000).toByteArray(), "note7391.txt", "text/plain", AttachmentSource.FILES), chat)
            }
            assertEquals(6, a.messages(chat).size); assertEquals(6, b.messenger.receive().received)
            for (p in listOf(a, b)) {
                val files = File(context.noBackupFilesDir, p.options.name).walkTopDown().filter { it.isFile }.toList()
                assertEquals(emptyList<String>(), files.map { it.name }.filterNot { it.startsWith("store.sqlite") || it in listOf("database-key.wrapped", "identity.wrapped") })
            }
            for (f in context.dataDir.walkTopDown().filter { it.isFile && "/code_cache/" !in it.path && !it.path.startsWith(root.path) }) assertFalse(f.path, f.readBytes().contains("words 7391") || f.readBytes().contains("note7391"))
        } finally { a.close(); b.close(); server.close(); root.deleteRecursively() }
    }

    /** Stopped between replacing the key and the contacts: the next start finishes, so they always belong together. */
    @Test fun aRestoreCutShortIsFinishedAtTheNextStart(): Unit = Phone("Old").use { old -> Phone("New").use { p ->
        Phone("Nikos").use { old.add(it) }; Phone("Stranger").use { p.add(it) }
        p.env.beginRestoring(old.contents()); p.env.identities.restore("Old", old.me.address, old.me.mailbox, old.me.privateKey); p.env.close()
        repeat(2) {
            p.env = Environment.open(context, p.options)
            assertEquals(old.me.fingerprint, p.env.identities.load()!!.fingerprint); assertEquals(listOf("Nikos"), p.env.contacts.all().map { c -> c.displayName })
            if (it == 0) p.env.close()
        }
    } }

    @Test fun launchStates() {
        assertEquals(LaunchState.ONBOARDING, LaunchState.of(true, false))
        assertEquals(LaunchState.WELCOME_BACK, LaunchState.of(false, true))
        Phone("A").use { p ->
            val m = p.env.marker
            assertFalse(m.isCurrent()); m.write(); assertTrue(m.isCurrent())
            m.expire(); assertFalse(m.isCurrent()); assertFalse(m.isCurrent())
            m.age(); assertTrue(m.isCurrent()); m.expire(); assertFalse(m.isCurrent())
        }
    }
}

@RunWith(AndroidJUnit4::class)
class ContactsTest {
    @Test fun codesHoldNoPrivateKeyAndForgeriesAreRefused(): Unit = Phone("Μαρία Παπαδοπούλου").use { p ->
        val text = p.code(); val scanner = LeakScanner(p.me)
        assertTrue(scanner.find(text.toByteArray()).isEmpty() && scanner.find(ContactCode.fromText(text).binary()).isEmpty() && text.length < 1000)
        val read = ContactCodec.read(text, KeySource.RECEIVED_OTHERWISE)
        assertTrue(read.fingerprint == p.me.fingerprint.hex && read.mailbox == p.me.mailbox && read.displayName == "Μαρία Παπαδοπούλου")
        fun error(t: String) = throws<ContactCodeException> { ContactCodec.read(t, KeySource.SCANNED_IN_PERSON) }.error
        fun code(fp: String, key: ByteArray) = ContactCode(hexToBytes(fp)!!, p.me.mailbox, p.me.address, "Maria", key).text()
        assertEquals(ContactCodeError.INVALID_KEY, error(code(p.me.fingerprint.hex, p.me.privateKey.data)))
        assertEquals(ContactCodeError.FINGERPRINT_MISMATCH, error(code("00".repeat(20), p.me.publicKey.data)))
        assertEquals(ContactCodeError.NOT_A_CONTACT_CODE, error("https://example.com"))
        assertEquals(ContactCodeError.DAMAGED, error("KEY:0000."))
        val old = ContactCode.fromText(text).binary().also { it[0] = 1 }
        assertEquals(ContactCodeError.OLDER_VERSION, error("KEY:${Base45.encode(old)}."))
    }

    @Test fun theDatabaseKeepsHistoryWarningsNamesAndBlocks() {
        Phone("Me").use { me -> Phone("Maria").use { maria ->
            assertEquals(KeyOfferOutcome.Added, me.add(maria).second)
            assertEquals(KeyOfferOutcome.Verified, me.add(maria, true).second)
            me.env.contacts.rename(me.contact(maria).id, "Μαμά"); me.env.contacts.setBlocked(me.contact(maria).id, true)
            val old = maria.me.fingerprint.hex
            maria.use(maria.env.identities.replaceKey(maria.me))
            assertEquals(KeyOfferOutcome.KeyChanged(true), me.add(maria).second)
            assertEquals(KeyOfferOutcome.Unchanged, me.add(maria).second)
            me.env.close(); me.env = Environment.open(context, me.options)
            val c = me.contact(maria)
            assertTrue(c.displayName == "Μαμά" && c.isBlocked && !c.isVerified && c.needsKeyChangeWarning && c.mailbox == maria.me.mailbox)
            assertEquals(listOf(old, maria.me.fingerprint.hex), c.keys.map { it.fingerprint })
            assertEquals(KeyOfferOutcome.Verified, me.add(maria, true).second)
            assertTrue(me.contact(maria).let { it.isVerified && !it.needsKeyChangeWarning })
            throws<KeyOfferException.OwnCode> { me.add(me) }
        } }
    }
}

@RunWith(AndroidJUnit4::class)
class BackupTest {
    private val passphrase = "harbor lantern velvet candle ripple pebble"
    private val backup = KeyBackup(Environment.passphrases(context))

    /** Two contacts: Nikos (verified, blocked) and Eleni (whose key changed once). */
    private fun phone(): Phone {
        val p = Phone("Μαρία Παπαδοπούλου")
        Phone("Νίκος").use { n -> p.add(n, true); p.env.contacts.setBlocked(p.contact(n).id, true) }
        Phone("Eleni").use { e -> p.add(e, true); e.use(e.env.identities.replaceKey(e.me)); p.add(e) }
        return p
    }

    @Test fun roundTripWrongPassphraseAndTampering(): Unit = phone().use { p ->
        val contents = p.contents(); val sealed = backup.seal(contents, passphrase)
        assertArrayEquals(contents.encoded(), backup.open(sealed, passphrase).encoded())
        for (typed in listOf("Harbor Lantern Velvet Candle Ripple Pebble", "harbor-lantern-velvet-candle-ripple-pebble", " harbor  lantern\nvelvet candle ripple pebble ")) backup.open(sealed, typed)
        for (wrong in listOf(passphrase.dropLast(1) + "k", "", "harbor lantern velvet candle ripple olive")) throws<KeyBackupException.WrongPassphraseOrDamaged> { backup.open(sealed, wrong) }
        for (i in listOf(0, 4, 13, sealed.size / 2, sealed.size - 1)) throws<KeyBackupException> { backup.open(sealed.clone().also { it[i] = (it[i].toInt() xor 1).toByte() }, passphrase) }
        throws<KeyBackupException> { backup.open(sealed.copyOf(sealed.size - 16), passphrase) }
        throws<KeyBackupException.PassphraseTooShort> { backup.seal(contents, "  short pass  ") }
        assertEquals(9, throws<KeyBackupException.UnsupportedVersion> { backup.open(sealed.clone().also { it[4] = 9 }, passphrase) }.version)
        throws<KeyBackupException.Damaged> { backup.open("EPKB".toByteArray() + 1, passphrase) }
        throws<KeyBackupException> { backup.open(ByteArray(0), passphrase) }
    }

    @Test fun theSealedFileShowsNothing(): Unit = phone().use { p ->
        val sealed = backup.seal(p.contents(), passphrase)
        assertTrue(LeakScanner(p.me).find(sealed).isEmpty())
        val hidden = p.env.contacts.all().flatMap { c -> listOf(c.displayName, c.address.raw, c.address.value, c.id.upper, c.mailbox!!.hex) + c.keys.map { it.fingerprint } } + listOf("Μαρία", p.me.address.raw, p.me.mailbox.hex, passphrase, "displayName")
        for (s in hidden) assertFalse(s, sealed.contains(s))
        assertTrue(String(sealed, 0, 4) == "EPKB" && sealed[4].toInt() == 1 && sealed[5].toInt() and 0xFF == 0xC3)
        // Padded: with no contacts it's nearly the same size.
        assertTrue(kotlin.math.abs(backup.seal(KeyBackupContents(p.me, emptyList()), passphrase).size - sealed.size) < 4096)
    }

    @Test fun aNewPhoneGetsTheSameKeyAndContacts(): Unit = phone().use { old -> Phone("Temp").use { new ->
        Phone("Stranger").use { new.add(it) }
        val sealed = backup.seal(old.contents(), passphrase)
        val me = KeyBackup.restore(backup.open(sealed, passphrase), new.env.identities, new.env.contacts)
        assertTrue(me.fingerprint == old.me.fingerprint && me.mailbox == old.me.mailbox && me.address == old.me.address && me.displayName == old.me.displayName)
        assertEquals(old.me.fingerprint, new.env.identities.load()!!.fingerprint)
        assertEquals(old.env.contacts.all().associateBy { it.id }, new.env.contacts.all().associateBy { it.id })
        assertTrue(new.env.contacts.all().any { it.isBlocked } && new.env.contacts.all().any { it.keys.size == 2 && it.needsKeyChangeWarning })
        // Both now hold the same thing, so the ledger calls the backup up to date.
        new.env.ledger.record(KeyBackupContents(me, new.env.contacts.all()), sealed, 5.0)
        assertTrue(new.env.ledger.matches(sealed)); assertFalse(new.env.ledger.matches(sealed + 1))
        assertEquals(KeyBackupLedger.Status.UpToDate(5.0), new.env.ledger.status(old.contents()))
    } }

    @Test fun backupsFromTheFirstTestBuildsStillOpen(): Unit = phone().use { p ->
        val legacy = Passphrase.Normalization.LEGACY
        val plain = backup.seal(p.contents(), passphrase, legacy)
        assertEquals(0xC3, plain[0].toInt() and 0xFF)
        backup.open(plain, " $passphrase\n"); backup.open(plain, "Harbor Lantern velvet candle ripple pebble")
        backup.open(backup.seal(p.contents(), "Harbor lantern velvet candle ripple pebble", legacy), "Harbor lantern velvet candle ripple pebble")
        val curly = "Don\u2019t panic, it\u2019s 42"
        backup.open(backup.seal(p.contents(), curly, legacy), curly)
        backup.open(backup.seal(p.contents(), "Don't panic, it's 42"), curly)
    }

    @Test fun aBackupThatCannotBeRestoredIsRefusedBeforeAnythingChanges(): Unit = phone().use { p ->
        val c = p.env.contacts.all()
        for (bad in listOf(c + c[0].copy(id = UUID.randomUUID()), c + c[0].copy(address = IdentityStore.newLoopbackAddress()), c + c[0].copy(id = UUID.randomUUID(), address = p.me.address)))
            throws<KeyBackupException.Damaged> { backup.open(backup.seal(KeyBackupContents(p.me, bad), passphrase), passphrase) }
    }

    @Test fun onlyBackupsAreEverReplacedOrDeleted(): Unit = phone().use { p ->
        val sealed = backup.seal(p.contents(), passphrase)
        assertTrue(KeyBackup.looksLikeBackup(sealed) && KeyBackup.looksLikeBackup(backup.seal(p.contents(), passphrase, Passphrase.Normalization.LEGACY)))
        for (other in listOf("%PDF-1.7 " + "x".repeat(99), "é".repeat(50), "Καλημέρα ".repeat(9), "EPKB")) assertFalse(KeyBackup.looksLikeBackup(other.toByteArray()))
        val file = File(context.cacheDir, "opened/letter.pdf").apply { parentFile!!.mkdirs(); writeText("%PDF-1.7 " + "x".repeat(99)) }
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file); val before = file.readBytes(); var writing = false
        throws<KeyBackupException.NotABackup> { BackupFile(context).write(uri, sealed) { writing = true } }
        assertFalse(writing); assertArrayEquals(before, file.readBytes()); file.delete()
    }

    @Test fun ledgerNoticesChanges(): Unit = phone().use { p ->
        val l = p.env.ledger
        assertEquals(KeyBackupLedger.Status.None, l.status(p.contents()))
        l.record(p.contents(), ByteArray(9), 9.0); assertEquals(KeyBackupLedger.Status.UpToDate(9.0), l.status(p.contents()))
        val c = p.env.contacts.all().first(); p.env.contacts.setBlocked(c.id, !c.isBlocked)
        assertEquals(KeyBackupLedger.Status.OutOfDate(9.0), l.status(p.contents()))
        l.clear(); assertEquals(KeyBackupLedger.Status.None, l.status(p.contents()))
    }
}
