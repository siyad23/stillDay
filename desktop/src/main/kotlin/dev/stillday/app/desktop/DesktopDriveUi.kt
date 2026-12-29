package dev.stillday.app.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.stillday.app.backup.*
import dev.stillday.app.data.AppState
import dev.stillday.app.desktop.drive.DesktopDriveSync
import dev.stillday.app.ui.EditorDialog
import dev.stillday.app.ui.LocalPlatformServices
import dev.stillday.app.ui.QuietCard
import dev.stillday.app.ui.dateLabel
import dev.stillday.domain.DisplayDates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId

private data class DriveRestorePreview(val file: DriveFile, val remote: RemoteBackup, val localHash: String)

/** The desktop counterpart of Android's DriveBackupControls: Google sign-in happens in the browser instead of Play services. */
@Composable fun DesktopDriveControls(manager: DesktopDriveSync, appState: StateFlow<AppState>, setup: Boolean) {
    val state by manager.state.collectAsStateWithLifecycle()
    val app by appState.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var account by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var signingIn by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var files by remember { mutableStateOf<List<DriveFile>?>(null) }
    var preview by remember { mutableStateOf<DriveRestorePreview?>(null) }
    var newName by remember { mutableStateOf<String?>(null) }
    var disconnect by remember { mutableStateOf(false) }
    var conflict by remember { mutableStateOf(false) }
    var safetyFiles by remember { mutableStateOf<List<File>?>(null) }
    var safetyFile by remember { mutableStateOf<File?>(null) }
    var signIn by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    fun run(task: suspend () -> Unit) {
        if (busy) return
        busy = true; message = null
        scope.launch {
            try { task() }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) { message = error.message?.take(400) ?: "Could not connect to Drive. Check your connection." }
            finally { busy = false }
        }
    }
    fun connect(action: String) {
        if (busy) return
        busy = true; message = null; signingIn = true
        signIn = scope.launch {
            try {
                val hint = state.link?.account?.takeIf { action == "RECONNECT" }
                val signedIn = manager.signIn(hint)
                if (action == "RECONNECT" && hint != null && !signedIn.equals(hint, ignoreCase = true))
                    error("You signed in as $signedIn, but this backup belongs to $hint. Sign in with $hint, or choose another backup.")
                account = signedIn
                signingIn = false
                when (action) {
                    "NEW" -> newName = "Stillday backup.json"
                    "RECONNECT" -> manager.syncNow(wait = true)
                    else -> files = manager.list(signedIn)
                }
            } catch (error: CancellationException) { message = "Sign-in cancelled."; }
            catch (error: Exception) { message = error.message?.take(400) ?: "Could not connect to Drive. Check your connection." }
            finally { busy = false; signingIn = false; signIn = null }
        }
    }
    val exportSafety = LocalPlatformServices.current.rememberCreateDocument("application/json") { writer ->
        val file = safetyFile
        if (writer != null && file != null) run {
            withContext(Dispatchers.IO) {
                writer.open()?.use { output -> file.inputStream().use { it.copyTo(output) } } ?: error("Could not open the safety-copy destination.")
            }
            message = "Safety copy exported."
        }
        safetyFile = null
    }

    QuietCard {
        Text(if (setup) "Start with your Google Drive backup" else "Google Drive automatic backup", style = MaterialTheme.typography.titleLarge)
        if (!manager.configured) {
            Text("Google Drive is not set up in this build of Stillday. Your planner works fully offline; use Export backup to move data between devices.",
                style = MaterialTheme.typography.bodyMedium)
            Text("Builders: add a Desktop OAuth client ID and secret (see docs/WINDOWS.md).", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@QuietCard
        }
        if (state.link == null) {
            Text(if (setup) "Pick up where you left off, or start fresh. Your changes will be backed up automatically." else
                "Restore your saved days, or create a new backup. Changes sync automatically while Stillday runs, also from the tray.", style = MaterialTheme.typography.bodyMedium)
            Button(onClick = { connect("RESTORE") }, enabled = !busy && state.phase != BackupSyncPhase.SYNCING, modifier = Modifier.fillMaxWidth()) { Text("Restore from Google Drive") }
            OutlinedButton(onClick = { connect("NEW") }, enabled = !busy && state.phase != BackupSyncPhase.SYNCING, modifier = Modifier.fillMaxWidth()) { Text("Start a new Drive backup") }
            state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        } else {
            val link = state.link!!
            Text(link.name, style = MaterialTheme.typography.titleMedium)
            Text(link.account, style = MaterialTheme.typography.bodyMedium)
            Text(state.message ?: "Automatic backup is connected.", style = MaterialTheme.typography.bodyMedium)
            if (link.lastSynced > 0) {
                val time = Instant.ofEpochMilli(link.lastSynced).atZone(ZoneId.of(app.preferences.timezone))
                Text("Last sync: ${DisplayDates.format(time.toLocalDate())} · ${time.toLocalTime().withSecond(0).withNano(0)}", style = MaterialTheme.typography.labelMedium)
            }
            if (state.phase == BackupSyncPhase.CONFLICT) Button(onClick = { conflict = true }, enabled = !busy) { Text("Review both copies") }
            if (state.phase == BackupSyncPhase.AUTH_REQUIRED) Button(onClick = { connect("RECONNECT") }, enabled = !busy) { Text("Reconnect Google Drive") }
            else OutlinedButton(onClick = { run { manager.syncNow() } }, enabled = !busy && state.phase != BackupSyncPhase.SYNCING) { Text("Sync now") }
            if (!setup) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { connect("RESTORE") }, enabled = !busy) { Text("Choose backup") }
                TextButton(onClick = { connect("NEW") }, enabled = !busy) { Text("New backup") }
            }
            TextButton(onClick = { disconnect = true }, enabled = !busy) { Text("Disconnect Drive") }
        }
        if (signingIn) {
            Text("Finish signing in to Google in your browser, then return here.", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { signIn?.cancel() }) { Text("Cancel sign-in") }
        }
        if (busy || state.phase == BackupSyncPhase.SYNCING) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.takeIf { it != state.message }?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Text(if (setup) "Only Stillday backups in your private Drive app folder are accessed. Works offline once set up." else
            "Stored in Stillday's private app folder in your Google Drive. Other Drive files are not accessed. Offline changes stay on this PC until synced.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!setup && manager.safetyCopies().isNotEmpty()) TextButton(onClick = { safetyFiles = manager.safetyCopies() }) { Text("Export a safety copy") }
    }

    newName?.let { name -> EditorDialog("Create a Drive backup", { if (!busy) newName = null }, {
        run { manager.create(account, name); newName = null }
    }, "Create backup") {
        OutlinedTextField(name, { newName = it }, label = { Text("Backup name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Text("Your current records and settings will be copied to a new file. Existing Drive backups stay unchanged.")
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    } }
    files?.let { choices -> EditorDialog("Choose a Drive backup", { files = null }, { files = null }, "Done") {
        Text(account, style = MaterialTheme.typography.bodySmall)
        if (choices.isEmpty()) Text("No Stillday backups were found in this account. Choose Start a new Drive backup to create one.")
        choices.forEach { file -> OutlinedButton(onClick = {
            run { val (remote, localHash) = manager.preview(account, file); preview = DriveRestorePreview(file, remote, localHash); files = null }
        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Column {
                Text(file.name)
                if (file.modifiedTime.isNotBlank()) {
                    val time = runCatching { Instant.parse(file.modifiedTime).atZone(ZoneId.of(app.preferences.timezone)) }.getOrNull()
                    time?.let { Text("Modified ${DisplayDates.format(it.toLocalDate())} · ${it.toLocalTime().withSecond(0).withNano(0)}", style = MaterialTheme.typography.bodySmall) }
                }
            }
        } }
    } }
    preview?.let { selected -> AlertDialog(onDismissRequest = { if (!busy) preview = null }, title = { Text("Restore this Drive backup?") },
        text = { Text("${selected.file.name}\n${backupSummary(selected.remote.content)}\n\nCurrent local data will be replaced. A safety copy is saved on this PC. This Drive file will then stay in sync with your changes.") },
        confirmButton = { TextButton(onClick = { run {
            manager.restore(account, selected.file, selected.remote.revision, selected.localHash); preview = null
        } }, enabled = !busy) { Text("Restore and sync") } },
        dismissButton = { TextButton(onClick = { preview = null }, enabled = !busy) { Text("Cancel") } }) }
    if (disconnect) AlertDialog(onDismissRequest = { disconnect = false }, title = { Text("Disconnect automatic backup?") },
        text = { Text("Local data and the Drive file stay intact. Any unsynced changes remain only on this PC until you reconnect.") },
        confirmButton = { TextButton(onClick = { run { manager.disconnect(); disconnect = false } }, enabled = !busy) { Text("Disconnect") } },
        dismissButton = { TextButton(onClick = { disconnect = false }) { Text("Cancel") } })
    suspend fun resolve(useDrive: Boolean) {
        try { manager.resolve(useDrive) } catch (error: DriveAuthException) { conflict = false; throw error }
        conflict = false
    }
    if (conflict) state.conflict?.let { copies -> EditorDialog("Choose which copy to keep", { conflict = false }, {
        run { resolve(true) }
    }, "Use Drive copy") {
        Text("This PC: ${backupSummary(copies.local)}")
        Text("Google Drive: ${backupSummary(copies.remote.content)}")
        Text("Use Drive replaces local data. Keep this PC replaces the Drive backup. Both versions are preserved as safety copies on this PC.")
        OutlinedButton(onClick = { run { resolve(false) } }, enabled = !busy) { Text("Keep this PC") }
    } }
    safetyFiles?.let { choices -> EditorDialog("Export a safety copy", { safetyFiles = null }, { safetyFiles = null }, "Done") {
        choices.forEach { file -> val content = runCatching { BackupContent.parse(file.readText(Charsets.UTF_8)) }.getOrNull()
            if (content != null) TextButton(onClick = { safetyFile = file; safetyFiles = null; exportSafety("stillday-safety-copy.json") }) {
                Text("${dateLabel(content.backup.exportedAt)} · ${backupSummary(content)}")
            }
        }
    } }
}

private fun backupSummary(content: BackupContent): String = with(content.backup.data) {
    "${semesters.size} semesters, ${courses.size} courses, ${topics.size} topics, ${reviews.size} study records"
}
