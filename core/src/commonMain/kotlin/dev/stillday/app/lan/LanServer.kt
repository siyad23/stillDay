package dev.stillday.app.lan

import dev.stillday.app.backup.BackupContent
import dev.stillday.app.backup.BackupLocalStore
import dev.stillday.app.backup.LocalBackupChangedException
import dev.stillday.domain.lan.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap

/**
 * Serves this device's copy to a paired phone the way Google Drive serves the backup file: the copy's fingerprint
 * is its revision, and a write only succeeds if nothing changed since the phone read it.
 */
class LanHub(private val local: BackupLocalStore) {
    suspend fun handle(request: LanMessage): LanMessage = when (request) {
        is LanRead -> local.read().let { if (it.hash == request.ifNot) LanUnchanged(request.id, it.hash) else LanCopy(request.id, it.hash, it.text) }
        is LanWrite -> write(request)
        else -> LanError(request.requestId ?: -1, "Unexpected request.")
    }

    private suspend fun write(request: LanWrite): LanMessage {
        val content = try { BackupContent.parse(request.backupJson) }
            catch (error: Exception) { return LanError(request.id, "The copy from the other device is invalid: ${error.message}") }
        val current = local.read()
        if (current.hash != request.expectedRevision) return LanConflict(request.id, current.hash)
        if (content.hash != current.hash) {
            try { local.replace(content, current.hash) }
            catch (_: LocalBackupChangedException) { return LanConflict(request.id, local.read().hash) }
        }
        // The written copy's revision, not a re-read: an edit made just after must still look like a change.
        return LanWritten(request.id, content.hash)
    }
}

/**
 * Listens for paired phones on the local network. Each connection is authenticated, then answered by a [LanHub];
 * every new value of [revisions] (this device's current fingerprint) is pushed so phones sync at once.
 */
class LanServer(private val deviceId: String, private val keys: LanKeys, local: BackupLocalStore, private val revisions: Flow<String>,
    private val scope: CoroutineScope, private val port: Int = 0, private val bind: InetAddress? = null,
    private val onError: (Throwable) -> Unit = {}) : Closeable {
    private val hub = LanHub(local)
    private var server: ServerSocket? = null
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private var job: Job? = null

    /** The port actually listened on (useful with port 0). */
    val boundPort: Int get() = server?.localPort ?: -1
    private val peers = ConcurrentHashMap<String, Socket>()
    /** Ids of devices connected right now. */
    val connected: Set<String> get() = peers.keys.toSet()

    /** Ends [peerId]'s connection, for example after unpairing it. */
    fun disconnect(peerId: String) { peers.remove(peerId)?.let { runCatching { it.close() } } }

    fun start(): Int {
        val socket = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(bind, port)) }
        server = socket
        job = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val client = try { socket.accept() } catch (error: SocketException) { break }
                clients += client
                launch { serve(client) }
            }
        }
        return socket.localPort
    }

    /** Never throws: a failing connection is closed without affecting the server or other connections. */
    private suspend fun serve(socket: Socket) {
        var connection: LanConnection? = null
        try {
            coroutineScope {
                val link = LanConnection.accept(socket, deviceId, keys).also { connection = it }
                peers[link.peerId] = socket
                launch { revisions.distinctUntilChanged().collect { link.send(LanChanged(it)) } }
                while (isActive) {
                    val request = link.receive()
                    link.send(hub.handle(request))
                }
            }
        } catch (error: CancellationException) { throw error }
        catch (error: Throwable) { if (error !is java.io.EOFException && error !is SocketException) onError(error) }
        finally {
            connection?.let { peers.remove(it.peerId, socket) }
            clients -= socket; runCatching { socket.close() }
        }
    }

    override fun close() {
        runCatching { server?.close() }
        clients.forEach { runCatching { it.close() } }
        job?.cancel()
    }
}
