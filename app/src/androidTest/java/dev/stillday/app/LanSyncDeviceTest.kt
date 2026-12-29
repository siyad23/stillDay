package dev.stillday.app

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.stillday.app.data.plannerJson
import dev.stillday.app.lan.LanSyncPhase
import dev.stillday.domain.*
import dev.stillday.domain.lan.PairingCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Same-Wi-Fi sync against a real PC side (desktop LanPhoneHarnessTest). Skipped unless run with
 * `-e lanCode <pairing code>`, so the normal suite is unaffected.
 */
@RunWith(AndroidJUnit4::class)
class LanSyncDeviceTest {
    @Test fun pairsWithThePcAndSyncsBothWays() = runBlocking {
        val code = InstrumentationRegistry.getArguments().getString("lanCode")
        assumeTrue(code != null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as StilldayApplication
        val repository = app.repository
        repository.initialize()
        repository.import(plannerJson.encodeToString(Backup(exportedAt = "", preferences = Preferences(timezone = "Asia/Dhaka",
            onboardingComplete = true, theme = ThemeChoice.AMOLED), data = Snapshot(semesters = listOf(Semester("phone", "Phone semester", "2026-10-01", "2027-02-28"))))))
        app.lanSync.unpair()
        ActivityScenario.launch(MainActivity::class.java).use {
            app.lanSync.pair(PairingCode.parse(code!!))
            suspend fun until(what: String, millis: Long = 30_000, check: () -> Boolean) =
                assertNotNull("Timed out: $what (state ${app.lanSync.state.value})", withTimeoutOrNull(millis) { while (!check()) delay(20) })
            until("PC's planner merged in") { repository.state.value.data.semesters.any { it.title == "PC semester" } }
            until("synced") { app.lanSync.state.value.phase == LanSyncPhase.SYNCED }
            assertTrue("Phone records kept", repository.state.value.data.semesters.any { it.title == "Phone semester" })
            assertEquals("Theme stays per device", ThemeChoice.AMOLED, repository.state.value.preferences.theme)
            repository.change { it.copy(semesters = it.semesters + Semester(title = "From phone", start = "2027-01-05", end = "2027-03-01")) }
            val started = System.currentTimeMillis()
            until("PC's edit pushed to the phone", 60_000) { repository.state.value.data.semesters.any { it.title == "From PC" } }
            println("LAN: PC edit arrived ${System.currentTimeMillis() - started} ms after the phone's edit (includes the PC waiting 1 s)")
            assertNotNull(app.lanSync.pairing?.peerId)
        }
        app.lanSync.unpair()
    }
}
