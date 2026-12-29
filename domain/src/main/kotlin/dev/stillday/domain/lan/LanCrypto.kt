package dev.stillday.domain.lan

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Same-Wi-Fi sync security, independent of the transport.
 *
 * Pairing shares a random 32-byte key (QR code or typed code). Each connection runs a mutual challenge-response
 * keyed by it, then derives one AES-256-GCM key per direction with HKDF from the key and both nonces. Frames carry
 * a counter in the GCM nonce, so a frame that is replayed, reordered, altered or sent with the wrong key is rejected.
 */
object LanCrypto {
    const val KEY_BYTES = 32
    const val NONCE_BYTES = 32
    private val random = SecureRandom()

    fun newKey(): ByteArray = ByteArray(KEY_BYTES).also(random::nextBytes)
    fun newNonce(): ByteArray = ByteArray(NONCE_BYTES).also(random::nextBytes)
    /** Random, unlinkable device id, safe to announce on the network. */
    fun newDeviceId(): String = Base32.encode(ByteArray(10).also(random::nextBytes)).lowercase()

    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        parts.forEach { update(ByteBuffer.allocate(4).putInt(it.size).array()); update(it) }
        doFinal()
    }

    /** RFC 5869 HKDF-SHA256. */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: String, length: Int = 32): ByteArray = hkdf(ikm, salt, info.toByteArray(), length)

    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
        require(length in 1..255 * 32)
        val prk = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(salt, "HmacSHA256")); doFinal(ikm) }
        val out = ByteArray(length); var previous = ByteArray(0); var offset = 0; var counter = 1
        while (offset < length) {
            previous = Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(prk, "HmacSHA256")); update(previous); update(info); update(counter.toByte()); doFinal()
            }
            val n = minOf(previous.size, length - offset); System.arraycopy(previous, 0, out, offset, n); offset += n; counter++
        }
        return out
    }

    fun equal(a: ByteArray, b: ByteArray) = MessageDigest.isEqual(a, b)
}

class LanAuthException(message: String) : Exception(message)

/**
 * One side of the handshake. The connecting device (phone) is the client, the listening device (PC) the server.
 *
 * 1. client → server: clientId, clientNonce
 * 2. server → client: serverId, serverNonce, proof("server")
 * 3. client → server: proof("client")
 */
class LanHandshake private constructor(private val key: ByteArray, private val client: Boolean) {
    data class Hello(val deviceId: String, val nonce: ByteArray)
    data class Challenge(val deviceId: String, val nonce: ByteArray, val proof: ByteArray)

    private lateinit var clientId: String; private lateinit var serverId: String
    private lateinit var clientNonce: ByteArray; private lateinit var serverNonce: ByteArray

    private fun proof(role: String) = LanCrypto.hmac(key, "stillday-lan-v1 $role".toByteArray(),
        clientId.toByteArray(), serverId.toByteArray(), clientNonce, serverNonce)

    private fun ciphers(): LanChannel {
        val salt = clientNonce + serverNonce
        val toServer = LanCrypto.hkdf(key, salt, "stillday-lan-v1 client->server")
        val toClient = LanCrypto.hkdf(key, salt, "stillday-lan-v1 server->client")
        return if (client) LanChannel(toServer, toClient) else LanChannel(toClient, toServer)
    }

    companion object {
        fun client(key: ByteArray, deviceId: String): Pair<LanHandshake, Hello> {
            val h = LanHandshake(key, true); h.clientId = deviceId; h.clientNonce = LanCrypto.newNonce()
            return h to Hello(deviceId, h.clientNonce)
        }
        /** [keyFor] finds the pairing key of the device that says hello; unknown devices are refused. */
        fun server(hello: Hello, deviceId: String, keyFor: (String) -> ByteArray?): Pair<LanHandshake, Challenge> {
            require(hello.nonce.size == LanCrypto.NONCE_BYTES) { "Bad hello" }
            val key = keyFor(hello.deviceId) ?: throw LanAuthException("This device is not paired.")
            val h = LanHandshake(key, false); h.clientId = hello.deviceId; h.serverId = deviceId
            h.clientNonce = hello.nonce; h.serverNonce = LanCrypto.newNonce()
            return h to Challenge(deviceId, h.serverNonce, h.proof("server"))
        }
    }

