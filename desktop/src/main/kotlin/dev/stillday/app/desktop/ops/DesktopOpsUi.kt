package dev.stillday.app.desktop.ops

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.stillday.app.data.AppState
import dev.stillday.app.desktop.drive.DesktopDriveSync
import dev.stillday.app.ops.OpsSyncPhase
import dev.stillday.app.ops.OpsSyncState
import dev.stillday.app.ui.QuietCard
import dev.stillday.domain.DisplayDates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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

/** The desktop counterpart of Android's OpsConnectionControls: Google sign-in happens in the browser. */
@Composable fun DesktopOpsControls(ops: DesktopOps, drive: DesktopDriveSync, appState: StateFlow<AppState>) {
    val state by ops.sync.state.collectAsStateWithLifecycle()
    val app by appState.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var signIn by remember { mutableStateOf<Job?>(null) }
    var disconnect by remember { mutableStateOf(false) }
    val connected = state.account

    fun connect(hint: String?) {
        if (busy) return
        busy = true; message = null
        signIn = scope.launch {
            try { message = "Google Sheets connected as ${ops.connect(hint)}." }
            catch (error: CancellationException) { message = "Sign-in cancelled. Nothing was changed." }
            catch (error: Exception) { message = error.message?.take(400) ?: "Could not connect Google Sheets. Check your connection and try again." }
            finally { busy = false; signIn = null }
        }
    }

    QuietCard {
        Text("Google Sheets", style = MaterialTheme.typography.titleLarge)
        if (!ops.configured) {
            Text("Google Sheets is not set up in this build of Stillday. Ops needs a Google sign-in to sync your spreadsheets.",
                style = MaterialTheme.typography.bodyMedium)
            Text("Builders: add a Desktop OAuth client ID and secret (see docs/WINDOWS.md and docs/GOOGLE_SHEETS_SETUP.md).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@QuietCard
        }
        if (connected == null) {
            Text("Connect the Google account that can edit your spreadsheets. Edits in Ops go to the sheet, and changes in the sheet come back here.",
                style = MaterialTheme.typography.bodyMedium)
            // Google's page preselects the Drive backup account; another account can be chosen there.
            Button(onClick = { connect(drive.state.value.link?.account) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Connect Google Sheets") }
            state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        } else {
            Text(connected, style = MaterialTheme.typography.titleMedium)
            Text(opsStatusLine(state, app.preferences.opsSpreadsheets.size), style = MaterialTheme.typography.bodyMedium)
            state.lastSynced?.let { at ->
                val time = Instant.ofEpochMilli(at).atZone(ZoneId.of(app.preferences.timezone))
                Text("Last sync: ${DisplayDates.format(time.toLocalDate())} · ${time.toLocalTime().withSecond(0).withNano(0)}", style = MaterialTheme.typography.labelMedium)
            }
            // A refused sign-in stops every sheet (no per-sheet error): the user must sign in again.
            if (state.phase == OpsSyncPhase.ERROR && state.errors.isEmpty())
                Button(onClick = { connect(connected) }, enabled = !busy) { Text("Reconnect Google Sheets") }
            else OutlinedButton(onClick = { ops.sync.refresh() }, enabled = !busy && state.phase != OpsSyncPhase.SYNCING) { Text("Sync now") }
            TextButton(onClick = { disconnect = true }, enabled = !busy) { Text("Disconnect Google Sheets") }
        }
        if (signIn != null) {
            Text("Waiting for Google in your browser…", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { signIn?.cancel() }) { Text("Cancel sign-in") }
        }
        if (busy || state.phase == OpsSyncPhase.SYNCING) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.takeIf { it != state.message }?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Text("Stillday opens only the spreadsheets you link in Ops. Your rows stay on this PC and in its backups.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    if (disconnect) AlertDialog(onDismissRequest = { disconnect = false }, title = { Text("Disconnect Google Sheets?") },
        text = { Text("Ops stops syncing. Your spreadsheets and the rows already in Stillday stay as they are. Connect again any time to continue.") },
        confirmButton = { TextButton(onClick = { ops.disconnect(); disconnect = false; message = "Google Sheets disconnected." }) { Text("Disconnect") } },
        dismissButton = { TextButton(onClick = { disconnect = false }) { Text("Cancel") } })
}
