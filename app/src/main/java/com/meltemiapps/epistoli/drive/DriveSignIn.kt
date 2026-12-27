package com.meltemiapps.epistoli.drive

import android.accounts.Account
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.meltemiapps.epistoli.messaging.TransportException
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Asks the person to let the app use its own files in their Drive. Calls may block. */
interface DriveSignIn {
    sealed interface Answer {
        class Granted(val token: String) : Answer
        /** Google wants to ask the person: show [screen], then give its result to [read]. */
        class Ask(val screen: IntentSender) : Answer
    }
    /** For the account with this address, or with [choose] for whichever the person picks. */
    fun ask(email: String?, choose: Boolean): Answer
    /** The token, or null if the person changed their mind. */
    fun read(result: Intent?): String?
    fun refused(token: String)
}

/** Google's own authorisation screen, through Google Play services. The only use of a Google library in the app (LICENSE has the exception for it). */
class GoogleSignIn(context: Context) : DriveSignIn {
    private val client = Identity.getAuthorizationClient(context.applicationContext)

    override fun ask(email: String?, choose: Boolean): DriveSignIn.Answer {
        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE)))
        if (choose) request.setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT) else if (email != null) request.setAccount(Account(email, "com.google"))
        val result = wait(client.authorize(request.build()))
        val screen = result.pendingIntent
        return if (result.hasResolution() && screen != null) DriveSignIn.Answer.Ask(screen.intentSender) else DriveSignIn.Answer.Granted(token(result))
    }

    override fun read(result: Intent?): String? {
        if (result == null) return null
        return token(try { client.getAuthorizationResultFromIntent(result) } catch (e: ApiException) { if (e.statusCode in CANCELLED) return null else throw problem(e) })
    }

    override fun refused(token: String) { try { wait(client.clearToken(ClearTokenRequest.builder().setToken(token).build())) } catch (_: IOException) { } }

    /** Google lets people untick what an app asks for. */
    private fun token(r: AuthorizationResult): String = r.accessToken?.takeIf { SCOPE in r.grantedScopes } ?: throw DriveProblem(DriveProblem.Kind.NOT_ALLOWED)

    private fun <T> wait(task: Task<T>): T = try { Tasks.await(task, 30, TimeUnit.SECONDS) }
        catch (e: ExecutionException) { throw (e.cause as? ApiException)?.let(::problem) ?: IOException("Google sign-in failed", e) }
        catch (e: TimeoutException) { throw IOException("Google sign-in didn't answer", e) }

    private fun problem(e: ApiException): Exception = when (e.statusCode) {
        CommonStatusCodes.NETWORK_ERROR, CommonStatusCodes.TIMEOUT -> IOException("no connection", e)
        CommonStatusCodes.DEVELOPER_ERROR -> DriveProblem(DriveProblem.Kind.NOT_SET_UP)
        CommonStatusCodes.API_NOT_CONNECTED -> DriveProblem(DriveProblem.Kind.NO_GOOGLE_SERVICES)
        CommonStatusCodes.SIGN_IN_REQUIRED, CommonStatusCodes.INVALID_ACCOUNT, CommonStatusCodes.RESOLUTION_REQUIRED -> TransportException.AccountUnavailable()
        else -> IOException("Google sign-in answered ${e.statusCode}", e)
    }

    companion object {
        /** Files this app made, and nothing else in the person's Drive. */
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"
        /** The second is the older sign-in screen's own number for "cancelled". */
        private val CANCELLED = setOf(CommonStatusCodes.CANCELED, 12501)

        /** As this phone sees the app: the certificate differs between Google Play's copy and one we signed ourselves. */
        fun appId(context: Context): AppId {
            val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
            val certificate = info?.apkContentsSigners?.firstOrNull()?.toByteArray() ?: throw IllegalStateException("the app isn't signed")
            return AppId(context.packageName, MessageDigest.getInstance("SHA-1").digest(certificate).joinToString("") { "%02X".format(Locale.ROOT, it) })
        }
    }
}

/** This phone's connection to the person's Drive. */
class DriveConnection(val state: StoredDriveState, private val signIn: DriveSignIn, private val apiKey: String, private val app: AppId, private val base: String) : DriveTokens {
    private var current: Pair<String, Long>? = null
    val files: DriveFiles = DriveHttp(this, apiKey, app, base)

    /** Google Play services keeps the token and renews it; this only saves asking for every file. */
    @Synchronized override fun token(): String {
        current?.let { (token, at) -> if (System.nanoTime() - at < TimeUnit.MINUTES.toNanos(5)) return token }
        val account = state.account ?: throw TransportException.AccountUnavailable()
        return when (val answer = signIn.ask(account.email, choose = false)) {
            is DriveSignIn.Answer.Granted -> answer.token.also { current = it to System.nanoTime() }
            is DriveSignIn.Answer.Ask -> throw TransportException.AccountUnavailable()
        }
    }
    @Synchronized override fun refused(token: String) { current = null; signIn.refused(token) }

    fun ask(choose: Boolean) = signIn.ask(state.account?.email, choose)
    fun read(result: Intent?) = signIn.read(result)

    /** Drive as whoever [token] belongs to, before this phone settles on that account. */
    fun trying(token: String): DriveFiles = DriveHttp(object : DriveTokens { override fun token() = token; override fun refused(token: String) = signIn.refused(token) }, apiKey, app, base)
    @Synchronized fun use(account: DriveAccount) { current = null; state.account = account }
    @Synchronized fun forgetToken() { current = null }
}
