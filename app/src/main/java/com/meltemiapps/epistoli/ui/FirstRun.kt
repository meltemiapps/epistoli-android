package com.meltemiapps.epistoli.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meltemiapps.epistoli.AppModel
import com.meltemiapps.epistoli.Brand
import com.meltemiapps.epistoli.R
import com.meltemiapps.epistoli.core.trimmed
import com.meltemiapps.epistoli.keys.KeyBackupException
import com.meltemiapps.epistoli.keys.KeyBackupLedger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Every file type: Android has none for our backups, and some file providers show them as something else. */
val ANY_FILE = arrayOf("*/*")

/** First launch: choose the name shown in "My code" and create the identity key, or restore a backup. */
@Composable
fun OnboardingScreen() {
    val model = LocalModel.current
    val scope = rememberCoroutineScope()
    val nameField = rememberTextFieldState()
    val name = nameField.string
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { error = null; try { model.chooseBackup(uri) } catch (e: CancellationException) { throw e } catch (e: Exception) { error = AppModel.describeBackup(e) } }
    }
    LaunchedEffect(Unit) { model.lookForBackup() }

    val connector = rememberDriveConnector { model.createIdentity(name, it) }
    fun create() {
        if (working || connector.working || name.trimmed().isEmpty()) return
        error = null
        if (model.usesDrive) return connector.start(choose = true)
        working = true
        scope.launch {
            try { model.createIdentity(name, null) } catch (e: CancellationException) { throw e } catch (e: Exception) { error = "Couldn't create your key: ${e.message}" } finally { working = false }
        }
    }

    Screen {
        PageColumn(top = 14.dp) {
            BrandHeader(Modifier.padding(bottom = 6.dp))
            val found = model.foundBackup
            if (found != null) FoundBackup(found) else {
                Card {
                    Text("What should your family see?", weight = Semi)
                    Field(nameField, "Your name", "onboarding.name", prompt = "Your name", onDone = ::create,
                        options = KeyboardOptions(KeyboardCapitalization.Words, imeAction = ImeAction.Done))
                    Text("This name is shown in your code. Your family can rename you on their phones.", size = 13.sp, alpha = 0.9f)
                }
                Button("Create my key", Modifier.testTag("onboarding.create"), enabled = name.trimmed().isNotEmpty(), busy = working || connector.working, onClick = ::create)
                Caption("Next, Google asks which account to use.")
                (error ?: connector.error)?.let { ErrorBanner(it, "onboarding.error") }
                DriveNote()
                if (model.backupFile != null) Button("Restore from a backup file…", Modifier.testTag("onboarding.restore"), ButtonKind.SOFT) { picker.launch(ANY_FILE) }
            }
            TermsLine("onboarding.terms")
            if (found != null) error?.let { ErrorBanner(it, "onboarding.error") }
            Card(spacing = 6.dp) {
                Text("Your key", weight = Semi)
                Text("Your encryption key is made on this device. You can back it up to a file you choose, for example in your own Google Drive, locked with a passphrase only you know, so a new phone can keep the same key.", size = 14.sp, alpha = 0.95f)
            }
        }
    }
}

/** On every first-run screen: create key, backup found, Welcome back. */
@Composable
fun TermsLine(tag: String) = BasicText(buildAnnotatedString {
    append("By continuing you agree to the ")
    withLink(LinkAnnotation.Url(Brand.TERMS_URL, TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline)))) { append("Terms") }
}, Modifier.fillMaxWidth().testTag(tag), TextStyle(color = Color.White.copy(alpha = 0.9f), fontSize = 13.sp, textAlign = TextAlign.Center))

