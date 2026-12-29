package dev.stillday.app.backup

import kotlinx.coroutines.flow.StateFlow

data class DriveBackupState(val phase: BackupSyncPhase = BackupSyncPhase.DISCONNECTED, val link: DriveLink? = null,
    val message: String? = null, val conflict: BackupConflict? = null)

/**
 * The part of automatic Drive backup that shared screens use. Each platform connects, schedules and signs in its own way
 * (Android: WorkManager and Google Play services).
 */
interface DriveSync {
    val state: StateFlow<DriveBackupState>
    /** Forget the connection. The Drive file and local data stay. */
    suspend fun disconnect()
    /** The app became visible: check Drive soon. */
    fun onForeground()
}