    /** Client: checks the server knows the key, returns the client's proof and the channel. */
    fun answer(challenge: Challenge, expectedServerId: String?): Pair<ByteArray, LanChannel> {
        check(client)
        if (expectedServerId != null && challenge.deviceId != expectedServerId) throw LanAuthException("A different device answered.")
        serverId = challenge.deviceId; serverNonce = challenge.nonce
        if (serverNonce.size != LanCrypto.NONCE_BYTES || !LanCrypto.equal(challenge.proof, proof("server")))
            throw LanAuthException("The other device has a different pairing key.")
        return proof("client") to ciphers()
    }

    /** Server: checks the client's proof and returns the channel. */
    fun finish(clientProof: ByteArray): LanChannel {
        check(!client)
        if (!LanCrypto.equal(clientProof, proof("client"))) throw LanAuthException("The other device has a different pairing key.")
        return ciphers()
    }
}

/** Encrypts outgoing and decrypts incoming frames for one connection. Not thread-safe per direction. */
class LanChannel(sendKey: ByteArray, receiveKey: ByteArray) {
    private val send = SecretKeySpec(sendKey, "AES"); private val receive = SecretKeySpec(receiveKey, "AES")
    private var sent = 0L; private var received = 0L

    private fun nonce(counter: Long) = ByteBuffer.allocate(12).putInt(0).putLong(counter).array()

    fun seal(plain: ByteArray): ByteArray {
        val counter = sent++
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, send, GCMParameterSpec(128, nonce(counter))) }
        return ByteBuffer.allocate(8 + plain.size + 16).putLong(counter).put(cipher.doFinal(plain)).array()
    }

    fun open(frame: ByteArray): ByteArray {
        if (frame.size < 8 + 16) throw LanAuthException("Damaged message.")
        val counter = ByteBuffer.wrap(frame, 0, 8).long
        if (counter != received) throw LanAuthException("Message replayed or out of order.")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, receive, GCMParameterSpec(128, nonce(counter))) }
        val plain = try { cipher.doFinal(frame, 8, frame.size - 8) } catch (_: AEADBadTagException) { throw LanAuthException("Message altered or wrong key.") }
        received++
        return plain
    }
}

/**
 * What the PC shows as a QR code (or as a typed code) to pair a phone.
 * Format: `stillday-pair:1:<key base32>:<pc device id>:<host>:<port>`. Host and port are hints; discovery can replace them.
 */
data class PairingCode(val key: ByteArray, val deviceId: String, val host: String, val port: Int) {
    fun encode(): String = "stillday-pair:1:${Base32.encode(key)}:$deviceId:$host:$port"
    /**
     * What a person types when the QR code can't be scanned: the key only. The phone then finds the PC on the
     * network, and the PC, while showing the code, accepts the first device that proves it holds this key.
     */
    fun typed(): String = Base32.encode(key).chunked(4).joinToString("-")

    companion object {
        fun parse(text: String): PairingCode {
            val parts = text.trim().split(":")
            require(parts.size == 6 && parts[0] == "stillday-pair" && parts[1] == "1") { "This isn't a Stillday pairing code." }
            val key = Base32.decode(parts[2]); require(key.size == LanCrypto.KEY_BYTES) { "This pairing code is incomplete." }
            val port = parts[5].toIntOrNull()?.takeIf { it in 1..65535 } ?: throw IllegalArgumentException("This pairing code is incomplete.")
            return PairingCode(key, parts[3], parts[4], port)
        }
        fun parseTyped(text: String): ByteArray = Base32.decode(text.replace("-", "").replace(" ", "")).also {
            require(it.size == LanCrypto.KEY_BYTES) { "Check the code: it should be 52 letters and digits." }
        }
    }
}

/** RFC 4648 base32 without padding; easy to read aloud and type (no 0/1/8 ambiguity with O/I/B). */
object Base32 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    fun encode(bytes: ByteArray): String {
        val out = StringBuilder(); var buffer = 0; var bits = 0
        for (b in bytes) { buffer = (buffer shl 8) or (b.toInt() and 255); bits += 8
            while (bits >= 5) { out.append(ALPHABET[(buffer shr (bits - 5)) and 31]); bits -= 5 } }
        if (bits > 0) out.append(ALPHABET[(buffer shl (5 - bits)) and 31])
        return out.toString()
    }
    fun decode(text: String): ByteArray {
        val out = java.io.ByteArrayOutputStream(); var buffer = 0; var bits = 0
        for (c in text.uppercase()) {
            val v = ALPHABET.indexOf(c); require(v >= 0) { "Invalid character '$c' in code." }
            buffer = (buffer shl 5) or v; bits += 5
            if (bits >= 8) { out.write((buffer shr (bits - 8)) and 255); bits -= 8 }
        }
        return out.toByteArray()
    }
}