/** Onboarding: a backup of the key was found or chosen. */
@Composable
private fun ColumnScope.FoundBackup(sealed: ByteArray) {
    val model = LocalModel.current
    val scope = rememberCoroutineScope()
    val field = rememberSecretFieldState()
    val passphrase = field.string
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmingFresh by remember { mutableStateOf(false) }

    fun restore() {
        if (passphrase.isEmpty() || working) return
        working = true; error = null
        scope.launch {
            try { model.restore(model.openBackup(sealed, passphrase)) } catch (e: CancellationException) { throw e } catch (e: Exception) { error = AppModel.describeBackup(e) } finally { working = false }
        }
    }

    Card(spacing = 10.dp) {
        Labelled("A backup of your key was found", Icon.KEY, Modifier.testTag("restore.found"), size = 17.sp)
        Text("Restore it to keep the same key and contacts: your family won't notice a difference, and nobody needs to scan your code again.", size = 14.sp, alpha = 0.95f)
        PassphraseField(model.passphrases, "Backup passphrase", field, "restore.passphrase", "Backup passphrase", ::restore)
        error?.let { Text(it, Modifier.testTag("restore.error"), size = 14.sp, weight = Semi) }
    }
    Button("Restore my key", Modifier.testTag("restore.go"), enabled = passphrase.isNotEmpty(), busy = working, onClick = ::restore)
    Button("Start with a new key instead", Modifier.testTag("restore.skip"), ButtonKind.SOFT) { confirmingFresh = true }
    if (confirmingFresh) Confirm("Start with a new key?", "Your family won't recognise the new key. They'll need to add you again by scanning your new code in person. Your backup file stays as it is until you back up again.",
        listOf(DialogAction("New key", "restore.confirmFresh", destructive = true) { model.skipRestore() }), onDismiss = { confirmingFresh = false })
}

/** The app was installed again over data that was kept: keep the key, or restore a backup. */
@Composable
fun WelcomeBackScreen() {
    val model = LocalModel.current
    val scope = rememberCoroutineScope()
    var restoring by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Screen {
        PageColumn(top = 14.dp) {
            BrandHeader(Modifier.padding(bottom = 6.dp))
            Card(spacing = 10.dp) {
                Labelled("Welcome back", Icon.KEY, Modifier.testTag("welcome.title"), size = 17.sp)
                Text("Your key is still on this device from before ${stringResource(R.string.app_name)} was installed again. Your contacts and chats are here too.", size = 14.sp, alpha = 0.95f)
                model.identity?.let { FingerprintView(it.fingerprint, Modifier.fillMaxWidth().padding(vertical = 4.dp), "Your fingerprint") }
            }
            if (restoring) {
                RestoreForm("Restore your key and contacts from your backup file. If the backup holds a different key, you'll be asked before it replaces this one.", "Restore from backup") {}
                Button("Back", Modifier.testTag("welcome.back"), ButtonKind.SOFT) { restoring = false }
            } else {
                Button("Use the key on this device", Modifier.testTag("welcome.useKey")) {
                    scope.launch { try { model.useExistingKey() } catch (e: CancellationException) { throw e } catch (e: Exception) { error = "Couldn't continue: ${e.message}" } }
                }
                Caption("Same key, so nothing changes for your family. Your contacts and chats stay as they were.")
                Button("Restore from backup file", Modifier.testTag("welcome.restore"), ButtonKind.SOFT) { restoring = true }
                Caption("Replaces your key and contacts with the ones in your backup. Messages aren't in the backup.")
            }
            TermsLine("welcome.terms")
            error?.let { ErrorBanner(it) }
        }
    }
}

