package dev.stillday.app.lan

import dev.stillday.domain.lan.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.*
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Base64

/** Version of the same-Wi-Fi protocol; devices with different versions refuse each other with a clear message. */
const val LAN_PROTOCOL = 1
/** The mDNS service type the PC announces. */
const val LAN_SERVICE_TYPE = "_stillday._tcp"

/** Length-prefixed frames over a TCP socket. Closing it unblocks a pending [receive]. */
class LanPipe(private val socket: Socket) : Closeable {
    private val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
    private val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
    private val writing = Mutex()

    init { socket.tcpNoDelay = true }

    suspend fun send(bytes: ByteArray) = writing.withLock {
        withContext(Dispatchers.IO) { output.writeInt(bytes.size); output.write(bytes); output.flush() }
    }

    suspend fun receive(maxBytes: Int = MAX_FRAME): ByteArray = withContext(Dispatchers.IO) {
        val size = input.readInt()
        if (size < 0 || size > maxBytes) throw IOException("The other device sent a message that is too large.")
        ByteArray(size).also(input::readFully)
    }

    override fun close() = runCatching { socket.close() }.let { }

    companion object {
        /** A sealed, gzip-compressed message: the plain-text cap plus encryption overhead. */
        const val MAX_FRAME = LanFrames.MAX_PLAIN + 1024
        /** Handshake messages are tiny; an unauthenticated device can't make us allocate more. */
        const val MAX_HANDSHAKE = 4096
    }
}

@Serializable internal sealed interface HandshakeFrame
@Serializable internal data class HelloFrame(val protocol: Int, val deviceId: String, val nonce: String) : HandshakeFrame
@Serializable internal data class ChallengeFrame(val protocol: Int, val deviceId: String, val nonce: String, val proof: String) : HandshakeFrame
@Serializable internal data class ProofFrame(val proof: String) : HandshakeFrame
@Serializable internal data object AcceptedFrame : HandshakeFrame
@Serializable internal data class RefusedFrame(val reason: String) : HandshakeFrame

internal object HandshakeCodec {
    private val json = Json { ignoreUnknownKeys = true; classDiscriminator = "type" }
    fun encode(frame: HandshakeFrame) = json.encodeToString(HandshakeFrame.serializer(), frame).toByteArray(Charsets.UTF_8)
    fun decode(bytes: ByteArray): HandshakeFrame = try {
        json.decodeFromString(HandshakeFrame.serializer(), bytes.toString(Charsets.UTF_8))
    } catch (error: Exception) { throw IOException("The other device isn't running a compatible version of Stillday.") }
    fun bytes(text: String): ByteArray = Base64.getDecoder().decode(text)
    fun text(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
}

/** An authenticated, encrypted connection to the other device. */
class LanConnection internal constructor(private val pipe: LanPipe, private val channel: LanChannel, val peerId: String) : Closeable {
    private val sending = Mutex()
    // Sealing assigns the frame counter, so it must happen in the same order as sending.
    suspend fun send(message: LanMessage) = sending.withLock { pipe.send(channel.seal(LanFrames.encode(message))) }
    suspend fun receive(): LanMessage = LanFrames.decode(channel.open(pipe.receive()))
    override fun close() = pipe.close()

