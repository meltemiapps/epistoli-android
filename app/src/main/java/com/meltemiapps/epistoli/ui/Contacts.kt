package com.meltemiapps.epistoli.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.meltemiapps.epistoli.*
import com.meltemiapps.epistoli.R
import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.crypto.Fingerprint
import com.meltemiapps.epistoli.keys.ContactCodeError
import com.meltemiapps.epistoli.keys.ContactCodeException
import com.meltemiapps.epistoli.keys.ContactCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** The QR button's page: "My code" and "Scan". */
@Composable
fun AddContactScreen(startWithScan: Boolean) {
    var scan by rememberSaveable { mutableStateOf(startWithScan) }
    Page("Add contact", LocalRouter.current::back) {
        Segmented(scan, listOf(false to "My code", true to "Scan"), "keyexchange.mode") { scan = it }
        if (scan) Scan() else MyCode()
    }
}

/** Error correction level M (15%): survives screen glare and a slightly dirty lens. ZXing picks alphanumeric mode for our Base45 text. */
fun qrBitmap(text: String): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 1))
    val pixels = IntArray(m.width * m.height) { if (m[it % m.width, it / m.width]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(pixels, m.width, m.height, Bitmap.Config.ARGB_8888)
}

@Composable
private fun ColumnScope.MyCode() {
    val model = LocalModel.current
    val context = LocalContext.current
    val id = model.identity ?: return
    val code = model.myCode ?: return
    var copied by remember { mutableStateOf(false) }
    val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, code) { value = withContext(Dispatchers.Default) { qrBitmap(code).asImageBitmap() } }
    Card(spacing = 14.dp, padding = 20.dp, radius = 28.dp, align = Alignment.CenterHorizontally) {
        Box(Modifier.widthIn(max = 300.dp).fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(20.dp)).background(Color.White).padding(12.dp)) {
            image?.let { Image(it, "QR code for ${id.displayName}", Modifier.testTag("mycode.qr").fillMaxSize(), filterQuality = FilterQuality.None) }
        }
        Text(id.displayName, size = 17.sp, weight = Semi)
        FingerprintView(id.fingerprint)
        Text("Holds your public key, its fingerprint and how to reach you. Never your private key. Let the other person scan it, then scan theirs.", size = 13.sp, alpha = 0.92f, align = TextAlign.Center)
    }
    Button(if (copied) "Copied" else "Copy code as text", Modifier.testTag("mycode.copy"), ButtonKind.SOFT, icon = if (copied) Icon.CHECK else Icon.COPY) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("code", code))
        copied = true
    }
    Caption("Someone who adds you from copied text will see you as Unverified until they scan this code in person.", Modifier.fillMaxWidth(), TextAlign.Center)
}

@Composable
private fun ColumnScope.Scan() {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val router = LocalRouter.current
    val scope = rememberCoroutineScope()
    val app = stringResource(R.string.app_name)
    val pasteField = rememberTextFieldState()
    val pasted = pasteField.string
    var error by remember { mutableStateOf<String?>(null) }
    val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    fun granted() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var allowed by remember { mutableStateOf(granted()) }
    /** Refused for good: only the system settings can turn it on. */
    var blocked by remember { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { allowed = granted(); onPauseOrDispose {} }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        blocked = !it && activity?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == false
    }

    fun check(text: String, source: KeySource) {
        scope.launch {
            try { error = null; router.open(Route.CheckCode(withContext(Dispatchers.Default) { ContactCodec.read(text, source) })) }
            catch (e: ContactCodeException) { error = message(e.error, app) }
        }
    }

    Card(spacing = 14.dp, padding = 20.dp, radius = 28.dp, align = Alignment.CenterHorizontally) {
        Box(Modifier.size(250.dp).clip(RoundedCornerShape(24.dp)).background(Color.Black.copy(alpha = 0.45f)), Alignment.Center) {
            if (hasCamera && allowed) Scanner(Modifier.matchParentSize()) { check(it, KeySource.SCANNED_IN_PERSON) }
            Box(Modifier.size(170.dp).border(3.dp, Color.White.copy(alpha = 0.9f), RoundedCornerShape(18.dp)))
            Box(Modifier.align(if (hasCamera && !allowed) Alignment.Center else Alignment.BottomCenter).padding(horizontal = 12.dp, vertical = 14.dp)) {
                when {
                    !hasCamera -> Text("No camera on this device", size = 13.sp, alpha = 0.9f)
                    allowed -> Text("Camera", size = 13.sp, alpha = 0.9f)
                    blocked -> Button("Turn on camera in Settings", Modifier.testTag("scan.settings"), ButtonKind.SOFT, 40.dp) {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
                    }
                    else -> Button("Allow camera", Modifier.testTag("scan.allow").width(160.dp), height = 40.dp) { permission.launch(Manifest.permission.CAMERA) }
                }
            }
        }
        Text("Point at the other person's $app code", size = 14.sp, alpha = 0.95f, align = TextAlign.Center)
        Text("Scanning in person marks the contact as Verified.", size = 13.sp, alpha = 0.85f, align = TextAlign.Center)
    }
    Card {
        Text("Or paste a code", weight = Semi)
        Field(pasteField, "Code", "scan.paste.field", prompt = "KEY:…", size = 12.sp, mono = true, lines = TextFieldLineLimits.MultiLine(3, 6),
            options = KeyboardOptions(KeyboardCapitalization.Characters, autoCorrectEnabled = false))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button("Paste", Modifier.testTag("scan.paste").weight(0.4f), ButtonKind.SOFT, 44.dp, Icon.COPY) {
                val text = context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                if (!text.isNullOrEmpty()) { pasteField.setTextAndPlaceCursorAtEnd(text.take(20_000)); check(pasteField.string, KeySource.RECEIVED_OTHERWISE) }
            }
            Button("Check code", Modifier.testTag("scan.paste.check").weight(0.6f), height = 44.dp, enabled = pasted.isNotEmpty()) { check(pasted, KeySource.RECEIVED_OTHERWISE) }
        }
        error?.let { ErrorBanner(it, "scan.error") }
        Caption("A code you received as text, by message or email, adds the contact as Unverified.")
    }
}

