package dev.stillday.app.ops

import android.accounts.AccountManager
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import dev.stillday.app.backup.DriveSync
import dev.stillday.app.backup.awaitDrive
import dev.stillday.app.data.AppState
import dev.stillday.app.ui.QuietCard
import dev.stillday.domain.DisplayDates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/** One line about Ops sync for the connection card. */
internal fun opsStatusLine(state: OpsSyncState, linked: Int): String = when (state.phase) {
    OpsSyncPhase.SIGNED_OUT -> "Not connected."
    OpsSyncPhase.IDLE -> if (linked == 0) "Connected. Link a spreadsheet to start syncing." else "Connected. Waiting to sync."
    OpsSyncPhase.SYNCING -> "Syncing with Google Sheets…"
    OpsSyncPhase.SYNCED -> if (linked == 0) "Connected. Link a spreadsheet to start syncing." else "Your sheets and Stillday are in sync."
    OpsSyncPhase.PAUSED -> state.message ?: "A sheet is waiting for your decision in Ops."
    OpsSyncPhase.ERROR -> state.message ?: "Ops couldn't reach Google Sheets. It will try again."
}

/**
 * Connects Ops to a Google account on the phone: the Drive backup account is offered first, then Google's account
 * picker; Play services shows the Sheets consent screen when it is needed.
 */
@Composable fun OpsConnectionControls(manager: OpsSyncManager, drive: DriveSync, appState: StateFlow<AppState>) {
    val state by manager.sync.state.collectAsStateWithLifecycle()
    val driveState by drive.state.collectAsStateWithLifecycle()
    val app by appState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var account by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var choose by remember { mutableStateOf(false) }
    var disconnect by remember { mutableStateOf(false) }
    val connected = state.account

    fun run(task: suspend () -> Unit) {
        if (busy) return
        busy = true; message = null
        scope.launch {
            try { task() }
            catch (error: CancellationException) { throw error }
            catch (error: ApiException) { message = sheetsConsentMessage(error) }
            catch (error: Exception) { message = error.message?.take(400) ?: "Could not connect Google Sheets. Check your connection and try again." }
            finally { busy = false }
        }
    }
    fun granted(email: String) {
        manager.connect(email)
        message = "Google Sheets connected as $email."
    }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        busy = false
        if (result.resultCode == Activity.RESULT_OK) run {
            val grant = Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(result.data)
            require(!grant.accessToken.isNullOrBlank()) { "Google Sheets access was not granted." }
            granted(account)
        } else {
            // Google also closes its screen without success on setup and service errors. Do not call those cancellations.
            val failure = result.data?.let { data ->
                runCatching { Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data) }.exceptionOrNull() as? ApiException
            }
            message = sheetsConsentMessage(failure)
        }
    }
    fun authorize(email: String) {
        account = email
        run {
            val result = Identity.getAuthorizationClient(context).authorize(sheetsAuthorizationRequest(email)).awaitDrive()
            if (result.hasResolution()) {
                val pending = result.pendingIntent ?: error("Google could not open its consent screen.")
                consent.launch(IntentSenderRequest.Builder(pending.intentSender).build())
            } else granted(email)
        }
    }
    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val selected = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        if (result.resultCode == Activity.RESULT_OK && !selected.isNullOrBlank()) authorize(selected)
        else message = "No Google account selected. Ops keeps working with the rows already in Stillday."
    }
    fun pickAccount() {
        choose = false
        try {
            chooser.launch(AccountManager.newChooseAccountIntent(null, null, arrayOf("com.google"),
                "Choose the Google account that can edit your spreadsheets", null, null, null))
        } catch (_: Exception) { message = "Google account selection is unavailable. Install or enable Google Play services to connect Google Sheets." }
    }
    fun connect() {
        message = null
        if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) != ConnectionResult.SUCCESS) {
            message = "Google Play services is missing or out of date on this phone. Update it from the Play Store, then connect Google Sheets."
            return
        }
        if (driveState.link != null) choose = true else pickAccount()
    }

    QuietCard {
        Text("Google Sheets", style = MaterialTheme.typography.titleLarge)
        if (connected == null) {
            Text("Connect the Google account that can edit your spreadsheets. Edits in Ops go to the sheet, and changes in the sheet come back here.",
                style = MaterialTheme.typography.bodyMedium)
            Button(onClick = ::connect, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Connect Google Sheets") }
            state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        } else {
            Text(connected, style = MaterialTheme.typography.titleMedium)
            Text(opsStatusLine(state, app.preferences.opsSpreadsheets.size), style = MaterialTheme.typography.bodyMedium)
            state.lastSynced?.let { at ->
                val time = Instant.ofEpochMilli(at).atZone(ZoneId.of(app.preferences.timezone))
                Text("Last sync: ${DisplayDates.format(time.toLocalDate())} · ${time.toLocalTime().withSecond(0).withNano(0)}", style = MaterialTheme.typography.labelMedium)
            }
            // A refused sign-in stops every sheet (no per-sheet error): consent must be given again.
            if (state.phase == OpsSyncPhase.ERROR && state.errors.isEmpty())
                Button(onClick = { authorize(connected) }, enabled = !busy) { Text("Reconnect Google Sheets") }
            else OutlinedButton(onClick = { manager.sync.refresh() }, enabled = !busy && state.phase != OpsSyncPhase.SYNCING) { Text("Sync now") }
            TextButton(onClick = { disconnect = true }, enabled = !busy) { Text("Disconnect Google Sheets") }
        }
        if (busy || state.phase == OpsSyncPhase.SYNCING) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.takeIf { it != state.message }?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Text("Stillday opens only the spreadsheets you link in Ops. Your rows stay on this phone and in its backups.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    if (choose) driveState.link?.account?.let { driveAccount ->
        AlertDialog(onDismissRequest = { choose = false }, title = { Text("Connect Google Sheets") },
            text = { Text("Use the account of your Drive backup? It needs permission to edit the spreadsheets you link.") },
            confirmButton = { TextButton(onClick = { choose = false; authorize(driveAccount) }) { Text("Use $driveAccount") } },
            dismissButton = { TextButton(onClick = ::pickAccount) { Text("Use another account") } })
    }
    if (disconnect) AlertDialog(onDismissRequest = { disconnect = false }, title = { Text("Disconnect Google Sheets?") },
        text = { Text("Ops stops syncing. Your spreadsheets and the rows already in Stillday stay as they are. Connect again any time to continue.") },
        confirmButton = { TextButton(onClick = { run { manager.disconnect(); disconnect = false; message = "Google Sheets disconnected." } }, enabled = !busy) { Text("Disconnect") } },
        dismissButton = { TextButton(onClick = { disconnect = false }) { Text("Cancel") } })
}
