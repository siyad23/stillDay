package dev.stillday.app.desktop

import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileLock
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * One Stillday per user. The first instance holds a lock on [lockFile] and listens on a loopback port written to
 * [portFile] together with a random token; a later launch sends that token with a request ("show" or "quit").
 */
class SingleInstance private constructor(private val lock: FileLock, private val server: ServerSocket) {
    fun close() { runCatching { server.close() }; runCatching { lock.release(); lock.channel().close() } }

    companion object {
        const val SHOW = "show"
        const val QUIT = "quit"

        /**
         * Becomes the running instance, calling [onRequest] for each request from a later launch, or returns null after
         * passing [request] (if any) to the instance already running.
         */
        fun acquire(lockFile: File, portFile: File, request: String?, onRequest: (String) -> Unit): SingleInstance? {
            lockFile.parentFile?.mkdirs()
            val channel = RandomAccessFile(lockFile, "rw").channel
            val lock = runCatching { channel.tryLock() }.getOrNull()
            if (lock == null) {
                channel.close()
                if (request != null) send(portFile, request)
                return null
            }
            val token = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            val server = ServerSocket()
            server.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 4)
            portFile.writeText("${server.localPort} $token")
            thread(name = "stillday-instance", isDaemon = true) {
                while (!server.isClosed) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: continue
                    runCatching {
                        socket.use {
                            it.soTimeout = 2000
                            val (command, sent) = it.getInputStream().bufferedReader().readLine().orEmpty().split(" ", limit = 2) + listOf("", "")
                            if (sent == token && command in setOf(SHOW, QUIT)) onRequest(command)
                        }
                    }
                }
            }
            return SingleInstance(lock, server)
        }

        private fun send(portFile: File, request: String) = runCatching {
            val (port, token) = portFile.readText().trim().split(" ", limit = 2)
            Socket(InetAddress.getLoopbackAddress(), port.toInt()).use { socket ->
                socket.getOutputStream().write("$request $token\n".toByteArray())
                socket.getOutputStream().flush()
            }
        }
    }
}
