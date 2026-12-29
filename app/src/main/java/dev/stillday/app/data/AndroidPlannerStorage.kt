package dev.stillday.app.data

import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import dev.stillday.app.AgendaWidgets
import dev.stillday.app.QuizWidgets
import java.io.File
import java.time.Clock

private val Context.settingsStore by preferencesDataStore("stillday_settings")

/** The Android repository: records in Room, settings in the app's DataStore, and home-screen widgets kept current. */
fun PlannerRepository(context: Context, database: PlannerDatabase, clock: Clock = Clock.systemUTC()): PlannerRepository =
    PlannerRepository(database.planner(), context.settingsStore, File(context.filesDir, "pending-backup-import.json"), clock) { change ->
        AgendaWidgets.refresh(context)
        if (change != PlannerChange.RECORDS) QuizWidgets.refresh(context)
    }