    companion object {
        /**
         * Connects to a PC and proves both sides hold [key]. [expectedPeerId] is the PC's id from the QR code, or null
         * after typing a code, when the PC's id is learned here.
         */
        suspend fun connect(address: InetSocketAddress, key: ByteArray, deviceId: String, expectedPeerId: String?,
            timeoutMillis: Int = 5_000): LanConnection {
            val socket = Socket()
            try {
                // A read timeout, not withTimeout: blocking socket reads can't be cancelled, only timed out.
                withContext(Dispatchers.IO) { socket.connect(address, timeoutMillis); socket.soTimeout = timeoutMillis }
                val pipe = LanPipe(socket)
                return run {
                    val (handshake, hello) = LanHandshake.client(key, deviceId)
                    pipe.send(HandshakeCodec.encode(HelloFrame(LAN_PROTOCOL, hello.deviceId, HandshakeCodec.text(hello.nonce))))
                    val challenge = when (val frame = HandshakeCodec.decode(pipe.receive(LanPipe.MAX_HANDSHAKE))) {
                        is ChallengeFrame -> frame
                        is RefusedFrame -> throw LanAuthException(frame.reason)
                        else -> throw IOException("Unexpected answer from the other device.")
                    }
                    if (challenge.protocol != LAN_PROTOCOL) throw LanAuthException(versionMessage(challenge.protocol))
                    val (proof, channel) = handshake.answer(LanHandshake.Challenge(challenge.deviceId,
                        HandshakeCodec.bytes(challenge.nonce), HandshakeCodec.bytes(challenge.proof)), expectedPeerId)
                    pipe.send(HandshakeCodec.encode(ProofFrame(HandshakeCodec.text(proof))))
                    when (val frame = HandshakeCodec.decode(pipe.receive(LanPipe.MAX_HANDSHAKE))) {
                        AcceptedFrame -> { socket.soTimeout = 0; LanConnection(pipe, channel, challenge.deviceId) }
                        is RefusedFrame -> throw LanAuthException(frame.reason)
                        else -> throw IOException("Unexpected answer from the other device.")
                    }
                }
            } catch (error: Throwable) { runCatching { socket.close() }; throw error }
        }

        /** The listening side of [connect]. [keys] decides which devices may connect. */
        internal suspend fun accept(socket: Socket, deviceId: String, keys: LanKeys, timeoutMillis: Int = 10_000): LanConnection {
            socket.soTimeout = timeoutMillis
            val pipe = LanPipe(socket)
            try {
                return run {
                    val hello = HandshakeCodec.decode(pipe.receive(LanPipe.MAX_HANDSHAKE)) as? HelloFrame
                        ?: throw IOException("Unexpected message from the other device.")
                    suspend fun refuse(reason: String): Nothing {
                        pipe.send(HandshakeCodec.encode(RefusedFrame(reason))); throw LanAuthException(reason)
                    }
                    if (hello.protocol != LAN_PROTOCOL) refuse(versionMessage(hello.protocol))
                    var key: ByteArray? = null
                    val (handshake, challenge) = try {
                        LanHandshake.server(LanHandshake.Hello(hello.deviceId, HandshakeCodec.bytes(hello.nonce)), deviceId) { id ->
                            keys.keyFor(id).also { key = it }
                        }
                    } catch (error: LanAuthException) { refuse(error.message ?: "Not paired.") }
                    catch (error: IllegalArgumentException) { refuse("Unexpected message from the other device.") }
                    pipe.send(HandshakeCodec.encode(ChallengeFrame(LAN_PROTOCOL, challenge.deviceId,
                        HandshakeCodec.text(challenge.nonce), HandshakeCodec.text(challenge.proof))))
                    val proof = HandshakeCodec.decode(pipe.receive(LanPipe.MAX_HANDSHAKE)) as? ProofFrame
                        ?: throw IOException("Unexpected message from the other device.")
                    val channel = try { handshake.finish(HandshakeCodec.bytes(proof.proof)) }
                        catch (error: LanAuthException) { refuse(error.message ?: "Wrong pairing key.") }
                    keys.accepted(hello.deviceId, key!!)
                    pipe.send(HandshakeCodec.encode(AcceptedFrame))
                    socket.soTimeout = 0
                    LanConnection(pipe, channel, hello.deviceId)
                }
            } catch (error: Throwable) { pipe.close(); throw error }
        }

        private fun versionMessage(other: Int) = if (other > LAN_PROTOCOL) "Update Stillday on this device to sync with the other one."
            else "Update Stillday on the other device to sync with this one."
    }
}

/** Pairing keys known to the PC. */
interface LanKeys {
    /** The key paired with [deviceId], or, while a pairing code is shown, that code's key for an unknown device. */
    fun keyFor(deviceId: String): ByteArray?
    /** [deviceId] proved it holds [key]; a device paired by a shown code is saved here. */
    fun accepted(deviceId: String, key: ByteArray) {}
}

/** The request id a response repeats, or null for a push. */
val LanMessage.requestId: Long? get() = when (this) {
    is LanRead -> id; is LanWrite -> id; is LanCopy -> id; is LanUnchanged -> id
    is LanWritten -> id; is LanConflict -> id; is LanError -> id; is LanChanged -> null
}