private fun message(e: ContactCodeError, app: String) = when (e) {
    ContactCodeError.NOT_A_CONTACT_CODE -> "That isn't a $app code."
    ContactCodeError.UNSUPPORTED_VERSION -> "This code was made by a newer version of $app. Update the app and try again."
    ContactCodeError.OLDER_VERSION -> "This code was made by an older test version of $app. Ask them to update and show their code again."
    ContactCodeError.DAMAGED -> "The code is damaged or incomplete. Copy it again, or scan it in person."
    ContactCodeError.INVALID_KEY -> "The key in this code can't be used. Ask for a new code."
    ContactCodeError.FINGERPRINT_MISMATCH -> "The code doesn't match its key. Don't use it; scan the code in person instead."
}

@Composable
fun CheckCodeScreen(offer: OfferedKey) {
    val model = LocalModel.current
    val router = LocalRouter.current
    val scope = rememberCoroutineScope()
    val app = stringResource(R.string.app_name)
    val nameField = rememberTextFieldState(offer.displayName)
    val name = nameField.string
    var error by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    Page("Check code", router::back) {
        val preview = try { Result.success(model.preview(offer)) } catch (e: KeyOfferException) { Result.failure(e) }
        val failure = preview.exceptionOrNull()
        if (failure != null) {
            val own = failure is KeyOfferException.OwnCode
            Card(Modifier.testTag("result.refused").semantics(mergeDescendants = true) {}, 10.dp, 24.dp, 28.dp, Alignment.CenterHorizontally) {
                Icon(if (own) Icon.PERSON else Icon.WARNING, 48.dp)
                Text(if (own) "This is your own code" else if (failure is KeyOfferException.NewAddressNeedsScan) "Scan this code in person" else "Key already in use", size = 20.sp, weight = FontWeight.Bold)
                Text(if (failure is KeyOfferException.NewAddressNeedsScan) "This is a new code for ${failure.name}, whose key you checked in person. To be sure it comes from them, scan it from their phone." else if (failure is KeyOfferException.KeyBelongsToAnotherContact) "This key belongs to your contact ${failure.name}. Codes can't be shared between people." else "Scan a family member's code instead.",
                    size = 15.sp, alpha = 0.9f, align = TextAlign.Center)
            }
            return@Page
        }
        val (contact, outcome) = preview.getOrThrow()
        val shown = if (outcome == KeyOfferOutcome.Added) offer.displayName else contact.displayName
        Card(padding = 20.dp, radius = 28.dp, align = Alignment.CenterHorizontally) {
            Text(shown, size = 20.sp, weight = FontWeight.Bold, align = TextAlign.Center)
            VerificationBadge(contact.isVerified)
            FingerprintView(Fingerprint(offer.fingerprint), title = "Fingerprint")
        }
        when (outcome) {
            KeyOfferOutcome.Added -> {
                Card {
                    Text("Name", size = 13.sp, weight = Semi)
                    Field(nameField, "Name", "result.name", prompt = "Name")
                }
                // On Android a new key comes with a new address, so it can't be matched to the old contact by itself.
                val namesake = model.contacts.firstOrNull { it.displayName.trimmed().equals(name.trimmed(), ignoreCase = true) }
                if (namesake != null) Note(Icon.WARNING, "You already have a contact named ${namesake.displayName}, with a different key. If this is the same person with a new phone, they have a new key: check it with them in person. If not, this could be someone pretending to be ${namesake.displayName}.", "result.namesake")
                if (offer.source == KeySource.RECEIVED_OTHERWISE) UnverifiedNote(name)
                else Note(Icon.SEAL, "Verified in person. If ${if (name.isEmpty()) "their" else "$name's"} key ever changes, you'll be warned before sending.")
            }
            is KeyOfferOutcome.KeyChanged -> if (outcome.warning) KeyChangeWarning(shown, app) else Note(Icon.SHIELD, "New key scanned in person. The old key is kept in the key history.")
            is KeyOfferOutcome.Moved -> Note(Icon.CHECK, "The same key, with a new code: $shown now uses another Google Drive. Your chat with them goes on.", "result.moved")
            KeyOfferOutcome.Verified -> Note(Icon.SEAL, "You scanned this code in person. The contact is now Verified.")
            KeyOfferOutcome.Unchanged -> Note(Icon.CHECK, "You already have this key.")
        }
        if (model.usesDrive && com.meltemiapps.epistoli.drive.DriveRef.of(offer.address) == null) Note(Icon.WARNING, "This code is from an iPhone or from the first test version. You can save it, but messages between you can't be delivered.", "result.unreachable")
        Button(when (outcome) { KeyOfferOutcome.Added -> "Add contact"; is KeyOfferOutcome.KeyChanged -> "Use new key"; KeyOfferOutcome.Verified -> "Mark as Verified"; is KeyOfferOutcome.Moved -> "Use new code"; KeyOfferOutcome.Unchanged -> "Done" },
            Modifier.testTag("result.accept"), busy = working) {
            working = true
            scope.launch {
                try { router.show(Route.ContactPage(model.accept(offer, name).id)) }
                catch (e: KeyOfferException) { error = "Couldn't save: ${e.message}" } catch (e: android.database.SQLException) { error = "Couldn't save: ${e.message}" }
                working = false
            }
        }
        error?.let { ErrorBanner(it) }
    }
}

@Composable
fun ContactScreen(id: UUID) {
    val model = LocalModel.current
    val router = LocalRouter.current
    val scope = rememberCoroutineScope()
    val app = stringResource(R.string.app_name)
    var renaming by remember { mutableStateOf(false) }
    var confirmingDelete by remember { mutableStateOf(false) }
    var confirmingBlock by remember { mutableStateOf(false) }
    var reporting by remember { mutableStateOf(false) }
    val contact = model.contact(id) ?: return Empty("No contact", Icon.PERSON)
    val name = contact.displayName
    Page(name, router::back) {
        if (contact.needsKeyChangeWarning) KeyChangeBanner(name)
        Card(padding = 20.dp, radius = 28.dp, align = Alignment.CenterHorizontally) {
            Avatar(name, 64.dp)
            Text(name, size = 20.sp, weight = FontWeight.Bold, align = TextAlign.Center)
            VerificationBadge(contact.isVerified)
            FingerprintView(contact.shownFingerprint, title = "Fingerprint")
        }
        if (contact.isBlocked) Note(Icon.HAND, "You blocked $name. Their messages and invitations are dropped, and they aren't told.", "contact.blockedNote")
        if (contact.needsKeyChangeWarning) KeyChangeWarning(name, app) else if (!contact.isVerified) UnverifiedNote(name)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button("Message $name", Modifier.testTag("contact.message"), height = 48.dp, icon = Icon.CHAT) { scope.launch { router.show(Route.Chat(model.openChat(contact))) } }
            Button("Scan $name's code in person", Modifier.testTag("contact.scan"), ButtonKind.SOFT, icon = Icon.SCAN) { router.open(Route.AddContact(scan = true)) }
            Button("Rename", Modifier.testTag("contact.rename"), ButtonKind.SOFT, icon = Icon.PENCIL) { renaming = true }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("KEY HISTORY", Modifier.padding(horizontal = 6.dp), size = 13.sp, weight = Semi, spacing = 0.6.sp, alpha = 0.9f)
            Column(Modifier.testTag("contact.history").glass(22.dp)) {
                contact.keys.asReversed().forEachIndexed { i, k ->
                    if (i > 0) Divider()
                    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                            Text(if (k.replacedAt == null) "Current key" else "Old key", size = 15.sp, weight = Semi)
                            Text(if (k.source == KeySource.SCANNED_IN_PERSON) "Scanned in person" else "Received as text", size = 12.sp, alpha = 0.85f)
                        }
                        Text(Fingerprint(k.fingerprint).grouped, size = 12.sp, mono = true)
                        Text(k.replacedAt?.let { "Used ${longTime(k.firstSeen)} – ${longTime(it)}" } ?: "Since ${longTime(k.firstSeen)}", size = 12.sp, alpha = 0.85f)
                    }
                }
            }
            Caption("Every key $name has used, newest first.", Modifier.padding(horizontal = 6.dp))
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (contact.isBlocked) Button("Unblock $name", Modifier.testTag("contact.unblock"), ButtonKind.SOFT, icon = Icon.HAND) { scope.launch { model.setBlocked(contact, false) } }
            else Button("Block $name…", Modifier.testTag("contact.block"), ButtonKind.DESTRUCTIVE, icon = Icon.HAND) { confirmingBlock = true }
            Button("Report $name…", Modifier.testTag("contact.report"), ButtonKind.DESTRUCTIVE, icon = Icon.REPORT) { reporting = true }
            Button("Delete contact…", Modifier.testTag("contact.delete"), ButtonKind.DESTRUCTIVE) { confirmingDelete = true }
        }
    }
    if (confirmingBlock) BlockDialog(contact, "Their messages and chat invitations will be dropped without telling them. Their key and your chats stay, and you can unblock them later.") { confirmingBlock = false }
    if (reporting) ReportSheet(contact, model.directChat(contact)) { reporting = false }
    if (renaming) {
        val field = rememberTextFieldState(name)
        Confirm("Rename", null, listOf(DialogAction("Save", "rename.save", enabled = field.string.trimmed().isNotEmpty()) { scope.launch { model.rename(contact, field.string) } }), onDismiss = { renaming = false }) {
            Field(field, "Name", "rename.field")
        }
    }
    if (confirmingDelete) Confirm("Delete $name?", "Their key, key history and your chat with them are removed from this phone. Groups you share stay. To add them again, scan their code.",
        listOf(DialogAction("Delete contact", "contact.confirmDelete", destructive = true) { scope.launch { router.back(); model.delete(contact) } }), onDismiss = { confirmingDelete = false })
}

