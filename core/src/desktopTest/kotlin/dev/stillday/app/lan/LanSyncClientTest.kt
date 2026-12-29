package dev.stillday.app.lan

import dev.stillday.app.backup.*
import dev.stillday.app.data.plannerJson
import dev.stillday.domain.*
import dev.stillday.domain.lan.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.encodeToString
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.random.Random

/** Phone and PC over real loopback sockets, with the real sync engine and merge. */
class LanSyncClientTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val timeout: org.junit.rules.Timeout = org.junit.rules.Timeout.seconds(90)
    private val loopback = InetAddress.getLoopbackAddress()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @After fun close() { scope.cancel() }

    private fun content(backup: Backup) = BackupContent.parse(plannerJson.encodeToString(backup))
    private val start = Backup(exportedAt = "", preferences = Preferences(timezone = "Asia/Dhaka", onboardingComplete = true),
        data = Snapshot(semesters = listOf(Semester("s", "Semester 7", "2026-08-01", "2026-12-31")),
            courses = listOf(Course("c", "s", "Mechanics")), chapters = listOf(Chapter("ch", "c", "Statics")),
            topics = (1..3).map { Topic("t$it", "ch", "Topic $it", position = it) }))

    private class Store(start: BackupContent) : BackupLocalStore {
        @Volatile var content = start
        val revisions = MutableStateFlow(start.hash)
        @Synchronized fun edit(transform: (Backup) -> Backup) {
            content = BackupContent.parse(plannerJson.encodeToString(transform(content.backup))); revisions.value = content.hash
        }
        override suspend fun read() = content
        override suspend fun replace(content: BackupContent, expectedHash: String) = synchronized(this) {
            if (this.content.hash != expectedHash) throw LocalBackupChangedException()
            this.content = content; revisions.value = content.hash
        }
        override suspend fun preserve(local: BackupContent, remote: BackupContent) {}
        val topics get() = content.backup.data.topics
    }
    private class Links : DriveLinkStore {
        @Volatile var link: DriveLink? = null
        override fun read() = link
        override fun save(link: DriveLink?) { this.link = link }
    }
    private class Keys(val paired: MutableMap<String, ByteArray> = mutableMapOf(), var showing: ByteArray? = null) : LanKeys {
        override fun keyFor(deviceId: String) = paired[deviceId] ?: showing
        override fun accepted(deviceId: String, key: ByteArray) { paired[deviceId] = key; showing = null }
    }

    private inner class Pair(phoneStart: Backup = start, pcStart: Backup = start, debounce: Long = 50) {
        val key = LanCrypto.newKey()
        val pc = Store(content(pcStart)); val phone = Store(content(phoneStart))
        val keys = Keys(mutableMapOf("phone" to key))
        var server = LanServer("pc", keys, pc, pc.revisions, scope, bind = loopback)
        var port = server.start()
        val client = LanSyncClient(phone, Links(), FileBackupBases(folder.newFolder()), key, "phone", "pc", "My PC",
            { listOf(InetSocketAddress(loopback, port)) }, scope, debounceMillis = debounce, heartbeatMillis = 2_000)
        fun phoneEdit(transform: (Backup) -> Backup) { phone.edit(transform); client.localChanged() }
        suspend fun converged(timeout: Long = 10_000) = withTimeout(timeout) {
            while (!(phone.content.hash == pc.content.hash && client.state.value.phase == LanSyncPhase.SYNCED)) delay(5)
        }
        fun close() { server.close() }
    }

    private suspend fun eventually(timeout: Long = 10_000, check: () -> Boolean) = withTimeout(timeout) { while (!check()) delay(5) }
    private fun Backup.rename(id: String, title: String, at: Long) = copy(editedAt = at,
        data = data.copy(topics = data.topics.map { if (it.id == id) it.copy(title = title) else it }))
    private fun Backup.add(id: String, at: Long) = copy(editedAt = at, data = data.copy(topics = data.topics + Topic(id, "ch", id, position = 99)))

    @Test fun pairedDevicesConnectAndUnknownOrWrongKeysAreRefused() = runBlocking {
        val keys = Keys(mutableMapOf("phone" to LanCrypto.newKey()))
        val store = Store(content(start))
        val server = LanServer("pc", keys, store, store.revisions, scope, bind = loopback); val port = server.start()
        val address = InetSocketAddress(loopback, port)
        LanConnection.connect(address, keys.paired.getValue("phone"), "phone", "pc").close()
        val wrong = runCatching { LanConnection.connect(address, LanCrypto.newKey(), "phone", "pc") }.exceptionOrNull()
        assertTrue("$wrong", wrong is LanAuthException)
        val unknown = runCatching { LanConnection.connect(address, LanCrypto.newKey(), "stranger", null) }.exceptionOrNull()
        assertTrue("$unknown", unknown is LanAuthException)
        val impostor = runCatching { LanConnection.connect(address, keys.paired.getValue("phone"), "phone", "another-pc") }.exceptionOrNull()
        assertTrue("$impostor", impostor is LanAuthException)
        server.close()
    }

    @Test fun aTypedCodePairsTheFirstDeviceThatProvesItAndOnlyOnce() = runBlocking {
        val code = LanCrypto.newKey()
        val keys = Keys(showing = code)
        val store = Store(content(start))
        val server = LanServer("pc", keys, store, store.revisions, scope, bind = loopback); val port = server.start()
        val address = InetSocketAddress(loopback, port)
        val connection = LanConnection.connect(address, PairingCode.parseTyped(PairingCode(code, "pc", "", 1).typed()), "phone", null)
        assertEquals("pc", connection.peerId); connection.close()
        assertArrayEquals(code, keys.paired["phone"]); assertNull(keys.showing)
        assertTrue(runCatching { LanConnection.connect(address, code, "other-phone", null) }.exceptionOrNull() is LanAuthException)
        server.close()
    }

    @Test fun hubWritesOnlyOverTheRevisionThatWasRead() = runBlocking {
        val store = Store(content(start)); val hub = LanHub(store)
        val read = hub.handle(LanRead(1)) as LanCopy
        assertEquals(LanUnchanged(2, read.revision), hub.handle(LanRead(2, read.revision)))
        val mine = content(start.rename("t1", "Phone", 5))
        store.edit { it.rename("t2", "PC", 6) }
        assertEquals(LanConflict(3, store.content.hash), hub.handle(LanWrite(3, read.revision, mine.text)))
        val merged = content(store.content.backup.rename("t1", "Phone", 7))
        assertEquals(LanWritten(4, merged.hash), hub.handle(LanWrite(4, store.content.hash, merged.text)))
        assertEquals(merged.hash, store.content.hash)
        assertTrue(hub.handle(LanWrite(5, merged.hash, "{not a backup")) is LanError)
    }

    @Test fun firstPairingKeepsTheRecordsOfBothDevices() = runBlocking {
        val pair = Pair(phoneStart = start.add("phone-only", 10), pcStart = start.add("pc-only", 20).rename("t1", "Renamed on PC", 20))
        pair.client.start(); pair.converged()
        val titles = pair.phone.topics.associate { it.id to it.title }
        assertEquals(setOf("t1", "t2", "t3", "phone-only", "pc-only"), titles.keys)
        assertEquals("Renamed on PC", titles["t1"])
        pair.close()
    }

    @Test fun anEditOnEitherDeviceArrivesWellUnderASecond() = runBlocking {
        val pair = Pair(debounce = 300)
        pair.client.start(); pair.converged()
        var started = System.nanoTime()
        pair.pc.edit { it.rename("t1", "From PC", 1) }
        eventually { pair.phone.topics.first().title == "From PC" }
        val fromPc = (System.nanoTime() - started) / 1_000_000
        started = System.nanoTime()
        pair.phoneEdit { it.rename("t2", "From phone", 2) }
        eventually { pair.pc.topics[1].title == "From phone" }
        val fromPhone = (System.nanoTime() - started) / 1_000_000
        assertTrue("PC to phone took $fromPc ms", fromPc < 1_000)
        assertTrue("Phone to PC took $fromPhone ms (300 ms of it waiting for typing to pause)", fromPhone < 1_000)
        pair.close()
    }

    @Test fun thePhoneReconnectsAfterThePcRestarts() = runBlocking {
        val pair = Pair()
        pair.client.start(); pair.converged()
        pair.server.close()
        eventually { pair.client.state.value.phase == LanSyncPhase.CONNECTING }
        pair.phoneEdit { it.add("offline-edit", 3) }
        pair.server = LanServer("pc", pair.keys, pair.pc, pair.pc.revisions, scope, port = pair.port, bind = loopback)
        pair.server.start()
        pair.converged(timeout = 20_000)
        assertTrue(pair.pc.topics.any { it.id == "offline-edit" })
        pair.close()
    }

    @Test fun simultaneousEditsOnBothDevicesConvergeWithoutLosingAny() = runBlocking {
        repeat(12) { seed ->
            val random = Random(seed)
            val pair = Pair(debounce = random.nextLong(0, 60))
            pair.client.start(); pair.converged()
            val added = mutableMapOf("p" to mutableListOf<String>(), "c" to mutableListOf())
            val deleted = mutableSetOf<String>()
            var clock = 100L
            fun edit(side: String, b: Backup): Backup {
                val at = synchronized(this@LanSyncClientTest) { ++clock }
                val mine = added.getValue(side)
                return when (random.nextInt(5)) {
                    0, 1 -> b.add("$side$at", at).also { mine += "$side$at" }
                    2 -> b.rename(b.data.topics.random(random).id, "$side $at", at)
                    3 -> if (mine.isEmpty()) b else mine.random(random).let { id ->
                        deleted += id; b.copy(editedAt = at, data = b.data.copy(topics = b.data.topics.filter { it.id != id }))
                    }
                    else -> b.copy(editedAt = at, preferences = b.preferences.copy(normalMinutes = 60 + (at % 100).toInt()))
                }
            }
            val lock = Any()
            coroutineScope {
                launch { repeat(15) { synchronized(lock) { pair.phone.edit { edit("p", it) } }; pair.client.localChanged(); delay(random.nextLong(0, 40)) } }
                launch { repeat(15) { synchronized(lock) { pair.pc.edit { edit("c", it) } }; delay(random.nextLong(0, 40)) } }
            }
            pair.converged(timeout = 20_000)
            delay(200)
            pair.converged()
            val ids = pair.phone.topics.map { it.id }.toSet()
            val kept = (added.getValue("p") + added.getValue("c")).filter { it !in deleted }
            assertTrue("Seed $seed lost ${kept - ids}", ids.containsAll(kept))
            assertEquals("Seed $seed", ids, pair.pc.topics.map { it.id }.toSet())
            pair.close()
        }
    }
}
