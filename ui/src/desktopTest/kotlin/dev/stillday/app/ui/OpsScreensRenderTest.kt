package dev.stillday.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.stillday.app.PlannerController
import dev.stillday.app.backup.DriveBackupState
import dev.stillday.app.backup.DriveSync
import dev.stillday.app.data.AppState
import dev.stillday.app.data.PlannerRepository
import dev.stillday.app.data.SnapshotStore
import dev.stillday.app.ops.OpsBaseStore
import dev.stillday.app.ops.OpsSync
import dev.stillday.app.ops.OpsTokens
import dev.stillday.app.ops.SheetsApi
import dev.stillday.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okio.Path.Companion.toPath
import org.jetbrains.skia.EncodedImageFormat
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Draws the Ops screens with tracker-shaped data (synthetic content, the trackers' real column names and date styles)
 * in a light and a dark theme, so a layout that throws or collapses fails here. Set STILLDAY_OPS_SHOTS to a folder to
 * also save each screen as a PNG for review.
 */
class OpsScreensRenderTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun close() { scope.cancel() }

    private class MemoryStore(var data: Snapshot) : SnapshotStore {
        override suspend fun load() = data
        override suspend fun replace(s: Snapshot) { data = s }
        override suspend fun update(previous: Snapshot, next: Snapshot) { data = next }
    }

    private object NoDrive : DriveSync {
        override val state: StateFlow<DriveBackupState> = MutableStateFlow(DriveBackupState())
        override suspend fun disconnect() {}
        override fun onForeground() {}
    }

    private object Platform : PlatformServices {
        override val appVersion = "test"
        @Composable override fun BackHandler(enabled: Boolean, onBack: () -> Unit) {}
        @Composable override fun rememberNotificationPermission(onResult: (Boolean) -> Unit): (() -> Unit)? = null
        @Composable override fun rememberSystemNotificationSettings(): (() -> Unit)? = null
        @Composable override fun rememberPinWidget(): (() -> Unit)? = null
        @Composable override fun rememberCreateDocument(mimeType: String, onResult: (DocumentWriter?) -> Unit): (String) -> Unit = {}
        @Composable override fun rememberOpenDocument(onResult: (DocumentReader?) -> Unit): (Array<String>) -> Unit = {}
        @Composable override fun rememberDateTimePicker(): ((Boolean, String, (String) -> Unit) -> Unit)? = null
        @Composable override fun DriveBackupSection(setup: Boolean) {}
        @Composable override fun UpdateSettings() {}
        @Composable override fun UpdateHost(automatic: Boolean, openUpdates: Boolean) {}
        override val notificationSettings: (@Composable (AppState, () -> Unit) -> Unit)? = null
        override val wakeAlarmControls: (@Composable (Preferences) -> Unit)? = null
        override val travelLocationEffects: (@Composable (Preferences, Int, (LocationCheck) -> Unit, () -> Unit) -> Unit)? = null
        override val travelPlaces: (@Composable (AppState, LocationCheck, () -> Unit, (FormSpec) -> Unit) -> Unit)? = null
    }

    private object Resumed : LifecycleOwner {
        override val lifecycle: Lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }

    private val phd = OpsTable("p:0", "p", 0, "Global PhD Opportunity Tracker 2027+", "Opportunities", listOf("Date Found", "Position Title",
        "University", "Country", "Research Fit", "Funding Type", "Application Deadline", "Start Date", "Official Application URL",
        "Application Status", "Notes"))
    private val jobs = OpsTable("j:0", "j", 0, "Global Engineering Graduate Job Tracker 2027", "Job Database", listOf("Employer", "Role Title",
        "Country", "Opening Date", "Application Deadline", "Vacancy Status", "Fit Rating", "My Application Status"))
    private val watch = OpsTable("j:2", "j", 2, "Global Engineering Graduate Job Tracker 2027", "Future Opportunities", listOf("Employer",
        "Programme / Role Name", "Country / Region", "Expected Opening Date", "Expected Deadline", "Status"), position = 2)
    private val competitions = OpsTable("c:0", "c", 0, "Global Engineering Competitions Tracker 2026–2027", "Master Competition Tracker",
        listOf("Competition Name", "Organizer", "Host Country", "Registration Status", "Registration Opens", "Registration Deadline",
            "Competition Start Date", "Priority"))
    private val log = OpsTable("c:2", "c", 2, "Global Engineering Competitions Tracker 2026–2027", "Daily Discovery Log",
        listOf("Search Date", "Competition Name", "Discovery Type", "What Changed"), position = 2)

    private fun data(): Snapshot {
        var n = 0
        fun row(table: OpsTable, vararg cells: Pair<String, String>) = OpsRow("r${n++}", table.id, mapOf(*cells), n)
        val phdRows = listOf(
            Triple("PhD in Hypersonic Aerothermodynamics", "Imperial College London" to "United Kingdom", "2027-01-03"),
            Triple("Doctoral Researcher, Wind Energy Aerodynamics", "TU Delft" to "Netherlands", "2027-01-08"),
            Triple("PhD Position in Robotic Manipulation", "ETH Zurich" to "Switzerland", "2027-01-15"),
            Triple("PhD in Combustion Modelling", "University of Cambridge" to "United Kingdom", "2027-01-25"),
            Triple("Fully Funded PhD in Turbomachinery", "KTH Royal Institute of Technology" to "Sweden", "2027-02-15"),
            Triple("PhD in Composite Structures", "University of Bristol" to "United Kingdom", "2027-03-11"),
            Triple("PhD Studentship in Spacecraft GNC", "University of Surrey" to "United Kingdom", "Fall 2027"),
            Triple("PhD in Battery Thermal Management", "Chalmers" to "Sweden", "2026-12-20")).mapIndexed { i, (title, place, deadline) ->
            row(phd, "Position Title" to title, "University" to place.first, "Country" to place.second, "Research Fit" to if (i % 3 == 2) "Medium" else "High",
                "Funding Type" to "Fully funded", "Application Deadline" to deadline, "Start Date" to listOf("46631", "Fall 2027", "2027-10-01")[i % 3],
                "Official Application URL" to "https://example.org/phd/$i", "Application Status" to if (i == 1) "Preparing Application" else "Not Applied",
                "Notes" to "Email the supervisor with a CV first.")
        }
        val jobRows = listOf(
            row(jobs, "Employer" to "Example Motorsport", "Role Title" to "Graduate Aerodynamicist", "Country" to "United Kingdom",
                "Opening Date" to "2026-12-08", "Application Deadline" to "2027-01-12", "Vacancy Status" to "Open", "Fit Rating" to "5 - Top Fit"),
            row(jobs, "Employer" to "Example Robotics", "Role Title" to "Mechatronics Engineer", "Country" to "Germany",
                "Opening Date" to "Not stated", "Application Deadline" to "Not stated", "Vacancy Status" to "Open", "Fit Rating" to "4 - Strong Fit"),
            row(jobs, "Employer" to "Example Space", "Role Title" to "Structures Graduate", "Country" to "France",
                "Application Deadline" to "2026-12-20", "Vacancy Status" to "Deadline Passed", "Fit Rating" to "5 - Top Fit"))
        val watchRows = listOf(
            row(watch, "Employer" to "Example Aero", "Programme / Role Name" to "Global Graduate Programme 2028", "Country / Region" to "Europe",
                "Expected Opening Date" to "September 2027", "Expected Deadline" to "Not stated", "Status" to "Upcoming"),
            row(watch, "Employer" to "Example F1 Team", "Programme / Role Name" to "2027 Graduate Programme", "Country / Region" to "United Kingdom",
                "Expected Opening Date" to "Early 2027", "Expected Deadline" to "Not stated", "Status" to "Upcoming"))
        val competitionRows = listOf(
            row(competitions, "Competition Name" to "Student UAS Challenge", "Organizer" to "Example Society", "Host Country" to "United States",
                "Registration Status" to "Closing Soon", "Registration Deadline" to "02-Jan-2027", "Competition Start Date" to "30-Jan-2027", "Priority" to "High"),
            row(competitions, "Competition Name" to "Formula Student Design Event", "Organizer" to "Example Institution", "Host Country" to "United Kingdom",
                "Registration Status" to "Open", "Registration Deadline" to "18-Jan-2027", "Competition Start Date" to "01-Mar-2027", "Priority" to "Medium"),
            row(competitions, "Competition Name" to "Global Robotics Hackathon", "Organizer" to "Example Foundation", "Host Country" to "Online",
                "Registration Status" to "Upcoming", "Competition Start Date" to "16-Jan-2027", "Priority" to "Low"),
            row(competitions, "Competition Name" to "CFD Challenge", "Organizer" to "Example Lab", "Host Country" to "Germany",
                "Registration Status" to "Closed", "Registration Deadline" to "01-Dec-2026", "Priority" to "High"))
        val logRows = listOf(row(log, "Search Date" to "2026-12-28", "Competition Name" to "CFD Challenge", "Discovery Type" to "Update"))
        return Snapshot(opsTables = listOf(phd, jobs, watch, competitions, log), opsRows = phdRows + jobRows + watchRows + competitionRows + logRows)
    }

    private fun controller(): PlannerController {
        val clock = Clock.fixed(Instant.parse("2026-12-29T06:00:00Z"), ZoneOffset.UTC)
        val repository = PlannerRepository(MemoryStore(data()), PreferenceDataStoreFactory.createWithPath(scope = scope,
            produceFile = { folder.root.resolve("settings.preferences_pb").absolutePath.toPath() }), folder.root.resolve("journal.json"), clock)
        runBlocking { repository.initialize() }
        val tokens = object : OpsTokens {
            override val account = "student@example.org"
            override suspend fun token() = "token"
            override suspend fun invalidate(token: String) {}
        }
        val ops = OpsSync(repository, tokens, SheetsApi(tokens, baseUrl = "http://127.0.0.1:9/"), OpsBaseStore(folder.newFolder("base")), scope, { null })
        return PlannerController(repository, NoDrive, scope, ops) {}
    }

    /** Renders [content] at a phone's width, tall enough for the whole page, and returns the PNG bytes. */
    private fun render(theme: ThemeChoice, heightDp: Int = 2200, content: @Composable () -> Unit): ByteArray {
        val density = 2f
        val scene = ImageComposeScene(412 * density.toInt(), (heightDp * density).toInt(), Density(density)) {
            CompositionLocalProvider(LocalPlatformServices provides Platform, LocalLifecycleOwner provides Resumed) {
                StilldayTheme(theme) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } }
            }
        }
        try {
            var image = scene.render(0)
            repeat(3) { image = scene.render((it + 1) * 500_000_000L) }
            return image.encodeToData(EncodedImageFormat.PNG)!!.bytes
        } finally { scene.close() }
    }

    private fun save(name: String, png: ByteArray) {
        assertTrue("$name rendered nothing", png.size > 10_000)
        System.getenv("STILLDAY_OPS_SHOTS")?.takeIf { it.isNotBlank() }?.let { File(it).apply { mkdirs() }.resolve("$name.png").writeBytes(png) }
    }

    @Test fun opsScreensRenderInLightAndDarkThemes() {
        val vm = controller()
        val state = vm.state.value
        assertEquals(18, state.data.opsRows.size)
        val fuzzy = state.data.opsRows.first { it.cells["Application Deadline"] == "Fall 2027" }.id
        for (theme in listOf(ThemeChoice.PAPER, ThemeChoice.CHARCOAL)) {
            val name = theme.name.lowercase()
            save("$name-deadlines", render(theme, 3000) { OpsScreen(vm, state, {}) })
            save("$name-phd", render(theme, 2600) { OpsScreen(vm, state, {}, startFilter = OpsKind.PHD.name) })
            save("$name-competitions", render(theme) { OpsScreen(vm, state, {}, startFilter = OpsKind.COMPETITION.name) })
            save("$name-watch", render(theme, 1400) { OpsScreen(vm, state, {}, startFilter = OpsKind.WATCH.name) })
            save("$name-more", render(theme, 1000) { OpsScreen(vm, state, {}, startFilter = "More") })
            save("$name-entry", render(theme, 2000) { OpsEntryScreen(vm, state, fuzzy) {} })
            save("$name-today", render(theme, 700) { Box(Modifier.padding(18.dp)) { OpsTodayCard(state.data, vm.repository.today()) {} } })
        }
    }
}
