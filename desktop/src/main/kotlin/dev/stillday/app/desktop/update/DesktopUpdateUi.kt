package dev.stillday.app.desktop.update

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.stillday.app.ui.QuietCard
import dev.stillday.app.ui.SectionTitle
import kotlinx.coroutines.launch

/** Settings → App updates on Windows. */
@Composable fun DesktopUpdateControls(updater: DesktopUpdater, version: String, quit: () -> Unit) {
    val state by updater.state.collectAsState()
    val scope = rememberCoroutineScope()
    SectionTitle("App updates")
    QuietCard {
        Text("Stillday $version for Windows", style = MaterialTheme.typography.titleMedium)
        Text(statusText(state), style = MaterialTheme.typography.bodyMedium,
            color = if (state.phase == UpdatePhase.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        if (state.phase == UpdatePhase.DOWNLOADING) state.update?.let { update ->
            LinearProgressIndicator(progress = { (state.downloaded.toFloat() / update.manifest.sizeBytes).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        }
        UpdateActions(updater, state, quit) { scope.launch { updater.check() } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Check automatically", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(state.automatic, updater::setAutomatic, modifier = Modifier.semantics { contentDescription = "Check for updates automatically" })
        }
        Text("Updates come from Stillday's GitHub releases and are checked against the published SHA-256 before installing. Your data stays.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Offers an update found by an automatic check, once per version and session. */
@Composable fun DesktopUpdatePrompt(updater: DesktopUpdater, quit: () -> Unit) {
    val state by updater.state.collectAsState()
    var dismissed by remember { mutableStateOf<String?>(null) }
    val update = state.update ?: return
    if (state.phase !in setOf(UpdatePhase.AVAILABLE, UpdatePhase.DOWNLOADING, UpdatePhase.READY) || dismissed == update.manifest.versionName) return
    AlertDialog(onDismissRequest = { dismissed = update.manifest.versionName },
        title = { Text("Stillday ${update.manifest.versionName} is available") },
        text = {
            Column {
                Text(statusText(state))
                if (state.phase == UpdatePhase.DOWNLOADING) LinearProgressIndicator(progress = {
                    (state.downloaded.toFloat() / update.manifest.sizeBytes).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            when (state.phase) {
                UpdatePhase.AVAILABLE -> TextButton(onClick = updater::download) { Text("Download") }
                UpdatePhase.READY -> TextButton(onClick = { updater.install(quit) }, enabled = updater.appExe != null) { Text("Install and restart") }
                else -> {}
            }
        },
        dismissButton = { TextButton(onClick = { dismissed = update.manifest.versionName }) { Text("Later") } })
}

@Composable private fun UpdateActions(updater: DesktopUpdater, state: DesktopUpdateState, quit: () -> Unit, check: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(androidx.compose.ui.unit.Dp(8f))) {
        when (state.phase) {
            UpdatePhase.AVAILABLE -> Button(onClick = updater::download) { Text("Download update") }
            UpdatePhase.READY -> Button(onClick = { updater.install(quit) }, enabled = updater.appExe != null) { Text("Install and restart") }
            UpdatePhase.CHECKING, UpdatePhase.DOWNLOADING, UpdatePhase.INSTALLING -> {}
            else -> OutlinedButton(onClick = check) { Text("Check for updates") }
        }
    }
}

private fun statusText(state: DesktopUpdateState): String = when (state.phase) {
    UpdatePhase.IDLE -> "Checks for updates automatically when switched on below."
    UpdatePhase.CHECKING -> "Checking for updates…"
    UpdatePhase.UP_TO_DATE -> state.message ?: "Stillday is up to date."
    UpdatePhase.AVAILABLE -> "Version ${state.update?.manifest?.versionName} is available (${mb(state.update?.manifest?.sizeBytes)})."
    UpdatePhase.DOWNLOADING -> "Downloading ${mb(state.downloaded)} of ${mb(state.update?.manifest?.sizeBytes)}…"
    UpdatePhase.READY -> "Downloaded and verified. Stillday closes, installs the update and opens again."
    UpdatePhase.INSTALLING -> "Installing…"
    UpdatePhase.ERROR -> state.message ?: "The update didn't finish. Try again."
}

private fun mb(bytes: Long?) = "%.0f MB".format((bytes ?: 0) / 1_000_000.0)
