package com.meltemiapps.epistoli

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.crypto.PgpPrivateKey
import com.meltemiapps.epistoli.crypto.SealedCrypto
import com.meltemiapps.epistoli.keys.*
import com.meltemiapps.epistoli.messaging.*
import com.meltemiapps.epistoli.storage.KeystoreKeyWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/** A row on the chats list. */
sealed interface ChatRow {
    val key: String
    data class Chat(val conversation: Conversation) : ChatRow { override val key get() = conversation.id.raw }
    /** A contact with no chat yet. */
    data class Person(val contact: Contact) : ChatRow { override val key get() = contact.id.toString() }
}

/** What the screens show and do. State changes on the main thread; files, keys and crypto on background threads. */
class AppModel(private val context: Context, private var options: Environment.Options = Environment.Options()) {
    sealed interface Phase {
        data object Opening : Phase
        data class Failed(val message: String) : Phase
        data object Onboarding : Phase
        /** The app was uninstalled keeping its data, and installed again. */
        data object WelcomeBack : Phase
        data object Ready : Phase
    }

    var phase by mutableStateOf<Phase>(Phase.Opening); private set
    var identity by mutableStateOf<Identity?>(null); private set
    var myCode by mutableStateOf<String?>(null); private set
    var contacts by mutableStateOf<List<Contact>>(emptyList()); private set
    var conversations by mutableStateOf<List<Conversation>>(emptyList()); private set
    /** Bumped whenever messages change, so open chats reload. */
    var revision by mutableIntStateOf(0); private set
    /** The last send that failed, shown in the chat. */
    var sendError by mutableStateOf<String?>(null)
    /** Onboarding: a sealed key backup was found or chosen. */
    var foundBackup by mutableStateOf<ByteArray?>(null); private set
    var backupStatus by mutableStateOf<KeyBackupLedger.Status>(KeyBackupLedger.Status.None); private set
    /** Ask "Back up now?" (after a new contact or key). */
    var offerBackup by mutableStateOf(false)
    var keyProtection by mutableStateOf(""); private set
    val passphrases: Passphrase get() = env!!.passphrases

    private var env: Environment? = null
    private var messenger: Messenger? = null
    /** One change to the identity or stores at a time: opening, restoring, erasing, receiving. */
    private val lock = Mutex()
    private val prefs by lazy { context.getSharedPreferences("app.${options.name}", Context.MODE_PRIVATE) }

    /** Lives as long as the app: a change that has started finishes, even if the screen that asked for it is gone. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private suspend fun <T> lasting(body: suspend () -> T): T = scope.async { body() }.await()
    /** As [lasting], and one at a time. */
    private suspend fun <T> alone(body: suspend () -> T): T = lasting { lock.withLock { body() } }

    private suspend fun <T> io(body: suspend () -> T): T = withContext(Dispatchers.IO) { body() }

    /** Opens the stores and decides the launch screen. Does nothing if they're open already. */
    suspend fun open() = alone { if (env == null) reopen() }

    private suspend fun reopen() {
        phase = Phase.Opening
        identity = null; myCode = null; contacts = emptyList(); conversations = emptyList(); foundBackup = null; messenger = null
        phase = try {
            class Opened(val env: Environment, val identity: Identity?, val contacts: List<Contact>, val state: LaunchState, val protection: String)
            val o = io {
                val e = Environment.open(context, options)
                try {
                    val id = e.identities.load()
                    Opened(e, id, e.contacts.all(), LaunchState.of(e.marker.isCurrent(), id != null), describe(e.keyProtection))
                } catch (failure: Exception) { e.close(); throw failure }
            }
            env = o.env; contacts = o.contacts; keyProtection = o.protection
            use(o.identity)
            when (o.state) {
                LaunchState.ONBOARDING -> Phase.Onboarding
                LaunchState.WELCOME_BACK -> Phase.WelcomeBack
                LaunchState.READY -> { start(); Phase.Ready }
            }
        } catch (e: Exception) {
            env = null
            Phase.Failed(e.message ?: e.javaClass.simpleName)
        }
        refreshBackupStatus()
    }