/** Backup file, passphrase, Restore, and a warning before a backup with a different key replaces this one. */
@Composable
fun ColumnScope.RestoreForm(intro: String, button: String, onDone: () -> Unit) {
    val model = LocalModel.current
    val scope = rememberCoroutineScope()
    val field = rememberSecretFieldState()
    val passphrase = field.string
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<AppModel.OpenedBackup?>(null) }
    /** A file picked just for this restore. */
    var picked by remember { mutableStateOf<android.net.Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) { picked = it; error = null } }

    suspend fun finish(backup: AppModel.OpenedBackup) { model.restore(backup); onDone() }
    fun run(body: suspend () -> Unit) {
        if (working) return
        working = true; error = null
        scope.launch { try { body() } catch (e: CancellationException) { throw e } catch (e: Exception) { error = AppModel.describeBackup(e) } finally { working = false } }
    }
    fun restore() {
        if (passphrase.isEmpty()) return
        run {
            val backup = model.openBackup(model.fetchBackup(picked), passphrase, picked)
            if (model.restoreChangesKey(backup)) pending = backup else finish(backup)
        }
    }

    Card(spacing = 10.dp) {
        Text("Your backup passphrase", weight = Semi)
        Text(intro, size = 13.sp, alpha = 0.9f)
        if (model.backupFile != null) {
            Button(if (picked != null) "Backup file chosen. Choose another…" else "Choose the backup file…", Modifier.testTag("restore.choose"), ButtonKind.SOFT, icon = Icon.DOCUMENT) { picker.launch(ANY_FILE) }
        }
        PassphraseField(model.passphrases, "Backup passphrase", field, "restore.passphrase", "Backup passphrase", ::restore)
        error?.let { Text(it, Modifier.testTag("restore.error"), size = 14.sp, weight = Semi) }
    }
    Button(button, Modifier.testTag("restore.go"), enabled = passphrase.isNotEmpty(), busy = working, onClick = ::restore)
    pending?.let { backup ->
        Confirm("Replace your key?", "This backup holds a different key from the one on this device. Contacts who don't know that key will need to scan your code in person. Your contacts here are replaced by the backup's. Chats written with the present key stay, but can only be read.",
            listOf(DialogAction("Replace my key", "restore.confirmKeyChange", destructive = true) { run { finish(backup) } }), onDismiss = { pending = null })
    }
}

@Composable
fun RestoreScreen() {
    val router = LocalRouter.current
    var done by remember { mutableStateOf(false) }
    Page("Restore from backup", router::back) {
        if (done) {
            Note(Icon.BACKUP, "Restored. Your key and contacts are the ones in your backup, and the backup is up to date.", "restore.done")
            Button("Done", Modifier.testTag("restore.finish"), onClick = router::back)
        } else RestoreForm("Your key and contacts are replaced by the ones in your backup file. Your chats stay.", "Restore") { done = true }
    }
}

const val ERASE_WORD = "ERASE"

/** The second confirmation is typing ERASE. */
@Composable
fun EraseScreen() {
    val model = LocalModel.current
    val router = LocalRouter.current
    val scope = rememberCoroutineScope()
    val field = rememberTextFieldState()
    val typed = field.string
    var error by remember { mutableStateOf<String?>(null) }
    val upToDate = model.backupStatus is KeyBackupLedger.Status.UpToDate
    Page("Erase key", router::back) {
        Card(spacing = 8.dp) {
            Labelled("This erases your key from this device", Icon.WARNING, tint = Warning)
            Text("Your key, your contacts, your chats and the key that protects them are deleted from this device. Your backup file stays, and so does what you sent, in your Google Drive, until you delete its folders there. To use ${stringResource(R.string.app_name)} again, restore the backup with your passphrase.", size = 14.sp)
        }
        Card(spacing = 10.dp) {
            Text("Type $ERASE_WORD to confirm", weight = Semi)
            Field(field, "Type $ERASE_WORD to confirm", "erase.field", prompt = ERASE_WORD, mono = true, options = KeyboardOptions(KeyboardCapitalization.Characters, autoCorrectEnabled = false))
        }
        Button("Erase key from this device", Modifier.testTag("erase.go"), ButtonKind.DESTRUCTIVE, enabled = typed == ERASE_WORD && upToDate) {
            scope.launch { try { model.eraseFromDevice() } catch (e: CancellationException) { throw e } catch (e: Exception) { error = if (!upToDate) "Back up first: your backup isn't up to date." else if (e is KeyBackupException) "Nothing was erased. " + AppModel.describeBackup(e) else "Couldn't erase: ${e.message}" } }
        }
        error?.let { ErrorBanner(it) }
    }
}
