package dev.stillday.domain

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/** A spreadsheet in memory that applies [SheetEdit]s the way the Sheets API does. */
class FakeSheet(val id: String = "sheet-1", val title: String = "PhD Tracker") {
    class Tab(val sheetId: Int, val title: String, val grid: MutableList<MutableList<String>>, var rowCount: Int = 1000,
        var columnCount: Int = 26, val readOnly: Set<String> = emptySet(), val choices: Map<String, List<String>> = emptyMap())
    val tabs = mutableListOf<Tab>()

    fun tab(sheetId: Int, title: String, headers: List<String>, vararg rows: List<String>, readOnly: Set<String> = emptySet()) =
        Tab(sheetId, title, (listOf(headers) + rows.toList()).map { it.toMutableList() }.toMutableList(), readOnly = readOnly).also { tabs += it }

    fun read() = SheetRead(id, title, tabs.map { t ->
        val rows = t.grid.drop(1).map { r -> r.dropLastWhile { it.isEmpty() } }.dropLastWhile { it.isEmpty() }
        SheetTab(t.sheetId, t.title, t.grid[0].dropLastWhile { it.isEmpty() }, rows, t.rowCount, t.columnCount, t.choices, t.readOnly)
    })

    fun apply(edits: List<SheetEdit>) {
        for (edit in edits) {
            val tab = tabs.first { it.sheetId == edit.sheetId }
            fun set(row: Int, column: Int, value: String) {
                require(column < tab.columnCount) { "column $column outside the grid" }
                require(row < tab.rowCount) { "row $row outside the grid" }
                while (tab.grid.size <= row) tab.grid += mutableListOf<String>()
                val r = tab.grid[row]
                while (r.size <= column) r += ""
                r[column] = value
            }
            when (edit) {
                is SheetEdit.AddIdColumn -> { edit.growTo?.let { tab.columnCount = it }; set(0, edit.column, OpsSheetSync.ID_HEADER) }
                is SheetEdit.SetCells -> edit.cells.forEach { (c, v) -> set(edit.row, c, v) }
                is SheetEdit.AppendRow -> { edit.growTo?.let { tab.rowCount = it }; edit.values.forEach { (c, v) -> set(edit.row, c, v) } }
                is SheetEdit.DeleteRow -> { tab.grid.removeAt(edit.row); tab.rowCount-- }
            }
        }
    }

    fun cell(tab: Int, row: Int, header: String): String {
        val t = tabs.first { it.sheetId == tab }
        return t.grid.getOrNull(row)?.getOrNull(t.grid[0].indexOf(header)).orEmpty()
    }
    fun rowCount(tab: Int) = tabs.first { it.sheetId == tab }.grid.drop(1).count { r -> r.any { it.isNotEmpty() } }
}

/** One device's view: its Ops records and its last agreed copy. [sync] plans, applies to the sheet and stores the result. */
class OpsDevice(var tables: List<OpsTable> = emptyList(), var rows: List<OpsRow> = emptyList(), var base: Map<String, OpsBaseRow> = emptyMap()) {
    private var counter = 0
    fun sync(sheet: FakeSheet, choice: OpsHoldChoice? = null): OpsPlan {
        val plan = OpsSheetSync.plan(sheet.read(), tables, rows, base, choice) { "id-${++counter}-${System.identityHashCode(this)}" }
        if (plan.hold == null) {
            sheet.apply(plan.edits)
            tables = plan.tables; rows = plan.rows; base = plan.base
        }
        return plan
    }
    fun row(title: String) = rows.single { it.cells.values.contains(title) }
    fun edit(id: String, header: String, value: String) {
        rows = rows.map { if (it.id == id) it.copy(cells = (it.cells + (header to value)).filterValues { v -> v.isNotEmpty() }) else it }
    }
}

class OpsSheetSyncTest {
    private val headers = listOf("Position Title", "University", "Application Deadline", "Application Status")

    private fun sheet(vararg rows: List<String>) = FakeSheet().also { it.tab(0, "Opportunities", headers, *rows) }
    private fun synced(sheet: FakeSheet) = OpsDevice().also { it.sync(sheet) }

