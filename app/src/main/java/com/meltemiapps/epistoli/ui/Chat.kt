package com.meltemiapps.epistoli.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.core.content.FileProvider
import com.meltemiapps.epistoli.AppModel
import com.meltemiapps.epistoli.Features
import com.meltemiapps.epistoli.NOT_DELIVERED
import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.messaging.ChatMessage
import com.meltemiapps.epistoli.messaging.Conversation
import com.meltemiapps.epistoli.messaging.MessagingException
import com.meltemiapps.epistoli.messaging.OutgoingAttachment
import com.meltemiapps.epistoli.readNBytesCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

/** A chat: floating glass header with the PGP chip, explanation banner, bubbles, composer. */
@Composable
fun ChatScreen(id: ConversationId) {
    val model = LocalModel.current
    val router = LocalRouter.current
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val conversation = model.conversation(id) ?: return Empty("No chat", Icon.CHATS)
    val messages by produceState<List<ChatMessage>?>(null, id, model.revision) { value = model.messages(id) }
    val draft = rememberTextFieldState()
    var attaching by remember { mutableStateOf(false) }
    var confirmingPgpOff by remember { mutableStateOf(false) }
    var confirmingBlock by remember { mutableStateOf(false) }
    var reporting by remember { mutableStateOf(false) }
    /** A send waiting for the key-change warning to be answered. */
    var pending by remember { mutableStateOf<(suspend () -> Unit)?>(null) }
    /** The warning is shown before the first send of each visit to the chat. */
    var warned by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<ImageBitmap?>(null) }
    val changed = model.keyChangedMembers(conversation)
    val readOnly = model.isReadOnly(conversation)
    val other = if (conversation.kind == ConversationKind.DIRECT) conversation.members.firstOrNull()?.let { model.contact(it) } else null

    fun guarded(action: suspend () -> Unit) { if (changed.isEmpty() || warned) scope.launch { action() } else pending = action }
    fun import(uri: Uri?, what: String, source: AttachmentSource) {
        if (uri == null) return
        scope.launch {
            try {
                val attachment = withContext(Dispatchers.IO) { AttachmentImport.read(context, uri, what, source) }
                guarded { model.send(attachment, id) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                model.sendError = when (e) { is AttachmentImport.Failure -> e.message; is MessagingException -> AppModel.describe(e); else -> "Couldn't attach $what: ${e.message}" }
            }
        }
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { import(it, "that photo", AttachmentSource.PHOTOS) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { import(it, "that file", AttachmentSource.FILES) }
    BackHandler(attaching) { attaching = false }
    DisposableEffect(id) { onDispose { model.sendError = null } }

    Screen {
        Column(Modifier.align(Alignment.TopCenter).widthIn(max = 760.dp).fillMaxSize().safeDrawingPadding()) {
            ChatHeader(conversation, model.title(conversation), other, Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp), router::back,
                togglePgp = { if (readOnly) model.sendError = AppModel.OLD_IDENTITY else if (conversation.pgp) confirmingPgpOff = true else scope.launch { model.setPgp(true, id) } },
                openDetails = { other?.let { router.open(Route.ContactPage(it.id)) } },
                block = { other?.let { if (it.isBlocked) scope.launch { model.setBlocked(it, false) } else confirmingBlock = true } },
                report = { reporting = true })
            Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 10.dp), Arrangement.spacedBy(8.dp)) {
                Text(when {
                    !conversation.pgp && Features.GOOGLE_DRIVE -> "PGP off: protected in transit (TLS) and by your cloud provider, who could technically read it."
                    !conversation.pgp -> "PGP off: messages are signed, but not PGP-encrypted."
                    conversation.members.all { model.contact(it)?.isVerified == true } -> "PGP on: only the people in this chat can read it. Keys checked by QR code."
                    else -> "PGP on: only the people in this chat can read it. Scan their code in person to check their key."
                }, Modifier.testTag("banner.pgp").fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.32f)).padding(horizontal = 12.dp, vertical = 8.dp), size = 12.sp, align = TextAlign.Center)
                if (!Features.GOOGLE_DRIVE) Text(NOT_DELIVERED, Modifier.testTag("banner.notdelivered").fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.32f)).padding(horizontal = 12.dp, vertical = 8.dp), size = 12.sp, weight = Semi, align = TextAlign.Center)
                changed.forEach { KeyChangeBanner(it.displayName) }
            }
            MessageList(conversation, messages, Modifier.weight(1f)) { message, info ->
                scope.launch {
                    try { viewing = AttachmentViewer.open(context, info, model.attachmentData(message)) } catch (e: CancellationException) { throw e } catch (_: Exception) { model.sendError = "Couldn't open ${info.name}." }
                }
            }
            model.sendError?.let { error ->
                Labelled(error, Icon.ALERT, Modifier.testTag("chat.error").padding(start = 16.dp, end = 16.dp, bottom = 6.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.45f)).tap("Dismiss") { model.sendError = null }.padding(10.dp), size = 13.sp)
            }
            if (other?.isBlocked == true) Row(Modifier.testTag("chat.blocked").padding(start = 12.dp, end = 12.dp, bottom = 8.dp).fillMaxWidth().glass(22.dp).padding(12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Icon(Icon.HAND, 20.dp)
                Text("You blocked ${other.displayName}. Their messages are dropped.", Modifier.weight(1f), size = 14.sp, weight = Semi)
                Text("Unblock", Modifier.testTag("chat.unblock").glass(14.dp).tap { scope.launch { model.setBlocked(other, false) } }.padding(horizontal = 12.dp, vertical = 9.dp), size = 14.sp, weight = Semi)
            } else if (readOnly) Row(Modifier.testTag("chat.readonly").padding(start = 12.dp, end = 12.dp, bottom = 8.dp).fillMaxWidth().glass(22.dp).padding(12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Icon(Icon.KEY, 20.dp); Text(AppModel.OLD_IDENTITY, Modifier.weight(1f), size = 14.sp, weight = Semi)
            } else Composer(draft, { attaching = true; focus.clearFocus() }) {
                val text = draft.string
                guarded { draft.clearText(); if (!model.send(text, id) && draft.text.isEmpty()) draft.setTextAndPlaceCursorAtEnd(text) }
            }
        }
        AnimatedVisibility(attaching, Modifier.align(Alignment.BottomCenter).widthIn(max = 760.dp).safeDrawingPadding(), slideInVertically { it } + fadeIn(), slideOutVertically { it } + fadeOut()) {
            AttachSheet(conversation.pgp, { attaching = false; photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }, { attaching = false; files.launch(ANY_FILE) }) { attaching = false }
        }
    }

    if (confirmingPgpOff) Confirm("Turn PGP off for this chat?", if (Features.GOOGLE_DRIVE) "New messages will be protected in transit (TLS) and by your cloud provider, who could technically read them. Everyone in the chat sees the change."
        else "New messages will be signed, but not PGP-encrypted: once messages can be delivered, your cloud provider could technically read them. This version doesn't deliver messages yet.",
        listOf(DialogAction("Turn PGP off", "pgp.confirmOff", destructive = true) { scope.launch { model.setPgp(false, id) } }), onDismiss = { confirmingPgpOff = false })
    if (confirmingBlock && other != null) BlockDialog(other, "Their messages and chat invitations will be dropped without telling them. You can unblock them later.") { confirmingBlock = false }
    if (reporting) ReportSheet(other, id) { reporting = false }
    pending?.let { action ->
        Confirm("${changed.joinToString(" and ") { it.displayName }}'s key changed", "It hasn't been checked in person, so you can't be sure who can read this. Scan their code next time you meet.",
            listOf(DialogAction("Send anyway", "keychange.send") { warned = true; scope.launch { action() } }), onDismiss = { pending = null })
    }
    viewing?.let { PhotoViewer(it) { viewing = null } }
}

