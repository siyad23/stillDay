package dev.stillday.app.desktop.lan

import dev.stillday.app.desktop.DesktopStorage
import dev.stillday.app.desktop.drive.DesktopBackupStore
import dev.stillday.app.desktop.drive.SecretCipher
import dev.stillday.domain.Semester
import dev.stillday.domain.lan.PairingCode
import kotlinx.coroutines.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/**
 * Manual device check, skipped unless STILLDAY_LAN_HARNESS names a folder: plays the PC for a phone or emulator running
 * LanSyncDeviceTest. Writes the pairing code (address 10.0.2.2, the emulator's name for this PC) to `code.txt`, waits
 * for the phone's edit, then makes an edit of its own and reports in `result.txt`.
 */
class LanPhoneHarnessTest {
    @Test fun playThePcForAPhone() = runBlocking {
        val dir = System.getenv("STILLDAY_LAN_HARNESS")?.let(::File)
        assumeTrue(dir != null)
        dir!!.mkdirs()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val log = File(dir, "result.txt").apply { writeText("") }
        fun note(text: String) { log.appendText("${System.currentTimeMillis()} $text\n") }
        val storage = DesktopStorage(File(dir, "pc").apply { deleteRecursively() })
        val repository = storage.repository(scope = scope)
        repository.initialize()
        repository.setup("PC semester", LocalDate.of(2026, 8, 1), LocalDate.of(2026, 12, 20))
        val plain = object : SecretCipher { override fun seal(plain: ByteArray) = plain; override fun open(sealed: ByteArray) = sealed }
        val lan = DesktopLanSync(storage.root, DesktopBackupStore(File(storage.root, "safety"), repository), repository, scope, plain, announce = false)
        lan.start()
        val code = lan.startPairing()
        File(dir, "code.txt").writeText(PairingCode(code.key, code.deviceId, "10.0.2.2", lan.state.value.port).encode())
        note("listening on ${lan.state.value.port}")
        val phoneEdit = withTimeoutOrNull(240_000) { while (repository.state.value.data.semesters.none { it.title == "From phone" }) delay(20) }
        if (phoneEdit == null) { note("FAIL no edit from phone"); lan.stop(); scope.cancel(); return@runBlocking }
        note("phone edit arrived; paired=${lan.state.value.paired.map { it.deviceId }}")
        delay(1_000)
        note("PC edit made")
        repository.change { it.copy(semesters = it.semesters + Semester(title = "From PC", start = "2027-04-01", end = "2027-06-01")) }
        withTimeoutOrNull(60_000) { while (!File(dir, "stop").exists()) delay(100) }
        note("done")
        lan.stop(); scope.cancel()
    }
}