    /** After a sync the sheet and the app hold the same rows, and syncing again changes nothing. */
    private fun assertConverged(sheet: FakeSheet, device: OpsDevice) {
        val again = OpsSheetSync.plan(sheet.read(), device.tables, device.rows, device.base)
        assertNull(again.hold)
        assertEquals("a second sync should have nothing left to write", emptyList<SheetEdit>(), again.edits)
        assertEquals(device.rows, again.rows)
        val read = sheet.read().tabs.single()
        val idColumn = read.headers.indexOf(OpsSheetSync.ID_HEADER)
        val sheetRows = read.rows.filter { r -> r.any { it.isNotEmpty() } }.associate { r ->
            r[idColumn] to read.headers.withIndex().filter { it.index != idColumn }.mapNotNull { (i, h) -> r.getOrNull(i)?.takeIf { it.isNotEmpty() }?.let { h to it } }.toMap()
        }
        assertEquals(sheetRows, device.rows.associate { it.id to it.cells })
    }

    @Test fun firstSyncAddsTheIdColumnAndImportsEveryRow() {
        val sheet = sheet(listOf("PhD in CFD", "UCL", "2027-01-08", "Not Applied"), listOf("PhD in Robotics", "TUM", "2027-01-25"))
        val device = OpsDevice()
        val plan = device.sync(sheet)
        assertEquals(SheetEdit.AddIdColumn(0, "Opportunities", 4, null), plan.edits.first())
        assertEquals(2, device.rows.size)
        assertEquals(mapOf("Position Title" to "PhD in Robotics", "University" to "TUM", "Application Deadline" to "2027-01-25"), device.rows[1].cells)
        assertEquals(headers, device.tables.single().headers)
        assertEquals(device.rows[0].id, sheet.cell(0, 1, OpsSheetSync.ID_HEADER))
        assertConverged(sheet, device)
    }

    @Test fun anAppEditWritesOnlyThatCell() {
        val sheet = sheet(listOf("PhD in CFD", "UCL", "2027-01-08", "Not Applied"), listOf("PhD in Robotics", "TUM", "2027-01-25"))
        val device = synced(sheet)
        device.edit(device.row("UCL").id, "Application Status", "Applied")
        val plan = device.sync(sheet)
        assertEquals(listOf(SheetEdit.SetCells(0, "Opportunities", 1, mapOf(3 to "Applied"))), plan.edits)
        assertEquals("Applied", sheet.cell(0, 1, "Application Status"))
        assertConverged(sheet, device)
    }

    @Test fun aSheetEditReachesTheApp() {
        val sheet = sheet(listOf("PhD in CFD", "UCL", "2027-01-08", "Not Applied"))
        val device = synced(sheet)
        sheet.tabs[0].grid[1][2] = "2027-01-10"
        val plan = device.sync(sheet)
        assertEquals(emptyList<SheetEdit>(), plan.edits)
        assertEquals("2027-01-10", device.rows.single()["Application Deadline"])
    }

    @Test fun differentCellsChangedOnBothSidesAreBothKept() {
        val sheet = sheet(listOf("PhD in CFD", "UCL", "2027-01-08", "Not Applied"))
        val device = synced(sheet)
        sheet.tabs[0].grid[1][2] = "2027-01-10"
        device.edit(device.rows.single().id, "Application Status", "Preparing Application")
        val plan = device.sync(sheet)
        assertEquals(emptyList<OpsConflict>(), plan.conflicts)
        assertEquals(mapOf("Position Title" to "PhD in CFD", "University" to "UCL", "Application Deadline" to "2027-01-10",
            "Application Status" to "Preparing Application"), device.rows.single().cells)
        assertConverged(sheet, device)
    }

    @Test fun theSameCellChangedOnBothSidesKeepsTheSheetAndReportsIt() {
        val sheet = sheet(listOf("PhD in CFD", "UCL", "2027-01-08", "Not Applied"))
        val device = synced(sheet)
        sheet.tabs[0].grid[1][3] = "Applied"
        device.edit(device.rows.single().id, "Application Status", "Interview")
        val plan = device.sync(sheet)
        assertEquals(listOf(OpsConflict(device.rows.single().id, "Application Status", "Interview", "Applied")), plan.conflicts)
        assertEquals("Applied", device.rows.single()["Application Status"])
        assertConverged(sheet, device)
    }

