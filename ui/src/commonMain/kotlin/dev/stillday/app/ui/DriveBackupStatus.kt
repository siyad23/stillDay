package dev.stillday.app.ui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.stillday.app.PlannerController
import dev.stillday.app.backup.BackupSyncPhase

@Composable fun DriveBackupLifecycle(vm: PlannerController) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(lifecycle) { if (lifecycle == Lifecycle.State.RESUMED) vm.driveBackup.onForeground() }
}

@Composable fun DriveBackupNotice(vm: PlannerController, openSettings: () -> Unit) {
    val state by vm.driveBackup.state.collectAsStateWithLifecycle()
    if (state.link != null && state.phase in listOf(BackupSyncPhase.CONFLICT, BackupSyncPhase.AUTH_REQUIRED, BackupSyncPhase.PENDING, BackupSyncPhase.ERROR)) {
        QuietCard {
            Text(when (state.phase) {
                BackupSyncPhase.CONFLICT -> "Backup needs your choice"
                BackupSyncPhase.AUTH_REQUIRED -> "Reconnect your backup"
                BackupSyncPhase.ERROR -> "Backup needs attention"
                else -> "Backup waiting to sync"
            }, style = MaterialTheme.typography.titleSmall)
            Text("Your changes are saved on this device.", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = openSettings) { Text("Backup settings") }
        }
    }
}
