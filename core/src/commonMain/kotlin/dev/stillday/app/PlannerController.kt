package dev.stillday.app

import dev.stillday.app.backup.DriveSync
import dev.stillday.app.data.PlannerRepository
import dev.stillday.domain.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * What the screens use to read and change planner data. [scope] lives as long as the screens; [afterChange] is the
 * platform's follow-up work after records or settings change (Android: rescheduling reminders). [ops] syncs linked
 * Google spreadsheets; null where a platform has no Sheets connection (the studio build).
 */
class PlannerController(val repository: PlannerRepository, val driveBackup: DriveSync, private val scope: CoroutineScope,
    val ops: dev.stillday.app.ops.OpsSync? = null, private val afterChange: suspend () -> Unit) {
    val state = repository.state
    private val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val events = messages.asSharedFlow()
    init { action { repository.initialize(); afterChange() } }
    /** Runs the platform's follow-up work, for changes saved through [repository] directly. */
    suspend fun refreshAfterChange() = afterChange()
    fun action(message: String? = null, task: suspend () -> Unit) {
        scope.launch {
            try {
                task()
                if (message != null) messages.emit(message)
            } catch (e: Exception) { messages.emit(e.message ?: "Couldn't save. Please check your entries.") }
        }
    }
    fun edit(message: String? = null, transform: (Snapshot) -> Snapshot) = action(message) {
        repository.change(transform)
        afterChange()
    }
    fun preferences(transform: (Preferences) -> Preferences) = action {
        repository.preferences(transform)
        afterChange()
    }
}
