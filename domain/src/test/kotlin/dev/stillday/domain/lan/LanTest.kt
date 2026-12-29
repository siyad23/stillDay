package dev.stillday.domain.lan

import org.junit.Assert.*
import org.junit.Test

class LanCryptoTest {
    private fun connect(clientKey: ByteArray, serverKey: ByteArray?): Pair<LanChannel, LanChannel> {
        val (client, hello) = LanHandshake.client(clientKey, "phone")
        val (server, challenge) = LanHandshake.server(hello, "pc") { id -> serverKey.takeIf { id == "phone" } }
        val (proof, clientChannel) = client.answer(challenge, "pc")
        return clientChannel to server.finish(proof)
    }

    @Test fun pairedDevicesExchangeMessagesBothWays() {
        val key = LanCrypto.newKey()
        val (phone, pc) = connect(key, key)
        repeat(3) { i -> assertEquals("to pc $i", String(pc.open(phone.seal("to pc $i".toByteArray())))) }
        assertEquals("to phone", String(phone.open(pc.seal("to phone".toByteArray()))))
    }

    @Test fun wrongOrUnknownKeyIsRefused() {
        assertThrows(LanAuthException::class.java) { connect(LanCrypto.newKey(), LanCrypto.newKey()) }
        assertThrows(LanAuthException::class.java) { connect(LanCrypto.newKey(), null) }
    }

    @Test fun serverWithoutTheKeyCannotPassTheClientCheck() {
        val (client, hello) = LanHandshake.client(LanCrypto.newKey(), "phone")
        val (_, challenge) = LanHandshake.server(hello, "pc") { LanCrypto.newKey() }
        assertThrows(LanAuthException::class.java) { client.answer(challenge, "pc") }
    }

    @Test fun alteredReplayedOrReorderedFramesAreRejected() {
        val key = LanCrypto.newKey()
        val (phone, pc) = connect(key, key)
        val first = phone.seal("one".toByteArray()); val second = phone.seal("two".toByteArray())
        assertThrows(LanAuthException::class.java) { pc.open(second) }
        val altered = first.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertThrows(LanAuthException::class.java) { pc.open(altered) }
        assertEquals("one", String(pc.open(first)))
        assertThrows(LanAuthException::class.java) { pc.open(first) }
        assertEquals("two", String(pc.open(second)))
    }

    @Test fun eachConnectionUsesFreshKeys() {
        val key = LanCrypto.newKey()
        val (phone1, _) = connect(key, key); val (_, pc2) = connect(key, key)
        assertThrows(LanAuthException::class.java) { pc2.open(phone1.seal("old session".toByteArray())) }
    }

    @Test fun pairingCodesRoundTrip() {
        val code = PairingCode(LanCrypto.newKey(), LanCrypto.newDeviceId(), "192.168.1.20", 48731)
        assertEquals(code.encode(), PairingCode.parse(code.encode()).encode())
        assertArrayEquals(code.key, PairingCode.parseTyped(code.typed().lowercase()))
        assertEquals(52, code.typed().replace("-", "").length)
        assertThrows(IllegalArgumentException::class.java) { PairingCode.parse("https://example.com") }
        assertThrows(IllegalArgumentException::class.java) { PairingCode.parseTyped("ABCD-EFGH") }
    }

    @Test fun hkdfMatchesRfc5869TestCase1() {
        fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val okm = LanCrypto.hkdf(hex("0b".repeat(22)), hex("000102030405060708090a0b0c"), hex("f0f1f2f3f4f5f6f7f8f9"), 42)
        assertArrayEquals(hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"), okm)
    }
}

class LanFramesTest {
    @Test fun everyMessageSurvivesEncoding() {
        val big = "x".repeat(200_000)
        val messages = listOf(LanRead(1), LanRead(2, "abc"), LanWrite(3, "abc", big), LanCopy(4, "def", big),
            LanUnchanged(5, "def"), LanWritten(6, "ghi"), LanConflict(7, "jkl"), LanError(8, "Invalid copy"), LanChanged("mno"))
        for (m in messages) assertEquals(m, LanFrames.decode(LanFrames.encode(m)))
        assertTrue("compressed", LanFrames.encode(LanCopy(4, "def", big)).size < 10_000)
    }

    @Test fun oversizedMessagesAreRefused() {
        val bytes = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(bytes).use { out -> val chunk = ByteArray(1 shl 20); repeat(LanFrames.MAX_PLAIN / chunk.size + 1) { out.write(chunk) } }
        val huge = bytes.toByteArray()
        assertThrows(IllegalArgumentException::class.java) { LanFrames.decode(huge) }
    }
}
