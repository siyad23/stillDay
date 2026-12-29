package dev.stillday.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.stillday.app.data.PlannerRepository
import dev.stillday.domain.*

/** Keeps the shared [PlannerController] across configuration changes. Android-only screens also use this directly. */
class PlannerViewModel(application: Application) : AndroidViewModel(application) {
    val repository: PlannerRepository = (application as StilldayApplication).repository
    val updates = (application as StilldayApplication).updates
    val driveBackup = (application as StilldayApplication).driveBackup
    /** Google Sheets sync for Ops; the studio build has no Google connection. */
    private val ops = if (BuildConfig.BUILD_TYPE == "studio") null else (application as StilldayApplication).opsSync.sync
    val controller = PlannerController(repository, driveBackup, viewModelScope, ops) { Reminders.refresh(application, repository) }
    val state = controller.state
    val events = controller.events
    fun action(message: String? = null, task: suspend () -> Unit) = controller.action(message, task)
    fun edit(message: String? = null, transform: (Snapshot) -> Snapshot) = controller.edit(message, transform)
    fun preferences(transform: (Preferences) -> Preferences) = controller.preferences(transform)
}
