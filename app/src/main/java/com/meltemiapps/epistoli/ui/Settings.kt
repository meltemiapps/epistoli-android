package com.meltemiapps.epistoli.ui

import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.input.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meltemiapps.epistoli.*
import com.meltemiapps.epistoli.core.nowSeconds
import com.meltemiapps.epistoli.keys.KeyBackupLedger
import com.meltemiapps.epistoli.keys.Passphrase
import com.meltemiapps.epistoli.messaging.MessagingException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen() {
    val model = LocalModel.current
    val router = LocalRouter.current
    val scope = rememberCoroutineScope()
    var debugMessage by remember { mutableStateOf<String?>(null) }
    Page("Settings", router::back) {
        Column(Modifier.glass(22.dp)) { SettingsRow("Appearance", Icon.PALETTE, "settings.appearance") { router.open(Route.AppearancePage) } }
        model.identity?.let { id ->
            Card(spacing = 10.dp) {
                Text("Your key", weight = Semi)
                ValueRow("Name", id.displayName)
                ValueRow("Protected by", model.keyProtection, "settings.keyprotection")
                FingerprintView(id.fingerprint, Modifier.fillMaxWidth().padding(vertical = 4.dp), "Your fingerprint")
                Caption("Your key is kept on this device. A backup is encrypted with your passphrase before it goes to the file you choose; without the passphrase nobody can open it.")
            }
            BackupCard()
        }
        if (BuildConfig.DEBUG && !TestHooks.isDemo) Card(spacing = 10.dp) {
            Text("Developer (Debug builds only)", weight = Semi)
            Button("Simulate new phone", Modifier.testTag("settings.debug.newphone"), ButtonKind.SOFT) { scope.launch { model.simulateNewPhone(); debugMessage = "New key created. Your name and address are unchanged." } }
            debugMessage?.let { Text(it, size = 13.sp, weight = Semi) }
            Caption("Replaces your key but keeps your name and address, as a new phone would. Use it to test the key-change warning on another device.")
        }
        Column(Modifier.glass(22.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(horizontal = 16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("Version"); Text(Brand.VERSION, Modifier.testTag("settings.version"), size = 15.sp, alpha = 0.85f)
            }
            Divider()
            SettingsRow("Acknowledgements", Icon.DOCUMENT, "settings.acknowledgements") { router.open(Route.Acknowledgements) }
        }
    }
}

@Composable
private fun SettingsRow(title: String, icon: Icon, tag: String, onClick: () -> Unit) =
    Row(Modifier.testTag(tag).fillMaxWidth().tap(onClick = onClick).heightIn(min = 50.dp).padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Icon(icon, 22.dp); Text(title, Modifier.weight(1f)); Icon(Icon.FORWARD, 15.dp, Color.White.copy(alpha = 0.6f))
    }

@Composable
private fun BackupCard() {
    val model = LocalModel.current
    val router = LocalRouter.current
    val scope = rememberCoroutineScope()
    var confirmingDelete by remember { mutableStateOf(false) }
    var confirmingErase by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val status = model.backupStatus
    val upToDate = status is KeyBackupLedger.Status.UpToDate
    Card(spacing = 10.dp) {
        Text("Backup", weight = Semi)
        Labelled(when (status) {
            KeyBackupLedger.Status.None -> "Not backed up"
            is KeyBackupLedger.Status.UpToDate -> "Backed up ${longTime(status.date)}"
            is KeyBackupLedger.Status.OutOfDate -> "Out of date: contacts changed since ${longTime(status.date)}"
        }, if (upToDate) Icon.CHECK_CIRCLE else Icon.WARNING, Modifier.testTag("settings.backup.status"), 15.sp, if (upToDate) Color.White else Warning)
        if (status == KeyBackupLedger.Status.None) Button("Back up now…", Modifier.testTag("settings.backup.create"), height = 46.dp) { router.open(Route.Backup(BackupMode.CREATE)) }
        else {
            Button("Back up now", Modifier.testTag("settings.backup.update"), height = 46.dp) { router.open(Route.Backup(BackupMode.UPDATE)) }
            Button("Change passphrase", Modifier.testTag("settings.backup.change"), ButtonKind.SOFT) { router.open(Route.Backup(BackupMode.CHANGE)) }
            Button("Delete backup…", Modifier.testTag("settings.backup.delete"), ButtonKind.DESTRUCTIVE, enabled = !working) { confirmingDelete = true }
        }
        Button("Restore from backup…", Modifier.testTag("settings.backup.restore"), ButtonKind.SOFT) { router.open(Route.Restore) }
        Button("Erase key from this device…", Modifier.testTag("settings.backup.erase"), ButtonKind.DESTRUCTIVE, enabled = upToDate && !working) { confirmingErase = true }
        if (!upToDate) Caption("Erasing is possible once your backup is up to date, so your key and contacts can be restored.")
        message?.let { Text(it, Modifier.testTag("settings.backup.message"), size = 13.sp, weight = Semi) }
        Caption("The backup holds your key, name and contacts with their keys, not your messages. Keep the file somewhere a new phone can reach, such as your own Google Drive. A new phone can restore it with your passphrase.")
    }
    if (confirmingDelete) Confirm("Delete your backup?", "The backup file is deleted. Your key stays on this phone, but a new phone will get a new key unless you back up again.",
        listOf(DialogAction("Delete backup", "settings.backup.confirmDelete", destructive = true) {
            working = true
            scope.launch {
                message = try { model.deleteBackup(); "Backup deleted." } catch (e: CancellationException) { throw e } catch (e: Exception) { AppModel.describeBackup(e) }
                working = false
            }
        }), onDismiss = { confirmingDelete = false })
    if (confirmingErase) Confirm("Erase your key from this device?", "Your key, contacts and chats are deleted from this device. You'll need your backup file and passphrase to restore them.",
        listOf(DialogAction("Continue", "settings.backup.confirmErase", destructive = true) { router.open(Route.Erase) }), onDismiss = { confirmingErase = false })
}

enum class BackupMode(val title: String) {
    /** The first backup: choose a passphrase. */
    CREATE("Back up your key"),
    /** Again with the same passphrase, which must open the present backup. */
    UPDATE("Back up now"),
    CHANGE("Change passphrase"),
}

/**
 * The passphrase is used once, to seal the backup, and never stored. A new passphrase is typed again
 * from the written copy ("Check your words") before anything is saved.
 */
@Composable
fun BackupScreen(initial: BackupMode) {
    val model = LocalModel.current
    val router = LocalRouter.current
    val scope = rememberCoroutineScope()
    val rules = model.passphrases
    var mode by remember { mutableStateOf(initial) }
    var own by remember { mutableStateOf(false) }
    var words by remember { mutableStateOf(rules.generate()) }
    val ownField = rememberSecretFieldState()
    val ownText = ownField.string
    val existingField = rememberSecretFieldState()
    val existing = existingField.string
    /** The chosen passphrase while "Check your words" asks for it again. */
    var checking by remember { mutableStateOf<String?>(null) }
    val checkField = rememberSecretFieldState()
    val check = checkField.string
    var wroteItDown by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(false) }
    /** What to seal once the person has said where the file goes. */
    var waiting by remember { mutableStateOf<String?>(null) }
    SecureWindow()

    fun save(passphrase: String) {
        if (working) return
        working = true; error = null
        scope.launch {
            try { model.backUp(passphrase, checkingExisting = mode == BackupMode.UPDATE); done = true; checking = null }
            catch (e: CancellationException) { throw e } catch (e: Exception) { error = AppModel.describeBackup(e) } finally { working = false }
        }
    }
    val createFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val passphrase = waiting; waiting = null
        if (uri != null && passphrase != null) scope.launch { model.useBackupFile(uri); save(passphrase) }
        else error = "Nothing was backed up: no place was chosen for the file."
    }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) scope.launch { model.useBackupFile(uri); error = null } }

    fun saveNew(chosen: String) {
        if (!rules.matches(check, chosen)) { error = "That doesn't match the passphrase you chose. Compare it with your written copy word by word, or go back and look again."; return }
        // A new backup asks where to keep the file; a new passphrase replaces the present file.
        scope.launch {
            val reachable = model.backupFile == null || (mode == BackupMode.CHANGE && try { model.fetchBackup(); true } catch (_: Exception) { false })
            if (reachable) save(chosen) else { waiting = chosen; createFile.launch("${Brand.ASCII_NAME}-backup.epkb") }
        }
    }

    Page(if (done) initial.title else mode.title, router::back) {
        val chosen = checking
        if (done) {
            Note(Icon.BACKUP, "Backed up. A new or reset phone can restore your key and contacts from this file with your passphrase.", "backup.done")
            Button("Done", Modifier.testTag("backup.finish"), onClick = router::back)
        } else if (chosen != null) {
            Card(spacing = 10.dp) {
                Text("Check your words", weight = Semi)
                Text("Type your passphrase again from what you wrote down, not from memory. Nothing is backed up until it matches.", size = 14.sp, alpha = 0.95f)
                PassphraseField(rules, "Your passphrase", checkField, "backup.check", "Passphrase again") { if (check.isNotEmpty()) saveNew(chosen) }
                Caption(if (rules.isWordPassphrase(chosen)) "Capitals, extra spaces and hyphens between the words don't matter." else "Your own passphrase must match exactly, including capitals.")
            }
            error?.let { ErrorBanner(it, "backup.error") }
            Button(if (mode == BackupMode.CHANGE) "Check and change passphrase" else "Check and back up", Modifier.testTag("backup.checkSave"), enabled = check.isNotEmpty(), busy = working) { saveNew(chosen) }
            Button("Back", Modifier.testTag("backup.checkBack"), ButtonKind.SOFT, enabled = !working) { checking = null; checkField.clearText(); error = null }
        } else {
            if (mode == BackupMode.UPDATE) {
                Card(spacing = 10.dp) {
                    Text("Your backup passphrase", weight = Semi)
                    PassphraseField(rules, "Passphrase", existingField, "backup.existing", "Backup passphrase") { if (existing.isNotEmpty()) save(existing) }
                    Text("Your contacts and keys are sealed again with the same passphrase and replace the backup in your file.", size = 13.sp, alpha = 0.9f)
                }
                if (error != null && model.backupFile != null) Button("Choose the backup file…", Modifier.testTag("backup.choose"), ButtonKind.SOFT, icon = Icon.DOCUMENT) { openFile.launch(ANY_FILE) }
                Button("Forgot it? Choose a new passphrase", Modifier.testTag("backup.forgot"), ButtonKind.SOFT) { mode = BackupMode.CHANGE; error = null }
            } else {
                Card(spacing = 10.dp) {
                    Text("Your backup is locked with a passphrase", weight = Semi)
                    Text("Your key and contacts are encrypted on this phone before they go to your backup file. Only this passphrase opens them.", size = 14.sp, alpha = 0.95f)
                    Segmented(own, listOf(false to "Suggested words", true to "My own"), "backup.choice") { own = it }
                }
                if (!own) Card(spacing = 10.dp) {
                    Text("Write down these six words", weight = Semi)
                    Text(words, Modifier.testTag("backup.words").fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.25f)).padding(12.dp), size = 22.sp, weight = Semi, mono = true, lineHeight = 32.sp)
                    Button("Suggest other words", Modifier.testTag("backup.other"), ButtonKind.SOFT, 40.dp) { words = rules.generate() }
                    Caption("Six random words from a list of 7,776. Type them in this order; capitals and extra spaces don't matter.")
                } else Card(spacing = 10.dp) {
                    Text("Choose a passphrase", weight = Semi)
                    PassphraseField(rules, "At least ${Passphrase.MINIMUM_LENGTH} characters", ownField, "backup.own", "New passphrase")
                    val n = rules.length(ownText)
                    Text(if (n < Passphrase.MINIMUM_LENGTH) "$n of ${Passphrase.MINIMUM_LENGTH} characters" else "Long enough", size = 12.sp, weight = Semi, alpha = 0.9f)
                }
                Card(spacing = 8.dp) {
                    Labelled("If you lose this passphrase, the backup can't be recovered", Icon.WARNING, tint = Warning)
                    Text("Nobody can reset it or open the backup without it, not even us. Write it on paper and keep it somewhere safe, away from this phone.", size = 14.sp)
                    Toggle("I've written down my passphrase", wroteItDown, "backup.wroteItDown") { wroteItDown = it }
                    Caption(if (mode == BackupMode.CHANGE) "Your backup is sealed again with the new passphrase. The old one stops working." else "Next you choose where to keep the backup file, for example in your own Google Drive.")
                }
            }
            error?.let { ErrorBanner(it, "backup.error") }
            val passphrase = when { mode == BackupMode.UPDATE -> existing.ifEmpty { null }; !wroteItDown -> null; !own -> words; rules.isAcceptable(ownText) -> ownText; else -> null }
            Button(if (mode == BackupMode.CHANGE) "Change passphrase" else "Back up now", Modifier.testTag("backup.save"), enabled = passphrase != null, busy = working) {
                if (passphrase == null) return@Button
                error = null
                if (mode == BackupMode.UPDATE) save(passphrase) else { checkField.clearText(); checking = passphrase }
            }
        }
    }
}

