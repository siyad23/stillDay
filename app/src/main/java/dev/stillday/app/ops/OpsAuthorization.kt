package dev.stillday.app.ops

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import dev.stillday.app.backup.awaitDrive
import java.io.IOException

/** The Google account Ops is connected to, in private preferences. Signing in again on another device starts fresh. */
class OpsAccountStore(context: Context) {
    private val prefs = context.getSharedPreferences("ops_sync", Context.MODE_PRIVATE)
    val account: String? get() = prefs.getString("account", null)?.takeIf { it.isNotBlank() }
    fun save(account: String?) {
        val editor = prefs.edit()
        if (account == null) editor.remove("account") else editor.putString("account", account)
        check(editor.commit()) { "Could not save the Google Sheets connection. Your Ops rows are safe." }
    }
}

fun sheetsAuthorizationRequest(email: String) = AuthorizationRequest.builder()
    .setAccount(Account(email, "com.google")).setRequestedScopes(listOf(Scope(SHEETS_SCOPE))).build()

/** The Sheets wording of [dev.stillday.app.backup.driveAuthorizationError]. */
fun sheetsAuthorizationError(error: ApiException): Exception = when (error.statusCode) {
    CommonStatusCodes.SIGN_IN_REQUIRED, CommonStatusCodes.CANCELED ->
        OpsAuthException("Connect Google Sheets again to keep Ops in sync (Google status ${error.statusCode}).")
    CommonStatusCodes.DEVELOPER_ERROR -> OpsAuthException("Google Sheets authorization needs setup. Verify the Android OAuth client's package " +
        "name and signing SHA-1 in your Google Cloud project, and that the Google Sheets API is enabled (see docs/GOOGLE_SHEETS_SETUP.md). " +
        "Google status ${error.statusCode}.")
    else -> IOException("Google authorization is unavailable. Ops keeps your changes and syncs when it can (Google status ${error.statusCode}).", error)
}

private const val SIGN_IN_CANCELLED = 12501
/** For a failure while the user is connecting. A null error means the consent screen was closed without a result. */
fun sheetsConsentMessage(error: ApiException?): String = when (error?.statusCode) {
    null -> "Google Sheets connection cancelled. Nothing was changed."
    CommonStatusCodes.CANCELED, SIGN_IN_CANCELLED -> "Google Sheets connection cancelled (Google status ${error.statusCode}). Nothing was changed."
    CommonStatusCodes.DEVELOPER_ERROR -> sheetsAuthorizationError(error).message.orEmpty()
    else -> "Google did not complete the Sheets connection (Google status ${error.statusCode}). Check your connection and try again."
}

/**
 * Sheets access tokens from Google Play services for the connected account. Consent is given once on the Ops settings
 * screen; in the background a missing consent only asks the user to connect again.
 */
class AndroidOpsTokens(private val context: Context, private val store: OpsAccountStore) : OpsTokens {
    /** The last token handed out, so disconnecting can drop it from Play services' cache. */
    @Volatile private var last: String? = null
    override val account: String? get() = store.account

    override suspend fun token(): String {
        val email = account ?: throw OpsAuthException("Connect Google Sheets first.")
        val result = try { Identity.getAuthorizationClient(context).authorize(sheetsAuthorizationRequest(email)).awaitDrive() }
        catch (error: ApiException) { throw sheetsAuthorizationError(error) }
        if (result.hasResolution()) throw OpsAuthException()
        return (result.accessToken?.takeIf { it.isNotBlank() } ?: throw OpsAuthException()).also { last = it }
    }

    override suspend fun invalidate(token: String) {
        if (last == token) last = null
        try { Identity.getAuthorizationClient(context).clearToken(ClearTokenRequest.builder().setToken(token).build()).awaitDrive() }
        catch (_: ApiException) { /* A token that stays cached is refused again and then asks to connect again. */ }
    }

    /**
     * Best effort: drops [account]'s cached Sheets token from Play services. Access itself is not revoked: Google revokes
     * a whole grant at once, which would also end Drive backup for the same account.
     */
    suspend fun forgetCachedToken(account: String?) {
        val token = last ?: account?.let { email -> runCatching {
            Identity.getAuthorizationClient(context).authorize(sheetsAuthorizationRequest(email)).awaitDrive()
                .takeIf { !it.hasResolution() }?.accessToken
        }.getOrNull() }
        token?.takeIf { it.isNotBlank() }?.let { invalidate(it) }
        last = null
    }
}
