package dev.stillday.app.backup

import dev.stillday.app.data.decodePlannerBackup
import dev.stillday.app.data.plannerJson
import dev.stillday.domain.Backup
import dev.stillday.domain.Validation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.io.IOException
import java.security.MessageDigest

data class BackupContent(val text: String, val hash: String, val backup: Backup) {
    /**
     * An app update can add default fields, which changes [hash] for a file nobody edited. The text as it was
     * written still has the fingerprint the older version saved, so that file is recognised as unchanged.
     */
    fun isSameAs(savedHash: String): Boolean = hash == savedHash ||
        fingerprint(plannerJson.parseToJsonElement(text).jsonObject) == savedHash

    companion object {
        const val MAX_BYTES = 20_000_000
        fun parse(text: String): BackupContent {
            require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Backup exceeds the 20 MB limit." }
            val backup = decodePlannerBackup(text)
            Validation.backup(backup)
            return BackupContent(text, fingerprint(plannerJson.parseToJsonElement(plannerJson.encodeToString(backup)).jsonObject), backup)
        }
        internal fun fingerprint(root: JsonObject): String {
            // Room sorts some tables when reloading. Record order is represented by position/start fields,
            // not insertion order; a restart must not manufacture a local edit or a conflict.
            val sortedData = JsonObject(root.getValue("data").jsonObject.mapValues { (_, value) ->
                if (value is JsonArray) JsonArray(value.sortedBy { it.toString() }) else value
            })
            val content = JsonObject(root + mapOf("exportedAt" to JsonPrimitive(""), "data" to sortedData)).toString()
            return MessageDigest.getInstance("SHA-256").digest(content.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }
}

@Serializable data class DriveLink(val account: String, val fileId: String, val name: String, val baseHash: String,
    val lastSynced: Long = 0,
    /** Serialized under its original name so connections saved by earlier versions still load. */
    @SerialName("remoteEtag") val remoteRevision: String? = null,
    /** Content sent to Drive since [baseHash] whose result is unknown, for example after a lost response. */
    val pendingHashes: List<String> = emptyList())
data class DriveFile(val id: String, val name: String, val modifiedTime: String = "", val revision: String? = null)
data class RemoteBackup(val content: BackupContent, val revision: String)
class DriveConflictException : Exception("The Drive backup changed during sync. Checking again.")
class DriveAuthException(message: String = "Reconnect Google Drive to continue automatic backups.") : Exception(message)
class LocalBackupChangedException : Exception("Your data changed during sync. Checking again.")

interface BackupLocalStore {
    suspend fun read(): BackupContent
    suspend fun replace(content: BackupContent, expectedHash: String)
    suspend fun preserve(local: BackupContent, remote: BackupContent)
}
interface BackupRemoteStore {
    suspend fun unchanged(account: String, fileId: String, revision: String): Boolean = false
    suspend fun read(account: String, fileId: String): RemoteBackup
    suspend fun write(account: String, fileId: String, expectedRevision: String, content: BackupContent): RemoteBackup
}
interface DriveLinkStore {
    fun read(): DriveLink?
    fun save(link: DriveLink?)
}
/** Remembers the last synchronized content so its hash can be recomputed after an app update changes the model. */
interface BackupBaseStore {
    suspend fun read(hash: String): String?
    suspend fun save(content: BackupContent)
    suspend fun clear()
}
/** Optional helper data: if it is missing, damaged or cannot be written, only the saved hash is used. */
class FileBackupBases(private val folder: File) : BackupBaseStore {
    private fun file(hash: String) = File(folder, "$hash.json")
    override suspend fun read(hash: String): String? = withContext(Dispatchers.IO) {
        try { file(hash).takeIf { it.isFile }?.readText(Charsets.UTF_8) } catch (_: IOException) { null }
    }
    override suspend fun save(content: BackupContent): Unit = withContext(Dispatchers.IO) {
        val target = file(content.hash)
        if (target.isFile) return@withContext
        try {
            folder.mkdirs()
            val partial = File(folder, "partial")
            partial.outputStream().use { output ->
                output.write(plannerJson.encodeToString(content.backup).toByteArray(Charsets.UTF_8)); output.fd.sync()
            }
            if (partial.renameTo(target)) folder.listFiles().orEmpty().filter { it != target }.forEach { it.delete() }
        } catch (_: IOException) { /* The saved hash still works on its own. */ }
    }
    override suspend fun clear(): Unit = withContext(Dispatchers.IO) { folder.listFiles().orEmpty().forEach { it.delete() } }
}
enum class BackupSyncPhase { DISCONNECTED, SYNCING, SYNCED, PENDING, CONFLICT, AUTH_REQUIRED, ERROR }
data class BackupConflict(val local: BackupContent, val remote: RemoteBackup)
data class BackupSyncResult(val phase: BackupSyncPhase, val conflict: BackupConflict? = null)

/** Whole-backup reconciliation with a common ancestor, local compare-and-set and a remote revision check. */
class BackupSyncEngine(private val local: BackupLocalStore, private val remote: BackupRemoteStore,
    private val links: DriveLinkStore, private val bases: BackupBaseStore? = null, private val now: () -> Long = System::currentTimeMillis) {
    val mutex = Mutex()

    suspend fun sync(): BackupSyncResult = mutex.withLock { syncLocked() }

    private suspend fun syncLocked(): BackupSyncResult {
        repeat(3) {
            val link = links.read() ?: return BackupSyncResult(BackupSyncPhase.DISCONNECTED)
            val here = local.read()
            try {
                val known = link.remoteRevision
                if (known != null && remote.unchanged(link.account, link.fileId, known)) {
                    val revision = if (here.hash == link.baseHash || here.hash in baseHashes(link)) known else upload(link, known, here)
                    acknowledge(link, here, revision)
                    if (local.read().hash == links.read()?.baseHash) return BackupSyncResult(BackupSyncPhase.SYNCED)
                    return@repeat
                }
                val there = remote.read(link.account, link.fileId)
                val base = baseHashes(link)
                when {
                    here.hash == there.content.hash -> acknowledge(link, here, there.revision)
                    // Drive holds an upload from this device whose response was lost. Everything here is newer than it,
                    // even when a later edit returned to the old base.
                    link.pendingHashes.any { there.content.isSameAs(it) } -> acknowledge(link, here, upload(link, there.revision, here))
                    here.hash in base -> {
                        local.preserve(here, there.content)
                        local.replace(there.content, here.hash)
                        acknowledge(link, there.content, there.revision)
                    }
                    base.any { there.content.isSameAs(it) } -> acknowledge(link, here, upload(link, there.revision, here))
                    else -> {
                        local.preserve(here, there.content)
                        return BackupSyncResult(BackupSyncPhase.CONFLICT, BackupConflict(here, there))
                    }
                }
                if (local.read().hash == links.read()?.baseHash) return BackupSyncResult(BackupSyncPhase.SYNCED)
            } catch (_: DriveConflictException) { /* Read the new remote before making another decision. */ }
            catch (_: LocalBackupChangedException) { /* Never replace data edited during a download. */ }
        }
        return BackupSyncResult(BackupSyncPhase.PENDING)
    }

    suspend fun resolve(conflict: BackupConflict, useDrive: Boolean): BackupSyncResult = mutex.withLock {
        val link = links.read() ?: return@withLock BackupSyncResult(BackupSyncPhase.DISCONNECTED)
        val here = local.read()
        val there = remote.read(link.account, link.fileId)
        if (there.revision != conflict.remote.revision || here.hash != conflict.local.hash) return@withLock syncLocked()
        local.preserve(here, there.content)
        try {
            if (useDrive) {
                local.replace(there.content, here.hash)
                acknowledge(link, there.content, there.revision)
            } else acknowledge(link, here, upload(link, there.revision, here))
        } catch (_: DriveConflictException) { return@withLock syncLocked() }
        catch (_: LocalBackupChangedException) { return@withLock syncLocked() }
        syncLocked()
    }

    /** The caller holds [mutex]. */
    suspend fun connect(link: DriveLink, content: BackupContent) { links.save(link); bases?.save(content) }
    /** The caller holds [mutex]. */
    suspend fun disconnect() { links.save(null); bases?.clear() }

    /** The hash is saved before sending because Drive can store an upload whose response never arrives. */
    private suspend fun upload(link: DriveLink, revision: String, content: BackupContent): String {
        links.save(link.copy(pendingHashes = (link.pendingHashes - content.hash + content.hash).takeLast(8)))
        return remote.write(link.account, link.fileId, revision, content).revision
    }

    private suspend fun acknowledge(link: DriveLink, content: BackupContent, revision: String) = connect(link.copy(baseHash = content.hash,
        lastSynced = now(), remoteRevision = revision.takeIf { it.isNotBlank() }, pendingHashes = emptyList()), content)

    /** The saved hash and, when the stored base is intact, the same content's hash under this version's model. */
    private suspend fun baseHashes(link: DriveLink): Set<String> {
        val text = bases?.read(link.baseHash) ?: return setOf(link.baseHash)
        val current = runCatching {
            require(BackupContent.fingerprint(plannerJson.parseToJsonElement(text).jsonObject) == link.baseHash)
            BackupContent.parse(text).hash
        }.getOrNull()
        if (current == null) bases.clear()
        return setOfNotNull(link.baseHash, current)
    }
}