/** While the passphrase is on screen, screenshots and the recent-apps picture are blank. */
@Composable
private fun SecureWindow() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        if (!TestHooks.isDemo) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

@Composable
fun AppearanceScreen() {
    val appearance = LocalAppearance.current
    val router = LocalRouter.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    // Android's photo picker: no permission, and the app only sees the one photo picked.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            error = try {
                val data = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { it.readNBytesCompat(60 * 1024 * 1024) } } ?: throw java.io.IOException("it can't be opened")
                appearance.usePhoto(data); null
            } catch (e: java.io.IOException) { "Couldn't use this photo: ${e.message}" } catch (e: SecurityException) { "Couldn't use this photo: ${e.message}" }
        }
    }
    Page("Appearance", router::back) {
        Card {
            Text("Background", weight = Semi)
            Text("Pick a photo, for example the same one as your wallpaper. The glass and accent colour follow it.", size = 13.sp, alpha = 0.9f)
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                for (p in BackgroundPreset.entries) {
                    val on = appearance.choice == Appearance.Choice.Preset(p)
                    val shape = RoundedCornerShape(16.dp)
                    Box(Modifier.testTag("appearance.${p.key}").weight(1f).height(92.dp).clip(shape).tap { scope.launch { appearance.select(p) } }.semantics { selected = on; contentDescription = p.label }
                        .border(if (on) 3.dp else 1.dp, Color.White.copy(alpha = if (on) 1f else 0.4f), shape), Alignment.BottomCenter) {
                        Canvas(Modifier.matchParentSize()) { p.gradient.draw(this) }
                        Text(p.label, Modifier.padding(bottom = 6.dp), size = 11.sp, weight = Semi, maxLines = 1)
                    }
                }
            }
            Button(if (appearance.choice == Appearance.Choice.Photo) "Choose another photo…" else "Choose from Photos…", Modifier.testTag("appearance.photos"), ButtonKind.SOFT) {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            error?.let { Text(it, size = 13.sp, weight = Semi) }
        }
        Card(spacing = 10.dp) {
            Text("Privacy", weight = Semi)
            Text(PrivacyCopy.text(), Modifier.testTag("appearance.privacy"), size = 14.sp, alpha = 0.95f)
        }
    }
}

