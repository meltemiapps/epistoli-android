package com.meltemiapps.epistoli.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meltemiapps.epistoli.*
import com.meltemiapps.epistoli.R
import com.meltemiapps.epistoli.drive.DriveRef
import com.meltemiapps.epistoli.drive.DriveSignIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Asks Google for the Drive permission, showing Google's own screen when it wants one, then hands the token on. */
class DriveConnector(private val scope: CoroutineScope, private val model: AppModel, private val use: suspend (String) -> Unit) {
    var working by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null)
    /** The account picked isn't the one the code belongs to. */
    var otherAccount by mutableStateOf(false)
    internal var show: (DriveSignIn.Answer.Ask) -> Unit = {}

    private fun run(body: suspend () -> Unit) {
        working = true
        scope.launch {
            try { body() } catch (e: CancellationException) { throw e }
            catch (_: Environment.OtherAccountException) { otherAccount = true }
            catch (e: Exception) { error = "Couldn't connect. " + AppModel.describeDrive(e) } finally { working = false }
        }
    }
    fun start(choose: Boolean) {
        if (working) return
        error = null; otherAccount = false
        run { when (val a = model.askDrive(choose)) { is DriveSignIn.Answer.Granted -> use(a.token); is DriveSignIn.Answer.Ask -> show(a) } }
    }
    fun finish(result: android.content.Intent?) = run {
        val token = model.readDrive(result)
        if (token == null) error = "Google Drive isn't connected: nothing was allowed." else use(token)
    }
}

@Composable
fun rememberDriveConnector(use: suspend (String) -> Unit): DriveConnector {
    val model = LocalModel.current
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(use)
    val connector = remember { DriveConnector(scope, model) { latest(it) } }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { connector.finish(it.data) }
    SideEffect { connector.show = { launcher.launch(IntentSenderRequest.Builder(it.screen).build()) } }
    return connector
}

/** What people should know before Google asks them. */
@Composable
fun DriveNote() = Card(spacing = 6.dp) {
    Text("Your Google Drive delivers your messages", weight = Semi)
    Text("Messages wait in your own Google Drive until the other person's phone fetches them. The app only sees files it made there. Use a personal Google account.", size = 14.sp, alpha = 0.95f)
    Text(DriveCopy.WHO_AND_WHEN, Modifier.testTag("drive.whoAndWhen"), size = 14.sp, alpha = 0.95f)
    Text(DriveCopy.CONTACTS, size = 14.sp, alpha = 0.95f)
}

/** There's a key, but no connection to the Drive it needs. */
@Composable
fun ConnectDriveScreen() {
    val model = LocalModel.current
    val hasDoor = model.identity?.let { DriveRef.of(it.address) } != null
    var newCode by rememberSaveable { mutableStateOf(false) }
    val connector = rememberDriveConnector { model.connectDrive(it, newCode || !hasDoor) }
    Screen {
        PageColumn(top = 14.dp) {
            BrandHeader(Modifier.padding(bottom = 6.dp))
            Card(spacing = 10.dp) {
                Labelled("Connect your Google Drive", Icon.CHAT, Modifier.testTag("connect.title"), size = 17.sp)
                Text(if (hasDoor) "Choose the Google account you used before. Then your code stays the same, and nobody has to scan it again."
                    else "Your key, contacts and chats stay as they are. Your code changes, because it says where your messages wait: your contacts scan your new code, and you scan theirs.", size = 14.sp, alpha = 0.95f)
            }
            if (connector.otherAccount) {
                Note(Icon.WARNING, "Your code belongs to another Google account, or its folder was deleted from this one. Choose the account you used before, or use this one and let your contacts scan your new code.", "connect.other")
                Button("Choose another account", Modifier.testTag("connect.choose"), busy = connector.working) { newCode = false; connector.start(choose = true) }
                Button("Use this account with a new code", Modifier.testTag("connect.newCode"), ButtonKind.SOFT) { newCode = true; connector.start(choose = true) }
            } else Button("Connect Google Drive", Modifier.testTag("connect.go"), busy = connector.working) { newCode = false; connector.start(choose = true) }
            connector.error?.let { ErrorBanner(it, "connect.error") }
            DriveNote()
            TermsLine("connect.terms")
        }
    }
}

