package dev.stillday.app.lan

import dev.stillday.app.backup.*
import dev.stillday.app.data.plannerJson
import dev.stillday.domain.Backup
import dev.stillday.domain.Preferences
import dev.stillday.domain.Snapshot
import dev.stillday.domain.lan.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** A connected PC: sends requests, matches responses by id and records the revisions the PC pushes. */
class LanPeer(private val connection: LanConnection, scope: CoroutineScope) {
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<LanMessage>>()
    private val ids = AtomicLong()
    /** The PC's latest revision as pushed by it, or null before the first push. */
    val pushed = MutableStateFlow<String?>(null)
    /** Completes when the connection ends. */
    val closed = CompletableDeferred<Unit>()
    val peerId get() = connection.peerId

    private val reader = scope.launch(Dispatchers.IO) {
        try {
            while (isActive) {
                when (val message = connection.receive()) {
                    is LanChanged -> pushed.value = message.revision
                    else -> message.requestId?.let { pending.remove(it)?.complete(message) }
                }
            }
        } catch (_: Throwable) { }
        finally { close() }
    }

    suspend fun request(timeoutMillis: Long = 30_000, make: (Long) -> LanMessage): LanMessage {
        if (closed.isCompleted) throw IOException("Not connected to the other device.")
        val id = ids.incrementAndGet()
        val answer = CompletableDeferred<LanMessage>().also { pending[id] = it }
        try {
            connection.send(make(id))
            return withTimeoutOrNull(timeoutMillis) { answer.await() } ?: run { close(); throw IOException("The other device stopped answering.") }
        } catch (error: IOException) { close(); throw error }
        finally { pending.remove(id) }
    }

    fun close() {
        connection.close()
        pending.values.forEach { it.completeExceptionally(IOException("The connection to the other device ended.")) }
        closed.complete(Unit)
        reader.cancel()
    }
}

/** The PC as a [BackupRemoteStore], so the phone syncs with it through the same engine it uses for Drive. */
class LanRemoteStore(private val peer: () -> LanPeer?) : BackupRemoteStore {
    /** A copy received while checking [unchanged], handed to the [read] that follows instead of a second download. */
    @Volatile private var fetched: RemoteBackup? = null

    private fun connected() = peer() ?: throw IOException("Not connected to the other device.")

    override suspend fun unchanged(account: String, fileId: String, revision: String): Boolean {
        fetched = null
        val current = connected()
        current.pushed.value?.let { if (it != revision) return false }
        return when (val answer = current.request { LanRead(it, ifNot = revision) }) {
            is LanUnchanged -> true
            is LanCopy -> { fetched = RemoteBackup(BackupContent.parse(answer.backupJson), answer.revision); false }
            else -> throw failure(answer)
        }
    }

    override suspend fun read(account: String, fileId: String): RemoteBackup {
        fetched?.let { fetched = null; return it }
        return when (val answer = connected().request { LanRead(it) }) {
            is LanCopy -> RemoteBackup(BackupContent.parse(answer.backupJson), answer.revision)
            else -> throw failure(answer)
        }
    }

    override suspend fun write(account: String, fileId: String, expectedRevision: String, content: BackupContent): RemoteBackup {
        fetched = null
        return when (val answer = connected().request { LanWrite(it, expectedRevision, content.text) }) {
            is LanWritten -> RemoteBackup(content, answer.revision)
            is LanConflict -> throw DriveConflictException()
            else -> throw failure(answer)
        }
    }

    private fun failure(answer: LanMessage) = IOException((answer as? LanError)?.message ?: "Unexpected answer from the other device.")
}

enum class LanSyncPhase { OFF, CONNECTING, SYNCING, SYNCED, CONFLICT, ERROR }
data class LanSyncState(val phase: LanSyncPhase = LanSyncPhase.OFF, val message: String? = null, val conflict: BackupConflict? = null,
    val lastSynced: Long = 0)

/**
 * Keeps this device in sync with one paired PC while running: connects (retrying with back-off), then syncs when
 * either side changes. The PC pushes its changes; call [localChanged] after every local edit.
 *
 * The common copy for this PC is kept apart from Drive's ([links], [bases]), so each channel merges against the
 * last copy it really shared.
 */