@Composable
private fun ChatHeader(c: Conversation, title: String, contact: Contact?, modifier: Modifier, back: () -> Unit, togglePgp: () -> Unit, openDetails: () -> Unit, block: () -> Unit, report: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(modifier.fillMaxWidth().glass(26.dp).padding(horizontal = 10.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Box(Modifier.testTag("header.back").size(44.dp).clip(CircleShape).tap(onClick = back).semantics { contentDescription = "Back to chats" }, Alignment.Center) { Icon(Icon.BACK, 22.dp) }
        Column(Modifier.testTag("chat.title").weight(1f).tap(enabled = contact != null, onClick = openDetails)) {
            Text(title, size = 17.sp, weight = Semi, maxLines = 1)
            Text(if (c.pgp) "End-to-end encrypted" else "Encrypted in transit", size = 12.sp, alpha = 0.9f, maxLines = 1)
        }
        Box {
            Box(Modifier.testTag("chat.menu").size(44.dp).clip(CircleShape).tap { menu = true }.semantics { contentDescription = "Chat options" }, Alignment.Center) { Icon(Icon.MORE, 22.dp) }
            if (menu) Popup(Alignment.TopEnd, onDismissRequest = { menu = false }, properties = PopupProperties(focusable = true)) {
                Column(Modifier.semantics { testTagsAsResourceId = true }.padding(top = 46.dp).width(IntrinsicSize.Max).widthIn(min = 220.dp, max = 320.dp).clip(RoundedCornerShape(18.dp)).background(Glass.sheet).border(1.dp, Glass.border, RoundedCornerShape(18.dp))) {
                    if (contact != null) {
                        MenuRow("View ${contact.displayName}", Icon.PERSON, "menu.view") { menu = false; openDetails() }
                        MenuRow(if (contact.isBlocked) "Unblock ${contact.displayName}" else "Block ${contact.displayName}…", Icon.HAND, "menu.block") { menu = false; block() }
                    }
                    MenuRow("Report…", Icon.REPORT, "menu.report") { menu = false; report() }
                }
            }
        }
        val fill = if (c.pgp) LocalAppearance.current.accentFill else Color.Black.copy(alpha = 0.25f)
        Row(Modifier.testTag("chat.pgp").clip(CircleShape).background(fill).border(1.dp, Color.White.copy(alpha = 0.45f), CircleShape).tap("Turn PGP on or off for this chat", onClick = togglePgp).heightIn(min = 36.dp).padding(horizontal = 12.dp),
            Arrangement.spacedBy(5.dp), Alignment.CenterVertically) { Icon(if (c.pgp) Icon.LOCK else Icon.UNLOCK, 15.dp); Text(if (c.pgp) "PGP on" else "PGP off", size = 13.sp, weight = Semi, maxLines = 1) }
    }
}

@Composable
private fun MenuRow(text: String, icon: Icon, tag: String, onClick: () -> Unit) =
    Row(Modifier.testTag(tag).fillMaxWidth().tap(onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Icon(icon, 20.dp); Text(text) }

@Composable
private fun MessageList(c: Conversation, messages: List<ChatMessage>?, modifier: Modifier, onOpen: (ChatMessage, AttachmentInfo) -> Unit) {
    if (messages == null) return Spacer(modifier)
    // Upside down, so the list starts and stays at the newest message.
    val shown = remember(messages) { messages.asReversed() }
    val state = rememberLazyListState()
    LaunchedEffect(shown.firstOrNull()?.id) { state.animateScrollToItem(0) }
    LazyColumn(modifier.testTag("chat.messages").fillMaxWidth(), state, PaddingValues(14.dp), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom)) {
        items(shown, key = { it.id.toString() }, contentType = { it.content.javaClass }) { MessageRow(it, c.kind == ConversationKind.GROUP, onOpen) }
        if (shown.isEmpty()) item { Text("No messages yet", Modifier.fillMaxWidth().padding(top = 24.dp), size = 14.sp, alpha = 0.85f, align = TextAlign.Center) }
    }
}

@Composable
private fun MessageRow(m: ChatMessage, showSender: Boolean, onOpen: (ChatMessage, AttachmentInfo) -> Unit) {
    val model = LocalModel.current
    if (m.content is MessageContent.PgpSetting) return Box(Modifier.fillMaxWidth(), Alignment.Center) {
        Text("${model.name(m.sender)} turned PGP ${if (m.content.on) "on" else "off"} for this chat", Modifier.testTag("chat.setting").clip(CircleShape).background(Color.Black.copy(alpha = 0.32f)).padding(horizontal = 12.dp, vertical = 6.dp), size = 12.sp, weight = Semi)
    }
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(3.dp), if (m.outgoing) Alignment.End else Alignment.Start) {
        if (showSender && !m.outgoing) Text(model.name(m.sender), Modifier.padding(horizontal = 8.dp), size = 12.sp, weight = Semi, alpha = 0.9f)
        when (val content = m.content) {
            is MessageContent.Text -> BoxWithConstraints(contentAlignment = if (m.outgoing) Alignment.CenterEnd else Alignment.CenterStart) {
                Text(content.text, Modifier.testTag(if (m.outgoing) "bubble.mine" else "bubble.theirs").widthIn(max = maxWidth * 0.76f).bubble(m.outgoing).padding(horizontal = 14.dp, vertical = 10.dp), overflow = TextOverflow.Clip)
            }
            is MessageContent.Attachment -> Row(Modifier.testTag(if (m.outgoing) "attachment.mine" else "attachment.theirs").widthIn(max = 300.dp).bubble(m.outgoing).tap("Open") { onOpen(m, content.info) }.padding(horizontal = 12.dp, vertical = 10.dp),
                Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                AttachmentTile(m, content.info)
                Column(Modifier.weight(1f, fill = false)) {
                    Text(content.info.name, weight = Semi, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    Text(content.info.detail, size = 12.sp, alpha = 0.9f, maxLines = 1)
                }
            }
            is MessageContent.PgpSetting -> {}
        }
        if (!m.pgp) Labelled("Encrypted in transit only", Icon.UNLOCK, Modifier.padding(horizontal = 8.dp).alpha(0.85f), size = 11.sp, weight = FontWeight.Normal)
    }
}

@Composable
private fun Modifier.bubble(mine: Boolean) = glass(22.dp, if (mine) 0.7f else Glass.TINT)

/** The icon tile of an attachment card; a thumbnail for photos. */
@Composable
private fun AttachmentTile(message: ChatMessage, info: AttachmentInfo) {
    val model = LocalModel.current
    val thumbnail by produceState(AttachmentViewer.thumbnails[message.id], message.id) {
        if (value == null && info.mime.startsWith("image/")) {
            val data = model.attachmentData(message) ?: return@produceState
            value = withContext(Dispatchers.Default) { decodeScaled(data, 264)?.asImageBitmap() }?.also { AttachmentViewer.thumbnails.put(message.id, it) }
        }
    }
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.3f)).clearAndSetSemantics {}, Alignment.Center) {
        val t = thumbnail
        if (t != null) Image(t, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(if (info.mime.startsWith("image/")) Icon.PHOTO else if (info.mime.startsWith("video/")) Icon.FILM else Icon.DOCUMENT, 24.dp)
    }
}