/** On the chats list, when messages can't go out until the person does something. */
@Composable
fun DriveBanner() {
    val model = LocalModel.current
    val router = LocalRouter.current
    val trouble = model.driveTrouble ?: return
    Card(Modifier.testTag("drive.banner"), spacing = 10.dp) {
        Labelled(when (trouble) { AppModel.DriveTrouble.CONNECT_AGAIN -> "Google Drive isn't connected"; AppModel.DriveTrouble.DOOR_GONE -> "Your code no longer works"; AppModel.DriveTrouble.NOT_SET_UP -> "Messages can't be fetched" }, Icon.WARNING, tint = Warning)
        Text(when (trouble) { AppModel.DriveTrouble.CONNECT_AGAIN -> "You can still receive messages, but not send any."; AppModel.DriveTrouble.DOOR_GONE -> "The folder it points to is gone from your Google Drive."; AppModel.DriveTrouble.NOT_SET_UP -> "Google didn't accept this copy of the app. Update it from Google Play, or write to ${Brand.SUPPORT_EMAIL}." }, size = 14.sp)
        if (trouble == AppModel.DriveTrouble.NOT_SET_UP) return@Card
        Button("Open Settings", Modifier.testTag("drive.banner.open"), ButtonKind.SOFT) { router.open(Route.Settings) }
    }
}

/** In Settings: which account, connecting again, and changing account. */
@Composable
fun DriveCard() {
    val model = LocalModel.current
    if (!model.usesDrive) return
    var confirming by remember { mutableStateOf(false) }
    var newCode by rememberSaveable { mutableStateOf(false) }
    val connector = rememberDriveConnector { model.connectDrive(it, newCode) }
    val trouble = model.driveTrouble
    Card(spacing = 10.dp) {
        Text("Google Drive", weight = Semi)
        Labelled(when (trouble) {
            null -> "Connected"
            AppModel.DriveTrouble.CONNECT_AGAIN -> "Not connected: messages can't be sent"
            AppModel.DriveTrouble.DOOR_GONE -> "The folder your code points to is gone"
            AppModel.DriveTrouble.NOT_SET_UP -> "Google didn't accept this copy of the app"
        }, if (trouble == null) Icon.CHECK_CIRCLE else Icon.WARNING, Modifier.testTag("settings.drive.status"), 15.sp, if (trouble == null) androidx.compose.ui.graphics.Color.White else Warning)
        model.driveAccount?.let { ValueRow("Account", it) }
        if (connector.otherAccount) Text("That isn't the account your code belongs to. Choose the one you used before, or use another account with a new code.", Modifier.testTag("settings.drive.other"), size = 13.sp, weight = Semi)
        connector.error?.let { Text(it, Modifier.testTag("settings.drive.error"), size = 13.sp, weight = Semi) }
        if (trouble == AppModel.DriveTrouble.CONNECT_AGAIN) Button("Connect again", Modifier.testTag("settings.drive.again"), height = 46.dp, busy = connector.working) { newCode = false; connector.start(choose = connector.otherAccount) }
        Button("Get a new code, here or in another account…", Modifier.testTag("settings.drive.change"), ButtonKind.SOFT, enabled = !connector.working) { confirming = true }
        Caption("${DriveCopy.WHO_AND_WHEN} ${DriveCopy.CONTACTS}")
        Caption("${stringResource(R.string.app_name)} keeps your messages in folders whose names begin with “c-” and “door-”. Don't delete the folders. Your messages in them are cleared after 90 days, while you use the app.")
    }
    if (confirming) Confirm("Get a new code?", "You choose the Google account to use. Your key, contacts and chats stay, but your code changes. Until your contacts scan the new one, nothing you send reaches them. If you change account, what you've already sent stays in the old account's Drive until you delete it there.",
        listOf(DialogAction("Choose account", "settings.drive.confirmChange") { newCode = true; connector.start(choose = true) }), onDismiss = { confirming = false })
}
