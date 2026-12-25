package com.meltemiapps.epistoli.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meltemiapps.epistoli.*
import com.meltemiapps.epistoli.R
import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.keys.KeyBackupLedger
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date
import java.util.UUID

/** Pages opened from the chats list. */
sealed interface Route {
    data class AddContact(val scan: Boolean) : Route
    data class CheckCode(val offer: OfferedKey) : Route
    data class ContactPage(val id: UUID) : Route
    data class Chat(val id: ConversationId) : Route
    data object NewGroup : Route
    data object Settings : Route
    data object AppearancePage : Route
    data object Acknowledgements : Route
    data class AcknowledgementPage(val entry: Acknowledgement) : Route
    data class Backup(val mode: BackupMode) : Route
    data object Restore : Route
    data object Erase : Route
}

class Router {
    var path by mutableStateOf<List<Route>>(emptyList()); private set
    fun open(route: Route) { path = path + route }
    /** Shows a page with the list underneath (on a tablet, in the detail pane). */
    fun show(route: Route) { path = listOf(route) }
    fun back() { path = path.dropLast(1) }
    fun clear() { path = emptyList() }
}

val LocalModel = staticCompositionLocalOf<AppModel> { error("no model") }
val LocalRouter = staticCompositionLocalOf<Router> { error("no router") }

@Composable
fun App(model: AppModel, appearance: Appearance, router: Router) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    CompositionLocalProvider(LocalModel provides model, LocalAppearance provides appearance, LocalRouter provides router, LocalRootSize provides size) {
        Box(Modifier.fillMaxSize().background(Color.Black).onSizeChanged { size = it }) {
            when (val phase = model.phase) {
                AppModel.Phase.Opening -> Screen {}
                is AppModel.Phase.Failed -> FailedScreen(phase.message)
                AppModel.Phase.Onboarding -> OnboardingScreen()
                AppModel.Phase.WelcomeBack -> WelcomeBackScreen()
                AppModel.Phase.ConnectDrive -> ConnectDriveScreen()
                AppModel.Phase.Ready -> MainScreen()
            }
        }
    }
}

@Composable
private fun FailedScreen(message: String) {
    val model = LocalModel.current
    val scope = rememberCoroutineScope()
    var confirming by remember { mutableStateOf(false) }
    Empty("Can't open your data", Icon.LOCK, message) {
        Button("Try again", Modifier.testTag("failed.retry")) { scope.launch { model.open() } }
        Button("Start again…", Modifier.testTag("failed.reset"), ButtonKind.DESTRUCTIVE) { confirming = true }
    }
    if (confirming) Confirm("Delete everything and start again?", "The key, contacts and chats on this device are deleted. If you have a backup file, you can restore your key and contacts from it next.",
        listOf(DialogAction("Delete and start again", "failed.confirm", destructive = true) { scope.launch { model.startAgain() } }), onDismiss = { confirming = false })
}

@Composable
private fun MainScreen() {
    val model = LocalModel.current
    val router = LocalRouter.current
    DisposableEffect(Unit) { onDispose { router.clear() } }
    BackHandler(router.path.isNotEmpty()) { router.back() }
    // Each page keeps what was typed and where it was scrolled to while others are open on top of it.
    val pages = rememberSaveableStateHolder()
    val keys = router.path.mapIndexed { i, route -> "$i:${route.javaClass.simpleName}:${route.hashCode()}" }
    var known by remember { mutableStateOf(emptyList<String>()) }
    SideEffect { (known - keys.toSet()).forEach(pages::removeState); known = keys }
    // One detail page, moved whole when the phone is turned and the layout changes around it.
    val detail = remember { movableContentOf<Route, String> { route, key -> key(key) { pages.SaveableStateProvider(key) { Destination(route) } } } }
    // Tablets keep the list on the left; phones show one page at a time.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth
        if (width >= 700.dp) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.width(if (width >= 1000.dp) 380.dp else 320.dp).fillMaxHeight()) { ChatsScreen() }
                Box(Modifier.width(1.dp).fillMaxHeight().background(Color.White.copy(alpha = 0.18f)))
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    val top = router.path.lastOrNull()
                    if (top == null) Empty("No chat selected", Icon.CHATS) else detail(top, keys.last())
                }
            }
        } else {
            val top = router.path.lastOrNull()
            if (top == null) ChatsScreen() else detail(top, keys.last())
        }
    }
    if (model.offerBackup) {
        val first = model.backupStatus == KeyBackupLedger.Status.None
        Confirm(if (first) "Back up your key?" else "Back up again?",
            if (first) "A backup lets a new phone keep your key and contacts, so your family doesn't need to scan your code again."
            else "Your contacts changed since your last backup. Back up now so a new phone gets them too.",
            listOf(DialogAction("Back up now", "offer.backup") { router.open(Route.Backup(if (first) BackupMode.CREATE else BackupMode.UPDATE)) }),
            cancel = "Not now", onDismiss = { model.offerBackup = false })
    }
}

@Composable
private fun Destination(route: Route) = when (route) {
    is Route.AddContact -> AddContactScreen(route.scan)
    is Route.CheckCode -> CheckCodeScreen(route.offer)
    is Route.ContactPage -> ContactScreen(route.id)
    is Route.Chat -> ChatScreen(route.id)
    Route.NewGroup -> NewGroupScreen()
    Route.Settings -> SettingsScreen()
    Route.AppearancePage -> AppearanceScreen()
    Route.Acknowledgements -> AcknowledgementsScreen()
    is Route.AcknowledgementPage -> AcknowledgementScreen(route.entry)
    is Route.Backup -> BackupScreen(route.mode)
    Route.Restore -> RestoreScreen()
    Route.Erase -> EraseScreen()
}