@Composable
private fun Composer(draft: TextFieldState, onAttach: () -> Unit, onSend: () -> Unit) {
    val canSend = draft.string.trimmed().isNotEmpty()
    Row(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp).fillMaxWidth().glass(28.dp).padding(6.dp), Arrangement.spacedBy(6.dp), Alignment.Bottom) {
        Box(Modifier.testTag("chat.attach").size(44.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.22f)).tap(onClick = onAttach).semantics { contentDescription = "Add attachment" }, Alignment.Center) { Icon(Icon.PLUS, 22.dp) }
        BasicTextField(draft, Modifier.testTag("chat.field").weight(1f).semantics { contentDescription = "Message" }, textStyle = TextStyle(color = Color.White, fontSize = 16.sp), cursorBrush = SolidColor(Color.White), lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 5),
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences), decorator = { inner -> Box(Modifier.heightIn(min = 44.dp).padding(horizontal = 4.dp, vertical = 11.dp), Alignment.CenterStart) { if (draft.text.isEmpty()) Text("Message", alpha = 0.7f); inner() } })
        Box(Modifier.testTag("chat.send").alpha(if (canSend) 1f else 0.6f).size(44.dp).clip(CircleShape).background(LocalAppearance.current.accentFill).tap(enabled = canSend, onClick = onSend).semantics { contentDescription = "Send" }, Alignment.Center) { Icon(Icon.UP, 20.dp) }
    }
}