@Composable
fun BlockDialog(contact: Contact, message: String, onDismiss: () -> Unit) {
    val model = LocalModel.current
    val scope = rememberCoroutineScope()
    Confirm("Block ${contact.displayName}?", message, listOf(DialogAction("Block", "confirmBlock", destructive = true) { scope.launch { model.setBlocked(contact, true) } }), onDismiss = onDismiss)
}

/** Says what will be sent, lets the person include recent messages (off by default), then opens their mail app. */
@Composable
fun ReportSheet(contact: Contact?, chat: ConversationId?, onDismiss: () -> Unit) = Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    val model = LocalModel.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val app = stringResource(R.string.app_name)
    var include by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val to = Brand.SUPPORT_EMAIL
    Screen(Modifier.semantics { testTagsAsResourceId = true }.testTag("report")) {
        PageColumn(top = 16.dp) {
            Text("Report${contact?.let { " ${it.displayName}" }.orEmpty()}", size = 28.sp, weight = FontWeight.Bold)
            Card(spacing = 10.dp) {
                Text("This opens an email to $to in your mail app. You can read and change it before you send it.", size = 14.sp)
                Text("It includes ${if (contact == null) "the chat's name" else "their name as saved on your phone and their key fingerprint"} and the app version. No messages are included unless you switch this on:", size = 14.sp, alpha = 0.9f)
                if (chat != null) {
                    Toggle("Include the last ${ReportEmail.MESSAGE_LIMIT} messages", include, "report.includeMessages") { include = it }
                    if (include) Text("They're copied into the email as plain text, so whoever reads the report can read them.", size = 12.sp, weight = Semi, color = Warning)
                }
            }
            Button("Write email", Modifier.testTag("report.write")) {
                scope.launch {
                    val lines = if (include && chat != null) model.messages(chat).map { ReportEmail.Line(it.sentAt, model.name(it.sender), ReportEmail.text(it.content)) } else null
                    val email = ReportEmail.make(to, app, contact?.displayName, contact?.shownFingerprint?.grouped, chat?.let { model.conversation(it) }?.let { model.title(it) }, lines, Brand.VERSION)
                    try { context.startActivity(email.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); onDismiss() } catch (_: android.content.ActivityNotFoundException) { failed = true }
                }
            }
            if (failed) Text("No mail app could open the email. Write to $to instead.", Modifier.testTag("report.failed"), size = 13.sp, weight = Semi)
            if (contact != null && model.contact(contact.id)?.isBlocked == false) Button("Block ${contact.displayName} too", Modifier.testTag("report.block"), ButtonKind.DESTRUCTIVE) { scope.launch { model.setBlocked(contact, true) } }
            Button("Cancel", Modifier.testTag("report.cancel"), ButtonKind.SOFT, onClick = onDismiss)
        }
    }
}