class LanSyncClient(private val local: BackupLocalStore, private val links: DriveLinkStore, private val bases: BackupBaseStore,
    private val key: ByteArray, private val deviceId: String, private val peerId: String?, private val peerName: String,
    private val addresses: suspend () -> List<InetSocketAddress>, private val scope: CoroutineScope,
    private val debounceMillis: Long = 300, private val heartbeatMillis: Long = 30_000, private val now: () -> Long = System::currentTimeMillis,
    private val onPeerId: (String) -> Unit = {}) {
    @Volatile private var peer: LanPeer? = null
    private val engine = BackupSyncEngine(local, LanRemoteStore { peer }, links, bases, now)
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val mutable = MutableStateFlow(LanSyncState())
    val state: StateFlow<LanSyncState> = mutable.asStateFlow()
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch { run() }
    }

    suspend fun stop() {
        job?.cancelAndJoin(); job = null
        peer?.close(); peer = null
        mutable.value = LanSyncState(lastSynced = mutable.value.lastSynced)
    }

    fun localChanged() { changes.trySend(Unit) }

    /** Answers a conflict on first pairing: keep this device's copy, or take the PC's. */
    suspend fun resolve(conflict: BackupConflict, usePc: Boolean) = publish(runCatching { engine.resolve(conflict, usePc) })

    private suspend fun run() = coroutineScope {
        var delayMillis = 1_000L
        while (isActive) {
            mutable.value = mutable.value.copy(phase = LanSyncPhase.CONNECTING, message = null)
            val connection = connect()
            if (connection == null) {
                delay(delayMillis); delayMillis = (delayMillis * 2).coerceAtMost(30_000); continue
            }
            delayMillis = 1_000
            val current = LanPeer(connection, this).also { peer = it }
            try {
                ensureLink(connection.peerId)
                sync()
                // A push that matches what was just synced costs one small "unchanged" round trip.
                val pushes = launch { current.pushed.filterNotNull().collect { sync() } }
                val edits = launch { while (true) { changes.receive(); delay(debounceMillis); sync() } }
                // Notices a PC that left the network without closing the connection.
                val heartbeat = launch { while (true) { delay(heartbeatMillis); sync() } }
                current.closed.await()
                pushes.cancel(); edits.cancel(); heartbeat.cancel()
            } finally { current.close(); peer = null }
        }
    }

    private suspend fun connect(): LanConnection? {
        val found = runCatching { addresses() }.getOrDefault(emptyList())
        var problem: Throwable? = null
        for (address in found) {
            try { return LanConnection.connect(address, key, deviceId, peerId).also { onPeerId(it.peerId) } }
            catch (error: CancellationException) { throw error }
            catch (error: Throwable) { problem = error }
        }
        mutable.value = mutable.value.copy(phase = if (problem is LanAuthException) LanSyncPhase.ERROR else LanSyncPhase.CONNECTING,
            message = problem?.message?.takeIf { problem is LanAuthException } ?: "Looking for $peerName on this Wi-Fi.")
        return null
    }

    /**
     * The first sync with a PC has no common copy. An empty planner stands in for it, so both devices' records are
     * kept and records present on both are merged field by field; nothing is lost on first pairing.
     */
    private suspend fun ensureLink(id: String) = engine.mutex.withLock {
        if (links.read()?.account == id) return@withLock
        val empty = BackupContent.parse(plannerJson.encodeToString(Backup(exportedAt = "", preferences = Preferences(), data = Snapshot())))
        engine.connect(DriveLink(id, "lan", peerName, empty.hash), empty)
    }

    private suspend fun sync() {
        mutable.value = mutable.value.copy(phase = LanSyncPhase.SYNCING)
        publish(runCatching { engine.sync() })
    }

    private fun publish(result: Result<BackupSyncResult>) {
        val outcome = result.getOrElse { error ->
            if (error is CancellationException) throw error
            mutable.value = mutable.value.copy(phase = LanSyncPhase.ERROR, message = error.message); return
        }
        mutable.value = when (outcome.phase) {
            BackupSyncPhase.SYNCED -> LanSyncState(LanSyncPhase.SYNCED, lastSynced = now(),
                message = if (outcome.overlapping > 0) "Merged changes; ${outcome.overlapping} edits overlapped and the latest was kept." else null)
            BackupSyncPhase.CONFLICT -> mutable.value.copy(phase = LanSyncPhase.CONFLICT, conflict = outcome.conflict)
            // Edits kept arriving during sync; the next change or push syncs again.
            BackupSyncPhase.PENDING -> mutable.value.copy(phase = LanSyncPhase.SYNCING).also { changes.trySend(Unit) }
            else -> mutable.value.copy(phase = LanSyncPhase.ERROR, message = "Sync stopped unexpectedly.")
        }
    }
}
