package dev.stillday.app.desktop.lan

import dev.stillday.app.backup.*
import dev.stillday.app.data.plannerJson
import dev.stillday.app.desktop.DesktopStorage
import dev.stillday.app.desktop.drive.DesktopBackupStore
import dev.stillday.app.desktop.drive.SecretCipher
import dev.stillday.app.lan.LanSyncClient
import dev.stillday.app.lan.LanSyncPhase
import dev.stillday.domain.*
import dev.stillday.domain.lan.PairingCode
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.LocalDate

/** The PC's real repository and Wi-Fi sync service, paired with a phone-side client over loopback. */
class DesktopLanSyncTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val timeout: Timeout = Timeout.seconds(60)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @After fun close() { scope.cancel() }

    /** Reversible but not plain text, so the test can check keys are never stored readable. */
    private val cipher = object : SecretCipher {
        override fun seal(plain: ByteArray) = plain.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
        override fun open(sealed: ByteArray) = seal(sealed)
    }

    private class PhoneStore(start: BackupContent) : BackupLocalStore {
        @Volatile var content = start
        @Synchronized fun edit(transform: (Backup) -> Backup) { content = BackupContent.parse(plannerJson.encodeToString(transform(content.backup))) }
        override suspend fun read() = content
        override suspend fun replace(content: BackupContent, expectedHash: String) = synchronized(this) {
            if (this.content.hash != expectedHash) throw LocalBackupChangedException()
            // Like the phone's repository: keep this device's theme.
            this.content = BackupContent.parse(plannerJson.encodeToString(content.backup.copy(
                preferences = SnapshotMerge.keepDeviceSettings(content.backup.preferences, this.content.backup.preferences))))
        }
        override suspend fun preserve(local: BackupContent, remote: BackupContent) {}
    }
    private class Links : DriveLinkStore {
        @Volatile var link: DriveLink? = null
        override fun read() = link
        override fun save(link: DriveLink?) { this.link = link }
    }

    private suspend fun until(what: String, check: suspend () -> Boolean) {
        withTimeoutOrNull(10_000) { while (!check()) delay(10) } ?: fail("Timed out waiting for: $what")
    }

    @Test fun aPhonePairedByTypedCodeSyncsBothWaysAndCanBeUnpaired() = runBlocking {
        val storage = DesktopStorage(folder.newFolder("pc"))
        val repository = storage.repository(scope = scope)
        repository.initialize()
        repository.setup("Semester 7", LocalDate.of(2026, 8, 1), LocalDate.of(2026, 12, 20))
        repository.preferences { it.copy(theme = ThemeChoice.PAPER) }
        val pcStore = DesktopBackupStore(File(storage.root, "safety"), repository)
        val lan = DesktopLanSync(storage.root, pcStore, repository, scope, cipher, preferredPort = 0, announce = false)
        lan.start()
        val port = lan.state.value.port
        assertTrue(port > 0)

        val phone = PhoneStore(BackupContent.parse(plannerJson.encodeToString(Backup(exportedAt = "",
            preferences = Preferences(timezone = "Asia/Dhaka", onboardingComplete = true, theme = ThemeChoice.AMOLED),
            data = Snapshot(semesters = listOf(Semester("phone-term", "Phone term", "2027-01-05", "2027-03-01")))))))
        val code = lan.startPairing()
        val client = LanSyncClient(phone, Links(), FileBackupBases(folder.newFolder("phone-base")), PairingCode.parseTyped(code.typed()),
            "phone", null, "PC", { listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), port)) }, scope, debounceMillis = 50)
        client.start()

        suspend fun pcHash() = pcStore.read().hash
        until("first sync") { client.state.value.phase == LanSyncPhase.SYNCED && phone.content.hash == pcHash() }
        val titles = repository.state.value.data.semesters.map { it.title }.toSet()
        assertEquals(setOf("Semester 7", "Phone term"), titles)
        assertEquals(titles, phone.content.backup.data.semesters.map { it.title }.toSet())
        assertEquals("Each device keeps its own theme", ThemeChoice.PAPER, repository.state.value.preferences.theme)
        assertEquals(ThemeChoice.AMOLED, phone.content.backup.preferences.theme)
        assertEquals(listOf("phone"), lan.state.value.paired.map { it.deviceId })
        assertNull("The code is used up", lan.state.value.pairing)
        val stored = File(storage.root, "lan-pairings.bin").readText()
        assertFalse("Key stored readable", stored.contains(lan.state.value.paired.single().key))

        repository.change { it.copy(semesters = it.semesters + Semester("pc-term", "Added on PC", "2027-04-01", "2027-06-01")) }
        until("PC edit on phone") { phone.content.backup.data.semesters.any { it.id == "pc-term" } }
        phone.edit { b -> b.copy(editedAt = System.currentTimeMillis(), data = b.data.copy(semesters = b.data.semesters.filter { it.id != "pc-term" })) }
        client.localChanged()
        until("phone delete on PC") { repository.state.value.data.semesters.none { it.id == "pc-term" } }
        until("connected listed") { "phone" in lan.state.value.connected }

        lan.unpair("phone")
        until("phone refused after unpairing") { client.state.value.phase == LanSyncPhase.ERROR }
        assertTrue(lan.state.value.paired.isEmpty())
        client.stop(); lan.stop()
    }

    @Test fun theDeviceIdStaysTheSameAcrossRestarts() {
        val root = folder.newFolder()
        val storage = DesktopStorage(root)
        val repository = storage.repository(scope = scope)
        val store = DesktopBackupStore(File(root, "safety"), repository)
        val first = DesktopLanSync(root, store, repository, scope, cipher, announce = false).deviceId
        assertEquals(first, DesktopLanSync(root, store, repository, scope, cipher, announce = false).deviceId)
    }
}