/** The app's name and tagline, as on the chats list and every first-run screen. */
@Composable
fun BrandHeader(modifier: Modifier = Modifier) = Column(modifier, Arrangement.spacedBy(2.dp)) {
    Text(stringResource(R.string.app_name), Modifier.semantics { heading() }, size = 34.sp, weight = FontWeight.Bold, spacing = 0.2.sp, maxLines = 1)
    Text("${Brand.ASCII_NAME} · private family messenger", size = 13.sp, alpha = 0.85f, maxLines = 2)
}

/** The first screen: every chat, then contacts not written to yet. */
@Composable
private fun ChatsScreen() {
    val model = LocalModel.current
    val router = LocalRouter.current
    val scope = rememberCoroutineScope()
    Screen {
        PageColumn(top = 14.dp) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                BrandHeader(Modifier.weight(1f))
                RoundButton(Icon.QR, "Add contact by QR code", "chats.qr") { router.open(Route.AddContact(scan = false)) }
                RoundButton(Icon.SETTINGS, "Settings", "chats.settings", iconSize = 24.dp) { router.open(Route.Settings) }
            }
            DriveBanner()
            val rows = model.chatRows
            if (rows.isEmpty()) Card(radius = 28.dp) {
                Text("No contacts yet", weight = Semi)
                Text("Tap the QR button to show your code or scan a family member's.", size = 14.sp, alpha = 0.88f)
            } else {
                Column(Modifier.fillMaxWidth().glass(28.dp)) {
                    rows.forEachIndexed { i, row ->
                        ChatListRow(row) {
                            when (row) {
                                is ChatRow.Chat -> router.show(Route.Chat(row.conversation.id))
                                is ChatRow.Person -> scope.launch { router.show(Route.Chat(model.openChat(row.contact))) }
                            }
                        }
                        if (i < rows.size - 1) Divider()
                    }
                }
                Row(Modifier.align(Alignment.End).testTag("chats.newGroup").glass(15.dp, Glass.NESTED).tap { router.open(Route.NewGroup) }.heightIn(min = 32.dp).padding(horizontal = 12.dp),
                    Arrangement.spacedBy(6.dp), Alignment.CenterVertically) { Icon(Icon.PLUS, 14.dp); Text("New group", size = 13.sp, weight = Semi) }
            }
            Text("No ads, no tracking, no servers of ours", Modifier.fillMaxWidth(), size = 12.sp, alpha = 0.85f, align = TextAlign.Center)
        }
    }
}

@Composable
private fun ChatListRow(row: ChatRow, onClick: () -> Unit) {
    val model = LocalModel.current
    val name: String; val changed: Boolean; val subtitle: String; val time: String?
    when (row) {
        is ChatRow.Chat -> {
            val c = row.conversation
            name = model.title(c); changed = model.keyChangedMembers(c).isNotEmpty()
            subtitle = (if (c.pgp) "PGP" else "PGP off") + " · " + when (val m = c.lastMessage?.content) {
                null -> "no messages yet"
                is MessageContent.Text -> m.text.replace('\n', ' ')
                is MessageContent.Attachment -> m.info.name
                is MessageContent.PgpSetting -> "PGP turned ${if (m.on) "on" else "off"}"
            }
            time = c.lastMessage?.let { listTime(it.sentAt) }
        }
        is ChatRow.Person -> {
            name = row.contact.displayName; changed = row.contact.needsKeyChangeWarning; time = null
            subtitle = (if (row.contact.isVerified) "Verified in person" else "Unverified · not scanned in person") + " · no messages yet"
        }
    }
    Row(Modifier.testTag("chat.$name").fillMaxWidth().tap(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Avatar(name)
        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                Text(name, Modifier.weight(1f).alignByBaseline(), weight = Semi, maxLines = 1)
                if (time != null) Text(time, Modifier.alignByBaseline(), size = 13.sp, alpha = 0.85f)
            }
            if (changed) Labelled("Key changed · not checked in person", Icon.WARNING, size = 14.sp, tint = Warning, weight = FontWeight.Normal)
            else Text(subtitle, size = 14.sp, alpha = 0.88f, maxLines = 1)
        }
    }
}

private fun zoned(seconds: Double) = Instant.ofEpochMilli((seconds.coerceIn(-1e11, 1e11) * 1000).toLong()).atZone(ZoneId.systemDefault())

/** Today: the time. This week: the day. Before: the date. */
fun listTime(seconds: Double, today: LocalDate = LocalDate.now()): String {
    val t = zoned(seconds)
    val days = today.toEpochDay() - t.toLocalDate().toEpochDay()
    return when {
        days == 0L -> DateFormat.getTimeInstance(DateFormat.SHORT).format(Date.from(t.toInstant()))
        days in 1..6 -> DateTimeFormatter.ofPattern("EEE").format(t)
        else -> DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).format(t)
    }
}

/** "23 Dec 2026, 09:41" */
fun longTime(seconds: Double): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date.from(zoned(seconds).toInstant()))