@Composable
private fun AttachSheet(pgp: Boolean, onPhotos: () -> Unit, onFiles: () -> Unit, onCancel: () -> Unit) {
    val shape = RoundedCornerShape(30.dp)
    @Composable fun Row(title: String, tag: String, fill: Float, onClick: () -> Unit) =
        Box(Modifier.testTag(tag).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = fill)).tap(onClick = onClick).heightIn(min = 48.dp), Alignment.Center) { Text(title, weight = if (fill > 0.2f) Semi else FontWeight.Medium) }
    Column(Modifier.testTag("attach.sheet").padding(start = 10.dp, end = 10.dp, bottom = 8.dp).fillMaxWidth().clip(shape).background(Glass.sheet).border(1.dp, Color.White.copy(alpha = 0.4f), shape).padding(14.dp), Arrangement.spacedBy(8.dp)) {
        Text(if (pgp) "Attach, encrypted on your phone before it leaves" else "Attach. PGP is off for this chat: protected in transit only", Modifier.fillMaxWidth().padding(bottom = 2.dp), size = 13.sp, alpha = 0.95f, align = TextAlign.Center)
        Row(AttachmentSource.PHOTOS.label, "attach.photos", 0.16f, onPhotos)
        Row(AttachmentSource.FILES.label, "attach.files", 0.16f, onFiles)
        Row("Cancel", "attach.cancel", 0.26f, onCancel)
    }
}