    @Test fun clearingACellInTheAppClearsItInTheSheet() {
        val sheet = sheet(listOf("PhD in CFD", "UCL", "2027-01-08", "Not Applied"))
        val device = synced(sheet)
        device.edit(device.rows.single().id, "Application Deadline", "")
        device.sync(sheet)
        assertEquals("", sheet.cell(0, 1, "Application Deadline"))
        assertConverged(sheet, device)
    }

    @Test fun sortingTheSheetKeepsEveryRowMatchedAndUpdatesTheOrder() {
        val sheet = sheet(listOf("A", "Oxford"), listOf("B", "UCL"), listOf("C", "TUM"))
        val device = synced(sheet)
        val ids = device.rows.map { it.id }
        val grid = sheet.tabs[0].grid
        val sorted = grid.drop(1).reversed()
        grid.subList(1, grid.size).clear(); grid.addAll(sorted)
        device.edit(ids[0], "Application Status", "Applied")
        val plan = device.sync(sheet)
        assertEquals(listOf(SheetEdit.SetCells(0, "Opportunities", 3, mapOf(3 to "Applied"))), plan.edits)
        assertEquals(ids.reversed(), device.rows.map { it.id })
        assertEquals((0..2).toList(), device.rows.map { it.position })
        assertConverged(sheet, device)
    }

    @Test fun aRowAddedInTheAppIsAppendedOnce() {
        val sheet = sheet(listOf("A", "Oxford"))
        val device = synced(sheet)
        val s = OpsEdits.addRow(Snapshot(opsTables = device.tables, opsRows = device.rows), device.tables.single().id,
            mapOf("Position Title" to "PhD in Aeroacoustics", "University" to "Southampton"), id = "new-row")
        device.rows = s.opsRows
        val plan = device.sync(sheet)
        val append = plan.edits.single() as SheetEdit.AppendRow
        assertEquals(2, append.row)
        assertEquals(mapOf(0 to "PhD in Aeroacoustics", 1 to "Southampton", 4 to "new-row"), append.values)
        assertFalse(device.rows.single { it.id == "new-row" }.unsynced)
        assertConverged(sheet, device)
    }

    @Test fun rowsAddedInTheSheetArriveInTheApp() {
        val sheet = sheet(listOf("A", "Oxford"))
        val device = synced(sheet)
        sheet.tabs[0].grid += mutableListOf("B", "UCL")
        device.sync(sheet)
        assertEquals(listOf("A", "B"), device.rows.map { it["Position Title"] })
        assertConverged(sheet, device)
    }

    @Test fun deletionsTravelBothWaysAndBottomUp() {
        val sheet = sheet(listOf("A", "1"), listOf("B", "2"), listOf("C", "3"), listOf("D", "4"), listOf("E", "5"), listOf("F", "6"),
            listOf("G", "7"), listOf("H", "8"), listOf("I", "9"))
        val device = synced(sheet)
        // App deletes B and D; the sheet deletes H.
        device.rows = device.rows.filterNot { it["Position Title"] in setOf("B", "D") }
        sheet.tabs[0].grid.removeAt(8)
        val plan = device.sync(sheet)
        assertEquals(listOf(4, 2), plan.edits.map { (it as SheetEdit.DeleteRow).row })
        assertEquals(listOf("A", "C", "E", "F", "G", "I"), device.rows.map { it["Position Title"] })
        assertConverged(sheet, device)
    }

    @Test fun anEditWinsOverADeleteOnTheOtherSide() {
        val sheet = sheet(listOf("A", "Oxford"), listOf("B", "UCL"))
        val device = synced(sheet)
        val a = device.row("A").id
        // The sheet deletes A while the app edits it; the app deletes B while the sheet edits it.
        sheet.tabs[0].grid.removeAt(1)
        sheet.tabs[0].grid[1][1] = "UCL London"
        device.edit(a, "Application Status", "Applied")
        device.rows = device.rows.filterNot { it["Position Title"] == "B" }
        device.sync(sheet)
        assertEquals(setOf("A", "B"), device.rows.map { it["Position Title"] }.toSet())
        assertEquals("Applied", device.rows.single { it.id == a }["Application Status"])
        assertEquals("UCL London", device.row("B")["University"])
        assertConverged(sheet, device)
    }

