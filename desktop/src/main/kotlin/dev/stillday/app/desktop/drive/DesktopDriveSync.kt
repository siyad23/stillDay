package dev.stillday.app.desktop.drive

import dev.stillday.app.backup.*
import dev.stillday.app.data.AtomicTextFile
import dev.stillday.app.data.PlannerRepository
import dev.stillday.app.data.plannerJson
import dev.stillday.app.desktop.DesktopStorage
import dev.stillday.domain.Backup
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import java.io.File

/** The Drive connection as a small JSON file, written atomically. */
class FileDriveLinks(file: File) : DriveLinkStore {
    private val file = AtomicTextFile(file)
    @Synchronized override fun read(): DriveLink? =
        runCatching { if (file.exists()) plannerJson.decodeFromString<DriveLink>(file.read()) else null }.getOrNull()
    @Synchronized override fun save(link: DriveLink?) {
        try { if (link == null) file.delete() else file.write(plannerJson.encodeToString(link)) }
        catch (error: Exception) { throw IllegalStateException("Could not save the Drive connection. Your local data is safe.", error) }
    }
}

/** Same as Android's RepositoryBackupStore: sync reads and replaces through the repository and keeps safety copies. */
class DesktopBackupStore(private val folder: File, private val repository: PlannerRepository) : BackupLocalStore {
    override suspend fun read(): BackupContent { repository.initialize(); return BackupContent.parse(repository.export()) }
    override suspend fun replace(content: BackupContent, expectedHash: String) =
        repository.import(content.text, expectedHash, keepDeviceSettings = true)
    override suspend fun preserve(local: BackupContent, remote: BackupContent) = withContext(Dispatchers.IO) {
        folder.mkdirs()
        listOf(local, remote).forEach { content ->
            val file = File(folder, content.hash + ".json")
            if (!file.exists()) AtomicTextFile(file).write(content.text)
            file.setLastModified(System.currentTimeMillis())
        }
        safetyCopies().drop(10).forEach { it.delete() }
    }
    fun safetyCopies(): List<File> = folder.listFiles().orEmpty().filter { it.extension == "json" }.sortedByDescending { it.lastModified() }
}

/**
 * Automatic Google Drive backup on the desktop, with the same link, base and conflict semantics as Android's
 * DriveBackupManager. Instead of WorkManager it syncs about 2 s after a local change and checks Drive every 10 s while the
 * app runs; an unchanged Drive file costs one metadata request.
 */