/** Full-screen photo, shown from memory: pinch to zoom, tap ✕ or go back to close. */
@Composable
private fun PhotoViewer(image: ImageBitmap, onClose: () -> Unit) = Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.semantics { testTagsAsResourceId = true }.testTag("photo.viewer").fillMaxSize().background(Color.Black).pointerInput(Unit) {
        detectTransformGestures { _, pan, zoom, _ -> scale = (scale * zoom).coerceIn(1f, 6f); offset = if (scale == 1f) Offset.Zero else offset + pan }
    }) {
        Image(image, "Photo", Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y }, contentScale = ContentScale.Fit)
        Box(Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(12.dp)) { RoundButton(Icon.CLOSE, "Close", "photo.close", onClick = onClose) }
    }
}

/** Opens attachments. Photos are shown by the app itself, from memory; other files need another app. */
object AttachmentViewer {
    val thumbnails = object : android.util.LruCache<UUID, ImageBitmap>(8 * 1024 * 1024) { override fun sizeOf(key: UUID, value: ImageBitmap) = value.width * value.height * 4 }

    private fun folder(context: Context) = File(context.cacheDir, "opened")

    /** Deletes the decrypted copies made for other apps. Called whenever the app comes back to the screen. */
    fun cleanUp(context: Context) { folder(context).deleteRecursively() }

    /** The picture to show, or null when another app was asked to open the file. */
    suspend fun open(context: Context, info: AttachmentInfo, data: ByteArray?): ImageBitmap? {
        if (data == null) throw java.io.IOException("missing")
        if (info.mime.startsWith("image/")) withContext(Dispatchers.Default) { decodeScaled(data, 3000) }?.let { return it.asImageBitmap() }
        val uri = withContext(Dispatchers.IO) {
            val folder = File(folder(context), UUID.randomUUID().toString()).apply { mkdirs() }
            val name = info.name.map { if (it == '/' || it == '\\' || it.isISOControl()) '-' else it }.joinToString("").takeLast(100).trimStart('.').ifEmpty { "attachment" }
            FileProvider.getUriForFile(context, "${context.packageName}.files", File(folder, name).apply { writeBytes(data) })
        }
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, info.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        return null
    }
}

/** Turns what the pickers return into an attachment, or a reason it can't be sent. */
object AttachmentImport {
    class Failure(message: String) : Exception(message)
    private fun tooLarge() = Failure("That file is too large. Attachments can be up to ${MAX_ATTACHMENT_BYTES / 1_048_576} MB.")

