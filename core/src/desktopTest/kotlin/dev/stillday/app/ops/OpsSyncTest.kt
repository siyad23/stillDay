package dev.stillday.app.ops

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import dev.stillday.app.data.PlannerRepository
import dev.stillday.app.data.SnapshotStore
import dev.stillday.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.mockwebserver.MockWebServer
import okio.Path.Companion.toPath
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.util.concurrent.TimeUnit

class OpsSyncTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val timeout: Timeout = Timeout(60, TimeUnit.SECONDS)
    private val server = MockWebServer()
    private val sheets = FakeSheets()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val id = "1dq7mhXVKw3PlDykjiN0byTIMHnslnHhtfjG9Sg"

    private class MemoryStore : SnapshotStore {
        var data = Snapshot()
        override suspend fun load() = data
        override suspend fun replace(s: Snapshot) { data = s }
        override suspend fun update(previous: Snapshot, next: Snapshot) { data = next }
    }

    private class FakeTokens(override var account: String? = "student@example.org", val issued: MutableList<String> = mutableListOf("sheets-token")) : OpsTokens {
        val invalidated = mutableListOf<String>()
        override suspend fun token() = issued.first()
        override suspend fun invalidate(token: String) { invalidated += token; if (issued.size > 1) issued.removeAt(0) }
    }

    private inner class Device(name: String, val tokens: FakeTokens = FakeTokens(), interval: () -> Long? = { null }) {
        val repository = PlannerRepository(MemoryStore(), PreferenceDataStoreFactory.createWithPath(scope = scope,
            produceFile = { folder.root.resolve("$name.preferences_pb").absolutePath.toPath() }), folder.root.resolve("$name-journal.json"))
        val sync = OpsSync(repository, tokens, SheetsApi(tokens, baseUrl = server.url("/").toString()), OpsBaseStore(folder.root.resolve("$name-base")),
            scope, interval, debounceMillis = 100)
        val data get() = repository.state.value.data
        fun row(title: String) = data.opsRows.single { it.cells.values.contains(title) }
        fun edit(title: String, header: String, value: String) = runBlocking { repository.change { OpsEdits.setCells(it, row(title).id, mapOf(header to value)) } }
    }

    private val headers = listOf("Date Found", "Position Title", "University", "Application Deadline", "Application Status", "Notes")
    private lateinit var tracker: FakeSheets.Tab

    @Before fun setUp() {
        server.dispatcher = sheets
        server.start()
        sheets.spreadsheet(id, "Global PhD Opportunity Tracker 2027+") {
            tracker = with(sheets) { tab(0, "Opportunities", headers,
                listOf("2026-12-10", "PhD in CFD", "UCL", "08-Jan-2027", "Not Applied", "Email supervisor"),
                listOf("2026-12-11", "PhD in Robotics", "TUM", "25-Jan-2027", "Not Applied"),
                listOf("2026-12-12", "PhD in Aeroacoustics", "Southampton", "11-Mar-2027", "Not Applied")) }
            tracker.choices["Application Status"] = listOf("Not Applied", "Contacted Supervisor", "Preparing Application", "Applied", "Interview", "Accepted", "Rejected")
            tracker.dateFormats["Application Deadline"] = "dd-MMM-yyyy"
            with(sheets) { tab(1, "Dashboard", listOf("Summary"), listOf("3 opportunities"), frozen = 0) }
        }
    }

    @After fun tearDown() { scope.cancel(); server.shutdown() }

    @Test fun linkingImportsTheTableTabsAndGivesEveryRowAnId() = runBlocking<Unit> {
        val phone = Device("phone")
        assertEquals("Global PhD Opportunity Tracker 2027+", phone.sync.link("https://docs.google.com/spreadsheets/d/$id/edit?usp=sharing"))
        assertEquals(listOf(id), phone.repository.state.value.preferences.opsSpreadsheets)
        val table = phone.data.opsTables.single()
        assertEquals("Opportunities", table.title)
        assertEquals(headers, table.headers)
        assertEquals(listOf("Not Applied", "Contacted Supervisor", "Preparing Application", "Applied", "Interview", "Accepted", "Rejected"),
            table.choices["Application Status"])
        assertEquals(3, phone.data.opsRows.size)
        assertEquals(OpsSheetSync.ID_HEADER, tracker.grid[0][6])
        assertEquals(phone.row("UCL").id, tracker.cell(1, OpsSheetSync.ID_HEADER))
        assertEquals(listOf(listOf("Summary"), listOf("3 opportunities")), sheets.spreadsheets[id]!!.tabs[1].grid)
        assertEquals(OpsSyncPhase.SYNCED, phone.sync.state.value.phase)
    }

    @Test fun editsTravelBothWaysAndDatesSettleInTheSheetsFormat() = runBlocking<Unit> {
        val phone = Device("phone")
        phone.sync.link(id)
        phone.edit("UCL", "Application Status", "Applied")
        phone.edit("TUM", "Application Deadline", "2027-01-30")
        tracker.grid[3][5] = "Funding confirmed"
        phone.sync.sync(id)
        assertEquals("Applied", tracker.cell(1, "Application Status"))
        assertEquals("30-Jan-2027", tracker.cell(2, "Application Deadline"))
        assertEquals("Funding confirmed", phone.row("Southampton")["Notes"])
        // The sheet shows the date its own way; the app takes that on the next sync and nothing more is written.
        val writes = sheets.calls.count { it.endsWith("values:batchUpdate") }
        phone.sync.sync(id)
        assertEquals("30-Jan-2027", phone.row("TUM")["Application Deadline"])
        phone.sync.sync(id)
        assertEquals(writes, sheets.calls.count { it.endsWith("values:batchUpdate") })
    }

    @Test fun rowsAddedAndDeletedOnEitherSideFollow() = runBlocking<Unit> {
        val phone = Device("phone")
        phone.sync.link(id)
        val table = phone.data.opsTables.single().id
        phone.repository.change { OpsEdits.addRow(it, table, mapOf("Position Title" to "PhD in Turbomachinery", "University" to "Cranfield")) }
        phone.repository.change { OpsEdits.deleteRow(it, phone.row("TUM").id) }
        tracker.grid += mutableListOf("2026-12-20", "PhD in Urban Flows", "Southampton")
        phone.sync.sync(id)
        val titles = tracker.grid.drop(1).map { it[1] }
        assertEquals(listOf("PhD in CFD", "PhD in Aeroacoustics", "PhD in Urban Flows", "PhD in Turbomachinery"), titles)
        assertEquals(titles, phone.data.opsRows.map { it["Position Title"] })
        assertTrue(phone.data.opsRows.none { it.unsynced })
    }

    @Test fun anEditMadeWhileSyncingIsKeptAndSyncedToo() = runBlocking<Unit> {
        val phone = Device("phone")
        phone.sync.link(id)
        phone.edit("UCL", "Application Status", "Applied")
        // Just before the sheet is written, the user edits another row in the app.
        sheets.beforeWrite = { phone.edit("TUM", "Notes", "Ask about funding") }
        phone.sync.sync(id)
        assertEquals("Ask about funding", phone.row("TUM")["Notes"])
        assertEquals("Ask about funding", tracker.cell(2, "Notes"))
        assertEquals("Applied", tracker.cell(1, "Application Status"))
    }

    @Test fun twoDevicesMeetThroughTheSheet() = runBlocking<Unit> {
        val phone = Device("phone"); val pc = Device("pc")
        phone.sync.link(id)
        pc.repository.preferences { it.copy(opsSpreadsheets = listOf(id)) }
        pc.sync.sync(id)
        assertEquals(phone.data.opsRows.map { it.id }.toSet(), pc.data.opsRows.map { it.id }.toSet())
        phone.edit("UCL", "Application Status", "Interview")
        pc.edit("Southampton", "Notes", "Contacted the department")
        phone.sync.sync(id); pc.sync.sync(id); phone.sync.sync(id)
        assertEquals("Interview", pc.row("UCL")["Application Status"])
        assertEquals("Contacted the department", phone.row("Southampton")["Notes"])
        assertEquals(3, tracker.grid.size - 1)
    }

    @Test fun aSheetThatLostMostRowsPausesUntilTheUserChooses() = runBlocking<Unit> {
        repeat(9) { tracker.grid += mutableListOf("2026-12-2$it", "PhD $it", "University $it") }
        val phone = Device("phone")
        phone.sync.link(id)
        tracker.grid.subList(1, 10).clear()
        phone.sync.sync(id)
        val state = phone.sync.state.value
        assertEquals(OpsSyncPhase.PAUSED, state.phase)
        assertEquals(OpsHoldReason.SHEET_ROWS_REMOVED, state.holds[id]?.reason)
        assertEquals(12, phone.data.opsRows.size)
        phone.sync.resolve(id, OpsHoldChoice.RESTORE_SHEET)
        assertEquals(12, tracker.grid.drop(1).count { it.isNotEmpty() })
        assertEquals(OpsSyncPhase.SYNCED, phone.sync.state.value.phase)
    }

    @Test fun formulaColumnsAreReadOnly() = runBlocking<Unit> {
        tracker.grid[0] += "Days Left"
        tracker.grid.drop(1).forEachIndexed { i, row -> row += "${10 + i}"; tracker.formulas[(i + 1) to 6] = "=D${i + 2}-TODAY()" }
        val phone = Device("phone")
        phone.sync.link(id)
        assertEquals(listOf("Days Left"), phone.data.opsTables.single().readOnly)
        assertEquals("Stillday ID", tracker.grid[0][7])
        assertThrows(IllegalArgumentException::class.java) { phone.edit("UCL", "Days Left", "1") }
    }

    @Test fun refusedAndExpiredAccessIsReportedWithoutLosingAnything() = runBlocking<Unit> {
        val tokens = FakeTokens(issued = mutableListOf("stale", "sheets-token"))
        val phone = Device("phone", tokens)
        phone.sync.link(id)
        assertEquals(listOf("stale"), tokens.invalidated)
        assertEquals(3, phone.data.opsRows.size)

        sheets.forbidden = true
        phone.edit("UCL", "Application Status", "Applied")
        phone.sync.sync(id)
        assertEquals(OpsSyncPhase.ERROR, phone.sync.state.value.phase)
        assertTrue(phone.sync.state.value.message!!, "student@example.org" in phone.sync.state.value.message!!)
        assertEquals("Applied", phone.row("UCL")["Application Status"])

        sheets.forbidden = false; sheets.busy = true
        phone.sync.sync(id)
        assertTrue("busy" in phone.sync.state.value.message!!)
        sheets.busy = false
        phone.sync.sync(id)
        assertEquals("Applied", tracker.cell(1, "Application Status"))
        assertEquals(OpsSyncPhase.SYNCED, phone.sync.state.value.phase)
    }

    @Test fun linkingASheetWithoutATableTabExplainsHow() = runBlocking<Unit> {
        sheets.spreadsheet("1aWVOkT41R5KPb3rhESWdpJd8wC2vkBs5J72H", "Notes") { with(sheets) { tab(0, "Sheet1", listOf("a"), frozen = 0) } }
        val phone = Device("phone")
        val error = runCatching { phone.sync.link("1aWVOkT41R5KPb3rhESWdpJd8wC2vkBs5J72H") }.exceptionOrNull()
        assertTrue(error?.message.orEmpty(), "Freeze row 1" in error?.message.orEmpty())
        assertEquals(emptyList<String>(), phone.repository.state.value.preferences.opsSpreadsheets)
    }

    @Test fun runningSyncPicksUpEditsFromBothSidesWithinSeconds() = runBlocking<Unit> {
        val phone = Device("phone", interval = { 200 })
        phone.repository.initialize()
        phone.sync.link(id)
        phone.sync.start()
        phone.edit("UCL", "Application Status", "Contacted Supervisor")
        withTimeout(5_000) { while (tracker.cell(1, "Application Status") != "Contacted Supervisor") delay(50) }
        synchronized(sheets) { tracker.grid[2][4] = "Applied" }
        withTimeout(5_000) { phone.repository.state.first { s -> s.data.opsRows.any { it["Application Status"] == "Applied" } } }
        phone.sync.stop()
    }
}