    private suspend fun use(id: Identity?) {
        identity = id
        myCode = id?.let { io { ContactCodec.code(it) } }
    }

    private suspend fun start() {
        val e = env ?: return
        val id = identity ?: return
        messenger = Messenger(id, e.contacts, e.conversations, e.transport(id))
        reloadConversations()
    }

    /** Onboarding or a restore finished: this installation is set up. */
    private suspend fun becomeReady() {
        io { env!!.marker.write() }
        start()
        phase = Phase.Ready
    }

    /** Can't open the data: start again with nothing. The person confirms this first. */
    suspend fun startAgain() = alone {
        io { env?.close(); Environment.erase(context, options); prefs.edit(commit = true) { clear() } }
        env = null
        reopen()
    }

    // Identity

    suspend fun createIdentity(name: String) = alone {
        val e = env ?: return@alone
        use(io { e.identities.create(name) })
        becomeReady()
        refreshBackupStatus()
    }

    /** Welcome back › Use the key on this device. */
    suspend fun useExistingKey() = alone { if (phase == Phase.WelcomeBack) becomeReady() }

    /** Debug builds only: a new key for the same name and address, as a new phone would have. */
    suspend fun simulateNewPhone() = alone {
        val e = env ?: return@alone
        val id = identity ?: return@alone
        use(io { e.identities.replaceKey(id) })
        start()
        refreshBackupStatus()
    }

    // Contacts

    /** What accepting [offer] would do, without saving anything. Throws [KeyOfferException]. */
    fun preview(offer: OfferedKey): Pair<Contact, KeyOfferOutcome> {
        val id = identity ?: throw KeyOfferException.OwnCode()
        return ContactRules.apply(offer, contacts.firstOrNull { it.address == offer.address },
            contacts.firstOrNull { it.currentKey.fingerprint == offer.fingerprint }, id.fingerprint.hex, id.address, nowSeconds())
    }

    /** Saves [offer]. A new contact gets [name] (the person may change the suggested one). */
    suspend fun accept(offer: OfferedKey, name: String): Contact = lasting {
        val e = env!!
        val (contact, outcome) = io {
            val r = e.contacts.offer(offer, identity!!)
            if (r.second == KeyOfferOutcome.Added && name.trimmed() != r.first.displayName) e.contacts.rename(r.first.id, name)
            // A new or changed key may make set-aside messages readable.
            messenger?.retryRejected()
            r
        }
        contactsChanged(prompt = outcome != KeyOfferOutcome.Unchanged)
        contacts.firstOrNull { it.id == contact.id } ?: contact
    }

    suspend fun rename(contact: Contact, name: String) = lasting { io { env?.contacts?.rename(contact.id, name) }; contactsChanged() }
    suspend fun setBlocked(contact: Contact, blocked: Boolean) = lasting { io { env?.contacts?.setBlocked(contact.id, blocked) }; contactsChanged() }

    /** Removes the contact and the one-to-one chat with them. Groups they're in stay. */
    suspend fun delete(contact: Contact) = lasting {
        val e = env ?: return@lasting
        val id = identity ?: return@lasting
        io {
            ConversationId.direct(id.address, contact.address)?.let { e.conversations.delete(it) }
            e.contacts.delete(contact.id)
        }
        contactsChanged()
        reloadConversations()
    }

    fun contact(id: UUID) = contacts.firstOrNull { it.id == id }
    fun contact(address: TransportAddress) = contacts.firstOrNull { it.address == address }

    /** The one-to-one chat with [contact], if it exists already. */
    fun directChat(contact: Contact): ConversationId? =
        identity?.let { ConversationId.direct(it.address, contact.address) }?.takeIf { conversation(it) != null }