    @Test fun aStaleCopyFromAnotherDeviceDoesNotBringBackARowTheSheetDeleted() {
        val sheet = sheet(listOf("A", "Oxford"), listOf("B", "UCL"))
        val phone = synced(sheet)
        sheet.tabs[0].grid.removeAt(2)
        // The PC got the phone's records through Drive before the deletion, and has never synced with the sheet itself.
        val pc = OpsDevice(phone.tables, phone.rows)
        val plan = pc.sync(sheet)
        assertTrue(plan.edits.none { it is SheetEdit.AppendRow })
        assertEquals(listOf("A"), pc.rows.map { it["Position Title"] })
    }

    @Test fun manyRowsVanishingFromTheSheetPausesUntilTheUserChooses() {
        val sheet = sheet(*(1..12).map { listOf("Row $it", "U$it") }.toTypedArray())
        val device = synced(sheet)
        val before = device.rows
        sheet.tabs[0].grid.subList(1, 9).clear()
        val held = device.sync(sheet)
        assertEquals(OpsHoldReason.SHEET_ROWS_REMOVED, held.hold?.reason)
        assertEquals(8, held.hold?.count)
        assertEquals(before, device.rows)
        assertEquals(4, sheet.rowCount(0))

        val restore = OpsDevice(device.tables, device.rows, device.base)
        val sheetCopy = FakeSheet().also { copy -> sheet.tabs.forEach { t -> copy.tabs += FakeSheet.Tab(t.sheetId, t.title, t.grid.map { it.toMutableList() }.toMutableList()) } }
        restore.sync(sheetCopy, OpsHoldChoice.RESTORE_SHEET)
        assertEquals(12, sheetCopy.rowCount(0))
        assertConverged(sheetCopy, restore)

        device.sync(sheet, OpsHoldChoice.ACCEPT_SHEET)
        assertEquals(4, device.rows.size)
        assertConverged(sheet, device)
    }

    @Test fun manyRowsDeletedInTheAppPausesToo() {
        val sheet = sheet(*(1..12).map { listOf("Row $it", "U$it") }.toTypedArray())
        val device = synced(sheet)
        device.rows = device.rows.take(3)
        assertEquals(OpsHoldReason.APP_ROWS_REMOVED, device.sync(sheet).hold?.reason)
        assertEquals(12, sheet.rowCount(0))
    }

    @Test fun contentShuffledUnderFixedIdsPausesInsteadOfMixingRowsUp() {
        val sheet = sheet(*(1..10).map { listOf("Title $it", "University $it", "2027-01-0${it % 9 + 1}") }.toTypedArray())
        val device = synced(sheet)
        // A sort of only the data columns leaves the ID column behind.
        val grid = sheet.tabs[0].grid
        val data = grid.drop(1).map { it.take(4) }.reversed()
        grid.drop(1).forEachIndexed { i, row -> for (c in 0 until 4) row[c] = data[i].getOrElse(c) { "" } }
        assertEquals(OpsHoldReason.ROWS_MOVED, device.sync(sheet).hold?.reason)
    }

    @Test fun formulaColumnsAreReadButNeverWritten() {
        val sheet = FakeSheet().also { it.tab(0, "Opportunities", headers + "Days Left", listOf("A", "UCL", "2027-01-08", "", "10"), readOnly = setOf("Days Left")) }
        val device = synced(sheet)
        assertEquals(listOf("Days Left"), device.tables.single().readOnly)
        device.edit(device.rows.single().id, "Days Left", "99")
        val plan = device.sync(sheet)
        assertTrue(plan.edits.isEmpty())
        assertEquals("10", device.rows.single()["Days Left"])
        assertThrows(IllegalArgumentException::class.java) {
            OpsEdits.setCells(Snapshot(opsTables = device.tables, opsRows = device.rows), device.rows.single().id, mapOf("Days Left" to "1"))
        }
    }

