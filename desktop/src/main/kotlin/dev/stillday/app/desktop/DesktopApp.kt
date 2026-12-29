package dev.stillday.app.desktop

import dev.stillday.app.PlannerController
import dev.stillday.app.data.PlannerRepository
import dev.stillday.app.desktop.drive.DesktopBackupStore
import dev.stillday.app.desktop.drive.DesktopDriveSync
import dev.stillday.app.desktop.drive.OAuthClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.File

/**
 * Everything the desktop app wires together, created once per process (the window and tray come and go around it).
 * Further sync channels hook in here: they share [repository], [backupStore], [scope] and the data folder [root].
 */
class DesktopApp(val storage: DesktopStorage, notify: (ReminderNotice) -> Unit) {
    /** `%APPDATA%\Stillday`, or the folder from STILLDAY_DATA_DIR. */
    val root: File get() = storage.root
    /** Lives until Quit: sync and reminders keep running while the window is hidden in the tray. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val repository: PlannerRepository = storage.repository()
    /** The repository as a sync endpoint: replace keeps this PC's theme and notification settings; keeps safety copies. */
    val backupStore = DesktopBackupStore(storage.safetyCopies, repository)
    val drive = DesktopDriveSync(repository, storage, OAuthClient(DesktopBuildConfig.CLIENT_ID, DesktopBuildConfig.CLIENT_SECRET),
        DesktopBuildConfig.VERSION_CODE, scope, local = backupStore)
    val reminders = DesktopReminders(repository, scope, notify)
    /** Pairing keys and the Sheets sign-in are DPAPI-encrypted; unprotected only in non-Windows dev runs. */
    private val secrets: dev.stillday.app.desktop.drive.SecretCipher =
        if (dev.stillday.app.desktop.drive.Dpapi.available) dev.stillday.app.desktop.drive.Dpapi else object : dev.stillday.app.desktop.drive.SecretCipher {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray) = sealed
        }
    /** Ops: two-way sync with the user's Google Sheets, signed in with the same Desktop OAuth client as Drive. */
    val ops = dev.stillday.app.desktop.ops.DesktopOps(repository, storage, OAuthClient(DesktopBuildConfig.CLIENT_ID, DesktopBuildConfig.CLIENT_SECRET),
        scope, secrets)
    val controller = PlannerController(repository, drive, scope, ops.sync) { reminders.refresh() }
    /** Same-Wi-Fi sync with paired phones. */
    val lan = dev.stillday.app.desktop.lan.DesktopLanSync(root, backupStore, repository, scope, secrets)

    /**
     * Whether the window is on screen (false while Stillday waits in the tray). Ops checks the sheets less often while
     * hidden, and checks at once when the window is shown again.
     */
    var windowVisible: Boolean
        get() = ops.windowVisible
        set(value) {
            val shown = value && !ops.windowVisible
            ops.windowVisible = value
            if (shown) ops.sync.refresh()
        }

    /** Downloads go to local (non-roaming) app data, outside the install folder: see [DesktopUpdater.downloadFolder]. */
    val updater = dev.stillday.app.desktop.update.DesktopUpdater(
        dev.stillday.app.desktop.update.WindowsReleaseSource(dev.stillday.app.updates.GitHubTransport()), dev.stillday.app.updates.GitHubTransport(),
        dev.stillday.app.desktop.update.DesktopUpdater.downloadFolder(System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let(::File), root),
        File(root, "updates.json"),
        DesktopBuildConfig.VERSION_CODE.toLong(), scope)

    fun start() {
        drive.start(); reminders.start(); updater.start()
        // Wi-Fi sync is optional: a blocked port or network problem must never stop the planner from opening.
        runCatching { lan.start() }.onFailure { lan.failed(it) }
        // So is Sheets sync: it reports its own problems in Ops.
        runCatching { ops.start() }
    }
    fun stop() { lan.stop(); ops.stop(); scope.cancel() }
}