    private suspend fun contactsChanged(prompt: Boolean = false) {
        contacts = io { env?.contacts?.all() }.orEmpty()
        refreshBackupStatus()
        if (!prompt) return
        when (backupStatus) {
            is KeyBackupLedger.Status.OutOfDate -> offerBackup = true
            // Asked once ever while there's no backup yet.
            KeyBackupLedger.Status.None -> if (io { !prefs.getBoolean(OFFERED_ONCE, false).also { asked -> if (!asked) prefs.edit(commit = true) { putBoolean(OFFERED_ONCE, true) } } }) offerBackup = true
            is KeyBackupLedger.Status.UpToDate -> {}
        }
    }

    // Chats

    /** Fetches while the app is on screen. Cancelled when it isn't. */
    suspend fun receiveWhileVisible() {
        while (true) { receiveNow(); delay(1000) }
    }

    suspend fun receiveNow() = alone {
        val m = messenger ?: return@alone
        val report = try { io { m.receive() } } catch (_: java.io.IOException) { return@alone } catch (_: TransportException) { return@alone }
        if (report.received > 0 || report.joined > 0) {
            contacts = io { env?.contacts?.all() }.orEmpty()   // a group can introduce new members
            reloadConversations()
            refreshBackupStatus()
        }
    }

    private suspend fun reloadConversations() {
        conversations = io { env?.conversations?.conversations() }.orEmpty()
        revision += 1
    }

    /** Every chat, then contacts we haven't written to yet. */
    val chatRows: List<ChatRow> get() {
        val me = identity ?: return emptyList()
        val started = conversations.map { it.id }.toSet()
        return conversations.map { ChatRow.Chat(it) } + contacts.filter { ConversationId.direct(me.address, it.address) !in started }.map { ChatRow.Person(it) }
    }

    fun conversation(id: ConversationId) = conversations.firstOrNull { it.id == id }
    suspend fun messages(id: ConversationId): List<ChatMessage> = io { env?.conversations?.messages(id) }.orEmpty()
    suspend fun attachmentData(message: ChatMessage): ByteArray? = io { env?.conversations?.attachmentData(message.id) }

    /** Written under an address we no longer have (after restoring a different key): it can only be read. */
    fun isReadOnly(c: Conversation) = identity?.let { it.address != c.owner } ?: false

    fun title(c: Conversation): String =
        if (c.kind == ConversationKind.GROUP) c.title ?: "Group" else c.members.firstOrNull()?.let { contact(it) }?.displayName ?: "Former contact"

    fun name(address: TransportAddress): String = if (address == identity?.address) "You" else contact(address)?.displayName ?: "Someone"

    /** Members whose key changed and hasn't been scanned in person. */
    fun keyChangedMembers(c: Conversation) = c.members.mapNotNull { contact(it) }.filter { it.needsKeyChangeWarning }

    suspend fun openChat(contact: Contact): ConversationId = lasting {
        val m = messenger ?: throw MessagingException(MessagingError.NO_RECIPIENTS)
        io { m.directConversation(contact) }.id.also { reloadConversations() }
    }

    suspend fun createGroup(title: String, members: List<Contact>): ConversationId = lasting {
        val m = messenger ?: throw MessagingException(MessagingError.NO_RECIPIENTS)
        io { m.createGroup(title, members) }.id.also { reloadConversations() }
    }

    suspend fun send(text: String, id: ConversationId) = perform { it.send(text, id) }
    suspend fun send(attachment: OutgoingAttachment, id: ConversationId) = perform { it.send(attachment, id) }
    suspend fun setPgp(on: Boolean, id: ConversationId) = perform { it.setPgp(on, id) }