@Composable
fun AcknowledgementsScreen() {
    val router = LocalRouter.current
    val context = LocalContext.current
    val entries by produceState<List<Acknowledgement>>(emptyList()) { value = withContext(Dispatchers.IO) { Acknowledgements.bundled(context) } }
    Page("Acknowledgements", router::back) {
        Column(Modifier.glass(28.dp)) {
            entries.forEachIndexed { i, e ->
                Row(Modifier.testTag("ack.${e.name}").fillMaxWidth().tap { router.open(Route.AcknowledgementPage(e)) }.padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) { Text(e.name, weight = Semi); Text("${e.version} · ${e.licence}", size = 13.sp, alpha = 0.88f) }
                    Icon(Icon.FORWARD, 15.dp, Color.White.copy(alpha = 0.6f))
                }
                if (i < entries.size - 1) Divider()
            }
        }
        Caption("This app is free software under the GNU General Public License v3.0. It includes these components, each under its own licence.")
    }
}

@Composable
fun AcknowledgementScreen(e: Acknowledgement) = Page(e.name, LocalRouter.current::back) {
    Card(spacing = 10.dp) { ValueRow("Version", e.version); ValueRow("Licence", e.licence); ValueRow("Source", e.source); ValueRow("Used for", e.use) }
    Card { SelectionContainer { Text(e.licenceText, size = 12.sp, mono = true) } }
}