    @Test fun aCopiedRowWithTheSameIdIsRemovedOrGivenItsOwnId() {
        val sheet = sheet(listOf("A", "Oxford"), listOf("B", "UCL"))
        val device = synced(sheet)
        val grid = sheet.tabs[0].grid
        grid += grid[1].toMutableList()                                     // exact copy of A
        grid += grid[2].toMutableList().also { it[1] = "UCL East" }         // edited copy of B
        val plan = device.sync(sheet)
        assertEquals(1, plan.edits.count { it is SheetEdit.DeleteRow })
        assertEquals(listOf("A", "B", "B"), device.rows.map { it["Position Title"] })
        assertEquals(3, device.rows.map { it.id }.toSet().size)
        assertConverged(sheet, device)
    }

    @Test fun aRenamedColumnFollowsTheSheet() {
        val sheet = sheet(listOf("A", "Oxford", "2027-01-08"))
        val device = synced(sheet)
        sheet.tabs[0].grid[0][2] = "Deadline"
        device.sync(sheet)
        assertEquals(listOf("Position Title", "University", "Deadline", "Application Status"), device.tables.single().headers)
        assertEquals(mapOf("Position Title" to "A", "University" to "Oxford", "Deadline" to "2027-01-08"), device.rows.single().cells)
        assertConverged(sheet, device)
    }

    @Test fun writesPastTheGridGrowItFirst() {
        val sheet = sheet(listOf("A", "Oxford"))
        sheet.tabs[0].rowCount = 2; sheet.tabs[0].columnCount = 4
        val device = synced(sheet)
        assertEquals("the ID column needed a fifth column", 5, sheet.tabs[0].columnCount)
        device.rows = OpsEdits.addRow(Snapshot(opsTables = device.tables, opsRows = device.rows), device.tables.single().id, mapOf("Position Title" to "B")).opsRows
        val append = device.sync(sheet).edits.single() as SheetEdit.AppendRow
        assertEquals(3, append.growTo)
        assertConverged(sheet, device)
    }

    @Test fun twoDevicesAndTheSheetConvergeUnderRandomEdits() {
        repeat(150) { seed ->
            val random = Random(seed)
            val sheet = sheet(*(1..6).map { listOf("Title $it", "Uni $it", "2027-01-0$it", "Not Applied") }.toTypedArray())
            val phone = synced(sheet); val pc = OpsDevice(phone.tables, phone.rows, phone.base)
            repeat(6) {
                // Small, independent edits on each side between syncs (large deletions would pause by design).
                listOf(phone, pc).forEach { device ->
                    if (device.rows.isNotEmpty() && random.nextBoolean())
                        device.edit(device.rows.random(random).id, headers.random(random), "v${random.nextInt(5)}")
                    if (random.nextInt(4) == 0) device.rows = OpsEdits.addRow(Snapshot(opsTables = device.tables, opsRows = device.rows),
                        device.tables.single().id, mapOf("Position Title" to "New ${random.nextInt(1000)}")).opsRows
                }
                val grid = sheet.tabs[0].grid
                if (grid.size > 1 && random.nextBoolean()) grid[1 + random.nextInt(grid.size - 1)][random.nextInt(4)] = "s${random.nextInt(5)}"
                if (grid.size > 3 && random.nextInt(5) == 0) grid.removeAt(1 + random.nextInt(grid.size - 1))
                if (random.nextInt(4) == 0) grid += mutableListOf("Sheet ${random.nextInt(1000)}", "X")
                val first = if (random.nextBoolean()) phone else pc
                val second = if (first === phone) pc else phone
                assertNull("seed $seed", first.sync(sheet).hold)
                assertNull("seed $seed", second.sync(sheet).hold)
                // Each device settles against the sheet, the hub both of them write to.
                first.sync(sheet); second.sync(sheet)
            }
            assertConverged(sheet, phone); assertConverged(sheet, pc)
            assertEquals("seed $seed", phone.rows.associate { it.id to it.cells }, pc.rows.associate { it.id to it.cells })
        }
    }
}