    fun read(context: Context, uri: Uri, what: String, source: AttachmentSource): OutgoingAttachment {
        val resolver = context.contentResolver
        val isPhoto = source == AttachmentSource.PHOTOS
        var mime = resolver.getType(uri) ?: "application/octet-stream"
        // A photo over the limit is scaled down, so it may be read whole; anything else may not.
        val limit = if (isPhoto && mime.startsWith("image/")) 80 * 1024 * 1024 else MAX_ATTACHMENT_BYTES
        var data = try { resolver.openInputStream(uri)?.use { it.readNBytesCompat(limit + 1) } } catch (_: java.io.IOException) { null } catch (_: SecurityException) { null }
            ?: throw Failure("Couldn't read $what. Try again, or choose another.")
        if (data.size > limit) throw tooLarge()
        if (data.isEmpty() && isPhoto) throw Failure("Couldn't read $what. Try again, or choose another.")
        if (data.size > MAX_ATTACHMENT_BYTES) { data = smallerJpeg(data) ?: throw tooLarge(); mime = "image/jpeg" }
        val name = if (isPhoto) {
            val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now())
            "${if (mime.startsWith("video/")) "Video" else "Photo"}-$stamp.${MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "jpg"}"
        } else resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "file"
        return OutgoingAttachment(data, name, mime, source)
    }

    /** Lowers the size and quality until it fits. */
    fun smallerJpeg(data: ByteArray, limit: Int = MAX_ATTACHMENT_BYTES): ByteArray? {
        for (side in listOf(4096, 3072, 2048, 1600)) {
            val image = decodeScaled(data, side) ?: return null
            for (quality in listOf(85, 70, 55, 40)) {
                val out = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.JPEG, quality, it) }
                if (out.size() <= limit) return out.toByteArray()
            }
        }
        return null
    }
}

@Composable
fun NewGroupScreen() {
    val model = LocalModel.current
    val router = LocalRouter.current
    val scope = rememberCoroutineScope()
    val titleField = rememberTextFieldState()
    val title = titleField.string
    var chosen by remember { mutableStateOf<Set<UUID>>(emptySet()) }
    var error by remember { mutableStateOf<String?>(null) }
    Page("New group", router::back) {
        Card(spacing = 8.dp) {
            Text("Group name", size = 13.sp, weight = Semi, alpha = 0.9f)
            Field(titleField, "Group name", "group.name", prompt = "For example, Family")
        }
        Text("MEMBERS", Modifier.padding(horizontal = 6.dp), size = 13.sp, weight = Semi, spacing = 0.6.sp, alpha = 0.9f)
        Column(Modifier.glass(28.dp)) {
            model.contacts.forEachIndexed { i, c ->
                val on = c.id in chosen
                if (i > 0) Divider()
                Row(Modifier.testTag("group.member.${c.displayName}").fillMaxWidth().tap { if (on) chosen = chosen - c.id else if (chosen.size + 1 < MAX_GROUP_MEMBERS) chosen = chosen + c.id }.semantics { selected = on }.padding(horizontal = 14.dp, vertical = 10.dp),
                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Avatar(c.displayName, 40.dp)
                    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Text(c.displayName, weight = Semi); Text(if (c.isVerified) "Verified in person" else "Unverified", size = 13.sp, alpha = 0.88f) }
                    Icon(if (on) Icon.CHECK_CIRCLE else Icon.CIRCLE, 24.dp)
                }
            }
        }
        Caption("Up to $MAX_GROUP_MEMBERS people, including you. Everyone in the group can read every message in it. Members can't be changed after the group is created.", Modifier.padding(horizontal = 6.dp))
        error?.let { Text(it, size = 13.sp, weight = Semi, color = Warning) }
        Button("Create group", Modifier.testTag("group.create"), enabled = title.trimmed().isNotEmpty() && chosen.isNotEmpty()) {
            scope.launch { try { router.show(Route.Chat(model.createGroup(title, model.contacts.filter { it.id in chosen }))) } catch (e: MessagingException) { error = AppModel.describe(e) } }
        }
    }
}
