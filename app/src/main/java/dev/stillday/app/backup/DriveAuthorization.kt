package dev.stillday.app.backup

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import java.io.IOException
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

const val DRIVE_BACKUP_SCOPE = "https://www.googleapis.com/auth/drive.appdata"
fun driveAuthorizationRequest(email: String) = AuthorizationRequest.builder()
    .setAccount(Account(email, "com.google")).setRequestedScopes(listOf(Scope(DRIVE_BACKUP_SCOPE))).build()

suspend fun <T> Task<T>.awaitDrive(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
    addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
    addOnCanceledListener { continuation.cancel() }
}

fun driveAuthorizationError(error: ApiException): Exception = when (error.statusCode) {
    CommonStatusCodes.SIGN_IN_REQUIRED, CommonStatusCodes.CANCELED -> DriveAuthException("Reconnect Google Drive to continue automatic backups (Google status ${error.statusCode}).")
    CommonStatusCodes.DEVELOPER_ERROR -> DriveAuthException("Google Drive authorization needs setup. Verify the Android OAuth package and signing SHA-1 in your Google Cloud project (Google status ${error.statusCode}).")
    else -> IOException("Google authorization is unavailable. Your local changes are saved and backup will retry (Google status ${error.statusCode}).", error)
}

private const val SIGN_IN_CANCELLED = 12501
/** For a failure while the user is connecting. A null error means the screen was closed without a result. */
fun driveConsentMessage(error: ApiException?): String = when (error?.statusCode) {
    null -> "Drive connection cancelled. Your local data is unchanged."
    CommonStatusCodes.CANCELED, SIGN_IN_CANCELLED -> "Drive connection cancelled (Google status ${error.statusCode}). Your local data is unchanged."
    CommonStatusCodes.DEVELOPER_ERROR -> driveAuthorizationError(error).message.orEmpty()
    else -> "Google did not complete the Drive connection (Google status ${error.statusCode}). Check your connection and try again. Your local data is unchanged."
}

class GoogleDriveTokens(private val context: Context) : DriveTokens {
    override suspend fun token(account: String): String {
        val result = try { Identity.getAuthorizationClient(context).authorize(driveAuthorizationRequest(account)).awaitDrive() }
        catch (error: ApiException) { throw driveAuthorizationError(error) }
        if (result.hasResolution()) throw DriveAuthException()
        return result.accessToken?.takeIf { it.isNotBlank() } ?: throw DriveAuthException()
    }
    override suspend fun invalidate(token: String) {
        try { Identity.getAuthorizationClient(context).clearToken(ClearTokenRequest.builder().setToken(token).build()).awaitDrive() }
        catch (_: ApiException) { /* A token that stays cached is refused again and then asks to reconnect. */ }
    }
}