    /** True if it was sent. */
    private suspend fun perform(action: (Messenger) -> ChatMessage): Boolean = lasting {
        val m = messenger
        sendError = if (m == null) "Couldn't send: messaging hasn't started yet. Try again in a moment."
            else try { io { action(m) }; null } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; describe(e) }
        reloadConversations()
        sendError == null
    }

    // Key backup

    /** The person's chosen backup file, or null when tests keep the backup in a folder. */
    val backupFile: BackupFile? get() = env?.backupFile

    suspend fun refreshBackupStatus() {
        val e = env
        val id = identity
        backupStatus = if (e == null || id == null) KeyBackupLedger.Status.None else io { e.ledger.status(KeyBackupContents(id, e.contacts.all())) }
    }

    /** A backup that its passphrase opened. [file] is where the person picked it, to be remembered once it's restored. */
    class OpenedBackup(val contents: KeyBackupContents, val sealed: ByteArray, val file: Uri?)
    private var foundFile: Uri? = null

    /** Onboarding: looks for a backup in the place this phone last used. */
    suspend fun lookForBackup() {
        val e = env ?: return
        if (identity == null && foundFile == null) foundBackup = io { try { e.backups.fetch() } catch (_: java.io.IOException) { null } }
    }

    /** Onboarding: the person picked their backup file. */
    suspend fun chooseBackup(uri: Uri) { foundBackup = fetchBackup(uri); foundFile = uri }

    /** The backup in [picked], or in the place used last. A picked file isn't remembered until its passphrase has opened it. */
    suspend fun fetchBackup(picked: Uri? = null): ByteArray {
        val data = io { if (picked != null) env?.backupFile?.read(picked) else env?.backups?.fetch() } ?: throw KeyBackupException.NoBackup()
        if (!KeyBackup.looksLikeBackup(data)) throw KeyBackupException.NotABackup()
        return data
    }

    /** Takes about a second (Argon2). */
    suspend fun openBackup(sealed: ByteArray, passphrase: String, picked: Uri? = foundFile): OpenedBackup =
        withContext(Dispatchers.Default) { OpenedBackup(env!!.keyBackup.open(sealed, passphrase), sealed, picked) }

    /** Whether restoring would replace this phone's key with a different one, which contacts don't know. */
    suspend fun restoreChangesKey(backup: OpenedBackup): Boolean {
        val id = identity ?: return false
        return io { SealedCrypto.publicKey(PgpPrivateKey(backup.contents.privateKey)).fingerprint } != id.fingerprint
    }

    /** Same key, mailbox, address and contacts as when the backup was made. Contacts here are replaced; chats stay. */
    suspend fun restore(backup: OpenedBackup) = alone {
        val e = env ?: throw KeyBackupException.NoBackup()
        messenger = null   // it holds the identity that is about to be replaced
        val id = try {
            io {
                e.restore(backup.contents).also { id ->
                    backup.file?.let { e.backupFile?.choose(it) }
                    e.ledger.record(KeyBackupContents(id, e.contacts.all()), backup.sealed, backup.contents.createdAt)
                }
            }
        } catch (failure: Exception) {
            // Opening again finishes a restore that had begun, so the key and the contacts always belong together.
            io { e.close() }; env = null; reopen()
            throw failure
        }
        foundFile = null
        use(id)
        contacts = io { e.contacts.all() }
        foundBackup = null
        becomeReady()
        refreshBackupStatus()
    }

    fun skipRestore() { foundBackup = null; foundFile = null }

    /** Seals the identity and contacts and replaces the backup. With [checkingExisting], the passphrase must open the present one. [to] is a file just picked, remembered once the backup is in it. */
    suspend fun backUp(passphrase: String, checkingExisting: Boolean, to: Uri? = null) = lasting {
        val e = env ?: return@lasting
        val id = identity ?: return@lasting
        try { io {
            if (checkingExisting) e.keyBackup.open(fetchBackup(to), passphrase)
            val contents = KeyBackupContents(id, e.contacts.all())
            val sealed = e.keyBackup.seal(contents, passphrase)
            // From the moment the old backup is being replaced until the new one is read back, there is no backup to rely on.
            val file = e.backupFile
            if (to != null && file != null) { file.write(to, sealed) { e.ledger.clear() }; file.choose(to) } else e.backups.save(sealed) { e.ledger.clear() }
            e.ledger.record(contents, sealed)
        } } finally { refreshBackupStatus() }
        offerBackup = false
    }

    suspend fun deleteBackup() = lasting {
        val e = env ?: return@lasting
        io { e.backups.delete(); e.ledger.clear() }
        refreshBackupStatus()
    }

    /** Only while the backup is up to date and still where it was put, so the key and contacts can be restored. */
    suspend fun eraseFromDevice() = alone {
        val e = env ?: return@alone
        check(backupStatus is KeyBackupLedger.Status.UpToDate) { "back up first" }
        if (!io { e.ledger.matches(fetchBackup()) }) throw KeyBackupException.Changed()
        messenger = null
        io { e.erase(); prefs.edit(commit = true) { clear() } }
        env = null
        reopen()
    }

    /** Tests and demo data: use other stores. */
    suspend fun switchTo(options: Environment.Options) = alone {
        messenger = null
        io { env?.close() }
        env = null
        this.options = options
        reopen()
    }

    val environment: Environment? get() = env

    companion object {
        const val OFFERED_ONCE = "backup.offeredOnce"
        const val OLD_IDENTITY = "This chat belongs to the key you had before. You can read it, but not write in it. Start a new chat instead."

        fun describe(p: KeystoreKeyWrapper.Protection) = when (p) {
            KeystoreKeyWrapper.Protection.STRONGBOX -> "StrongBox security chip"
            KeystoreKeyWrapper.Protection.HARDWARE -> "Android Keystore hardware"
            KeystoreKeyWrapper.Protection.SOFTWARE -> if (TestHooks.isDemo) "Android Keystore" else "Android Keystore (software)"
        }

        fun describe(e: Exception): String = when (e) {
            is MessagingException -> when (e.error) {
                MessagingError.ATTACHMENT_TOO_LARGE -> "That file is too large. Attachments can be up to ${MAX_ATTACHMENT_BYTES / 1_048_576} MB."
                MessagingError.NO_RECIPIENTS -> "No one in this chat can receive messages: they're no longer your contacts."
                MessagingError.GROUP_TOO_LARGE -> "Groups can have up to $MAX_GROUP_MEMBERS people, including you."
                MessagingError.MESSAGE_TOO_LONG -> "That message is too long. Send it in parts, or as a file."
                MessagingError.EMPTY_MESSAGE -> "Couldn't send: the message is empty."
                MessagingError.OLD_IDENTITY -> OLD_IDENTITY
                MessagingError.UNKNOWN_CONVERSATION -> "Couldn't send: this chat no longer exists."
            }
            else -> "Couldn't send: ${e.message ?: e.javaClass.simpleName}"
        }

        fun describeBackup(e: Exception): String = when (e) {
            is KeyBackupException.WrongPassphraseOrDamaged -> "That passphrase doesn't open the backup. Check each word against your written copy."
            is KeyBackupException.PassphraseTooShort -> "Use at least ${Passphrase.MINIMUM_LENGTH} characters, or the six suggested words."
            is KeyBackupException.UnsupportedVersion -> "This backup was made by a newer version. Update the app, then try again."
            is KeyBackupException.Damaged -> "The backup is damaged and can't be restored."
            is KeyBackupException.TooLarge -> "That file is too large to be a backup."
            is KeyBackupException.NotABackup -> "That file isn't a ${Brand.ASCII_NAME} backup. It was left as it is."
            is KeyBackupException.Changed -> "The backup file has changed since it was last checked here. Back up again first."
            is KeyBackupException.NoBackup -> "The backup file can't be found. Choose it again."
            else -> "Couldn't use the backup file: ${e.message ?: e.javaClass.simpleName}"
        }
    }
}