@OptIn(FlowPreview::class)
class DesktopDriveSync(private val repository: PlannerRepository, storage: DesktopStorage, client: OAuthClient, versionCode: Int,
    private val scope: CoroutineScope, private val pollMillis: Long = 10_000,
    cipher: SecretCipher? = if (Dpapi.available) Dpapi else null,
    apiFactory: (DriveTokens) -> DriveApi = { DriveApi(it, versionCode) },
    private val local: DesktopBackupStore = DesktopBackupStore(storage.safetyCopies, repository)) : DriveSync {
    /** False when this build has no Desktop OAuth client, or the PC cannot protect the sign-in (DPAPI is Windows-only). */
    val configured = client.configured && cipher != null
    private val oauth = GoogleOAuth(client)
    private val tokens = DesktopDriveTokens(oauth, RefreshTokenStore(storage.driveTokens, cipher ?: object : SecretCipher {
        override fun seal(plain: ByteArray) = error("Drive sign-in needs Windows.")
        override fun open(sealed: ByteArray) = error("Drive sign-in needs Windows.")
    }))
    val api = apiFactory(tokens)
    private val links: DriveLinkStore = FileDriveLinks(storage.driveLink)
    private val engine = BackupSyncEngine(local, api, links, FileBackupBases(storage.driveBase))
    private val running = Mutex()
    private val trigger = Channel<Unit>(Channel.CONFLATED)
    private var started = false
    private val mutable = MutableStateFlow(DriveBackupState(link = links.read(), phase = if (links.read() == null)
        BackupSyncPhase.DISCONNECTED else BackupSyncPhase.PENDING))
    override val state = mutable.asStateFlow()

    fun start() {
        if (started) return
        started = true
        scope.launch {
            try {
                repository.initialize()
                repository.state.filter { it.ready && links.read() != null }.map { app -> runCatching {
                    BackupContent.parse(plannerJson.encodeToString(Backup(exportedAt = "", preferences = app.preferences, data = app.data))).hash
                } }.distinctUntilChanged().debounce(2000).collect { content ->
                    if (links.read() == null) return@collect
                    if (content.isFailure) {
                        mutable.value = mutable.value.copy(phase = BackupSyncPhase.ERROR, message = content.exceptionOrNull()?.message)
                        return@collect
                    }
                    if (content.getOrNull() == links.read()?.baseHash) return@collect
                    if (mutable.value.phase !in listOf(BackupSyncPhase.CONFLICT, BackupSyncPhase.AUTH_REQUIRED))
                        mutable.value = mutable.value.copy(phase = BackupSyncPhase.PENDING, message = "Changes saved on this device. Waiting to sync.")
                    trigger.trySend(Unit)
                }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                mutable.value = mutable.value.copy(phase = BackupSyncPhase.ERROR,
                    message = error.message ?: "Automatic backup could not start. Your local records are unchanged.")
            }
        }
        scope.launch {
            var failures = 0
            while (isActive) {
                // Offline or failing: back off up to 5 minutes. A local edit or Sync now still syncs at once.
                val wait = (pollMillis shl failures.coerceAtMost(5)).coerceAtMost(300_000)
                val requested = withTimeoutOrNull(wait) { trigger.receive() } != null
                if (links.read() == null) { failures = 0; continue }
                // Waiting for the user (consent or a choice): only their action or an edit triggers another attempt.
                if (!requested && mutable.value.phase in listOf(BackupSyncPhase.AUTH_REQUIRED, BackupSyncPhase.CONFLICT)) continue
                failures = if (syncNow(wait = true, quiet = !requested)) 0 else failures + 1
            }
        }
    }

    override fun onForeground() { if (links.read() != null) trigger.trySend(Unit) }

    /**
     * Returns false when the attempt failed and should be retried later. With [quiet] (the periodic check) the status
     * only changes when something actually happened, so the Settings card does not flicker every 10 s.
     */
    suspend fun syncNow(wait: Boolean = false, quiet: Boolean = false): Boolean {
        if (wait) running.lock() else if (!running.tryLock()) return true
        try {
            repository.initialize()
            if (links.read() == null) { publish(BackupSyncResult(BackupSyncPhase.DISCONNECTED)); return true }
            if (!quiet) mutable.value = mutable.value.copy(phase = BackupSyncPhase.SYNCING, message = "Checking Google Drive.")
            val result = engine.sync()
            if (!(quiet && result.phase == BackupSyncPhase.SYNCED && !result.merged && mutable.value.phase == BackupSyncPhase.SYNCED))
                publish(result)
            else mutable.value = mutable.value.copy(link = links.read())
            return result.phase != BackupSyncPhase.PENDING
        } catch (error: CancellationException) {
            if (links.read() != null) mutable.value = mutable.value.copy(phase = BackupSyncPhase.PENDING, message = "Sync was interrupted. It will be checked again.")
            throw error
        } catch (error: DriveAuthException) {
            mutable.value = mutable.value.copy(phase = BackupSyncPhase.AUTH_REQUIRED, message = error.message)
            return true
        } catch (error: Exception) {
            val unsynced = runCatching { local.read().hash != links.read()?.baseHash }.getOrDefault(true)
            if (!quiet || unsynced || mutable.value.phase == BackupSyncPhase.SYNCING) mutable.value = mutable.value.copy(phase = BackupSyncPhase.PENDING,
                message = error.message?.take(300) ?: "Offline. Changes are saved here and will sync when connected.")
            return false
        } finally { running.unlock() }
    }

    /** Opens the browser for Google sign-in and returns the account that granted access. */
    suspend fun signIn(loginHint: String? = null): String {
        check(configured) { "Google Drive is not set up in this build of Stillday." }
        val grant = oauth.signIn(loginHint)
        tokens.remember(grant)
        return grant.account
    }

    suspend fun list(account: String) = api.list(account)

    suspend fun create(account: String, name: String) = connectionTask(account) { engine.mutex.withLock {
        mutable.value = mutable.value.copy(phase = BackupSyncPhase.SYNCING, message = "Creating your Drive backup.")
        val content = local.read()
        val file = api.create(account, name.trim().ifBlank { "Stillday backup.json" }, content)
        engine.connect(DriveLink(account, file.id, file.name, content.hash, System.currentTimeMillis(), file.revision), content)
        mutable.value = DriveBackupState(BackupSyncPhase.SYNCED, links.read(), "Drive backup created. Future changes sync automatically.")
        trigger.trySend(Unit)
    } }

    suspend fun preview(account: String, file: DriveFile): Pair<RemoteBackup, String> = engine.mutex.withLock {
        val here = local.read()
        api.read(account, file.id) to here.hash
    }

    suspend fun restore(account: String, file: DriveFile, expectedRevision: String, expectedLocalHash: String) = connectionTask(account) { engine.mutex.withLock {
        mutable.value = mutable.value.copy(phase = BackupSyncPhase.SYNCING, message = "Restoring your Drive backup.")
        val here = local.read()
        val there = api.read(account, file.id)
        require(there.revision == expectedRevision && here.hash == expectedLocalHash) { "A backup changed after the preview. Open it again before restoring." }
        local.preserve(here, there.content)
        local.replace(there.content, here.hash)
        engine.connect(DriveLink(account, file.id, file.name, there.content.hash, System.currentTimeMillis(), there.revision), there.content)
        mutable.value = DriveBackupState(BackupSyncPhase.SYNCED, links.read(), "Drive backup restored. Future changes sync automatically.")
        trigger.trySend(Unit)
    } }

    override suspend fun disconnect() = engine.mutex.withLock {
        val link = links.read()
        engine.disconnect()
        link?.account?.let { runCatching { tokens.forget(it) } }
        mutable.value = DriveBackupState(message = if (link != null) "Disconnected. The backup stays in Google Drive." else null)
    }

    suspend fun resolve(useDrive: Boolean) = connectionTask(links.read()?.account) {
        val conflict = mutable.value.conflict ?: return@connectionTask
        try { publish(engine.resolve(conflict, useDrive)); trigger.trySend(Unit) }
        catch (error: Exception) {
            mutable.value = mutable.value.copy(message = error.message ?: "Could not resolve the conflict. Both copies are safe.")
            throw error
        }
    }

    /** A confirmed restore may remove onboarding from composition. Its commit must outlive that UI. */
    private suspend fun <T> connectionTask(account: String?, task: suspend () -> T): T = scope.async {
        try { task() }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            val reconnect = error is DriveAuthException && account != null && links.read()?.account == account
            mutable.value = mutable.value.copy(phase = if (reconnect) BackupSyncPhase.AUTH_REQUIRED else BackupSyncPhase.ERROR,
                message = error.message ?: "Drive setup could not finish. Your saved copies are retained.")
            throw error
        }
    }.await()

    fun safetyCopies(): List<File> = local.safetyCopies()

    private fun publish(result: BackupSyncResult) {
        mutable.value = DriveBackupState(result.phase, links.read(), when (result.phase) {
            BackupSyncPhase.SYNCED -> when {
                result.overlapping > 0 -> "Merged changes from another device. ${result.overlapping} item${if (result.overlapping == 1) " was" else "s were"} " +
                    "edited on both; the most recent edit was kept, and both versions are in safety copies."
                result.merged -> "Merged changes from another device. All changes backed up."
                else -> "All changes backed up."
            }
            BackupSyncPhase.CONFLICT -> "This device and Drive both changed. Choose which copy to keep; safety copies are saved on this device."
            BackupSyncPhase.PENDING -> "New changes are waiting to sync."
            else -> null
        }, result.conflict)
    }
}
