package com.meltemiapps.epistoli

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import com.meltemiapps.epistoli.drive.DriveProblem
import com.meltemiapps.epistoli.drive.DriveSignIn
import java.io.IOException

/** Google's part in tests and demo data: a list of made-up accounts instead of Google's screen. */
class FakeSignIn(private val context: Context, private val server: FakeDriveServer, private val accounts: List<String>) : DriveSignIn {
    override fun ask(email: String?, choose: Boolean): DriveSignIn.Answer {
        if (server.offline) throw IOException("offline")
        if (!choose && email != null && email in server.granted) return DriveSignIn.Answer.Granted(server.token(email))
        val intent = Intent(context, FakeSignInActivity::class.java).putExtra(ACCOUNTS, accounts.toTypedArray())
        return DriveSignIn.Answer.Ask(PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
    }
    override fun read(result: Intent?): String? = when (val account = result?.getStringExtra(ACCOUNT)) { null -> null; UNTICKED -> throw DriveProblem(DriveProblem.Kind.NOT_ALLOWED); else -> server.token(account) }
    override fun refused(token: String) {}

    companion object { const val ACCOUNTS = "accounts"; const val ACCOUNT = "account"; const val UNTICKED = "unticked" }
}

class FakeSignInActivity : ComponentActivity() {
    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            Column(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding().padding(24.dp).semantics { testTagsAsResourceId = true }) {
                BasicText("Pretend Google accounts")
                for (a in intent.getStringArrayExtra(FakeSignIn.ACCOUNTS).orEmpty().toList() + FakeSignIn.UNTICKED)
                    BasicText(a, Modifier.testTag("fake.$a").clickable { setResult(RESULT_OK, Intent().putExtra(FakeSignIn.ACCOUNT, a)); finish() }.padding(16.dp))
                BasicText("Cancel", Modifier.testTag("fake.cancel").clickable { finish() }.padding(16.dp))
            }
        }
    }
}
