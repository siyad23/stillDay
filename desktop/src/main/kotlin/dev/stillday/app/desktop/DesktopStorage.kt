package dev.stillday.app.desktop

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import dev.stillday.app.data.AtomicTextFile
import dev.stillday.app.data.PlannerRepository
import dev.stillday.app.data.SnapshotStore
import dev.stillday.app.data.plannerJson
import dev.stillday.domain.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import okio.Path.Companion.toOkioPath
import java.io.File
import java.time.Clock

/**
 * Where the desktop app keeps everything: `%APPDATA%\Stillday` on Windows, `~/.stillday` elsewhere. `STILLDAY_DATA_DIR`
 * points a test run at another folder.
 */
object DesktopPaths {
    fun defaultRoot(env: Map<String, String> = System.getenv(), home: String = System.getProperty("user.home")): File =
        env["STILLDAY_DATA_DIR"]?.takeIf { it.isNotBlank() }?.let(::File)
            ?: env["APPDATA"]?.takeIf { it.isNotBlank() }?.let { File(it, "Stillday") } ?: File(home, ".stillday")
}

/** The files under one data folder. Tests pass a temporary folder. */
class DesktopStorage(val root: File) {
    val snapshot = File(root, "planner.json")
    val settings = File(root, "stillday_settings.preferences_pb")
    val importJournal = File(root, "pending-backup-import.json")
    val driveBase = File(root, "drive-sync-base")
    val driveLink = File(root, "drive-link.json")
    val driveTokens = File(root, "drive-tokens.bin")
    val safetyCopies = File(root, "backup-safety-copies")
    /** Ops (Google Sheets): the connected account, its encrypted sign-in and the last agreed copy of each spreadsheet. */
    val opsAccount = File(root, "ops-account.txt")
    val opsTokens = File(root, "ops-tokens.bin")
    val opsBase = File(root, "ops-sync-base")
    val window = File(root, "window.json")
    val instanceLock = File(root, "instance.lock")
    val instancePort = File(root, "instance.port")
    init { root.mkdirs() }

    /** One DataStore per file and process; [scope] owns it (tests cancel it before opening the folder again). */
    fun settingsStore(scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())): DataStore<Preferences> =
        PreferenceDataStoreFactory.createWithPath(scope = scope, produceFile = { settings.absoluteFile.toOkioPath() })

    fun repository(clock: Clock = Clock.systemUTC(), scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())): PlannerRepository =
        PlannerRepository(JsonSnapshotStore(snapshot), settingsStore(scope), importJournal, clock)
}

/**
 * All planner records in one JSON file. Every write replaces the whole file through [AtomicTextFile] (temporary file,
 * fsync, atomic rename), so a crash mid-write leaves the previous complete copy and at most a stray `.new` file, which
 * is ignored and overwritten. Authorized imports are additionally journalled by [PlannerRepository].
 */
class JsonSnapshotStore(file: File) : SnapshotStore {
    private val file = AtomicTextFile(file)
    private val mutex = Mutex()

    override suspend fun load(): Snapshot = mutex.withLock {
        withContext(Dispatchers.IO) { if (file.exists()) plannerJson.decodeFromString<Snapshot>(file.read()) else Snapshot() }
    }

    override suspend fun replace(s: Snapshot) = mutex.withLock {
        withContext(Dispatchers.IO) { file.write(plannerJson.encodeToString(s)) }
    }

    override suspend fun update(previous: Snapshot, next: Snapshot) = replace(next)
}
