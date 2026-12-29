package dev.stillday.domain

import kotlinx.serialization.Serializable

/**
 * A tab as read from Google Sheets. [headers] is the first row as it stands (it may include the Stillday ID column).
 * [rows] are the rows below it in sheet order, each trimmed of trailing blanks: rows[0] is sheet row 2.
 * [rowCount] and [columnCount] are the tab's grid size, which writes past the end must grow first.
 */
data class SheetTab(val sheetId: Int, val title: String, val headers: List<String>, val rows: List<List<String>>,
    val rowCount: Int = 1000, val columnCount: Int = 26, val choices: Map<String, List<String>> = emptyMap(),
    val readOnly: Set<String> = emptySet())

/**
 * One read of a spreadsheet. [tabs] are the tabs Ops syncs. [skippedTabIds] are the spreadsheet's other tabs: their
 * rows in the app are left alone rather than treated as deleted.
 */
data class SheetRead(val spreadsheetId: String, val title: String, val tabs: List<SheetTab>, val skippedTabIds: Set<Int> = emptySet())

/** A row as it was when the app and the sheet last agreed. Device-local: each device compares against its own sync. */
@Serializable data class OpsBaseRow(val tableId: String, val cells: Map<String, String>)

/** What a sync must change in the sheet. Row and column numbers are 0-based grid indices of the read the plan came from. */
sealed interface SheetEdit {
    val sheetId: Int
    val tab: String
    /** Writes the "Stillday ID" header into [column], growing the grid to [column] + 1 columns when needed. */
    data class AddIdColumn(override val sheetId: Int, override val tab: String, val column: Int, val growTo: Int?) : SheetEdit
    /** Writes cells of one existing row (column index to value; blank clears). */
    data class SetCells(override val sheetId: Int, override val tab: String, val row: Int, val cells: Map<Int, String>) : SheetEdit
    /** Writes a new row at [row], growing the grid to [growTo] rows when needed. [values] are by column index. */
    data class AppendRow(override val sheetId: Int, override val tab: String, val row: Int, val values: Map<Int, String>, val growTo: Int?) : SheetEdit
    data class DeleteRow(override val sheetId: Int, override val tab: String, val row: Int) : SheetEdit
}

/** A cell both the app and the sheet changed since they last agreed. The sheet's value was kept. */
data class OpsConflict(val rowId: String, val header: String, val appValue: String, val sheetValue: String)

/** Why a sync stopped without changing anything: a change this large is more likely a mistake than an edit. */
enum class OpsHoldReason { SHEET_ROWS_REMOVED, APP_ROWS_REMOVED, ROWS_MOVED }
data class OpsHold(val reason: OpsHoldReason, val count: Int, val spreadsheetTitle: String) {
    val message: String get() = when (reason) {
        OpsHoldReason.SHEET_ROWS_REMOVED -> "$count rows disappeared from \"$spreadsheetTitle\". Sync is paused so nothing is lost."
        OpsHoldReason.APP_ROWS_REMOVED -> "Stillday would delete $count rows from \"$spreadsheetTitle\". Sync is paused so nothing is lost."
        OpsHoldReason.ROWS_MOVED -> "$count rows in \"$spreadsheetTitle\" seem to have moved without their Stillday ID. Sync is paused so nothing is mixed up."
    }
}

/** How the user answered a hold: take the sheet as it is now, or put the app's rows back into the sheet. */
enum class OpsHoldChoice { ACCEPT_SHEET, RESTORE_SHEET }

/**
 * The result of comparing a spreadsheet with the app. [tables] and [rows] replace the app's records for this
 * spreadsheet; [edits] bring the sheet up to date (apply SetCells and AppendRow before DeleteRow, deletes bottom-up);
 * [base] is what both sides hold once the edits are applied.
 */
data class OpsPlan(val tables: List<OpsTable>, val rows: List<OpsRow>, val edits: List<SheetEdit>, val base: Map<String, OpsBaseRow>,
    val conflicts: List<OpsConflict>, val hold: OpsHold? = null) {
    val changesSheet get() = edits.isNotEmpty()
}

/**
 * Two-way sync between Ops records and a Google spreadsheet, as a pure function. Each row carries an ID in a "Stillday
 * ID" column, so sorting or inserting rows in the sheet keeps it matched.
 *
 * For each row and cell, comparing the sheet, the app and the last agreed copy ([base]):
 * - changed only in the sheet: the app takes it; changed only in the app: the sheet takes it;
 * - changed in both to different values: the sheet wins, and the app's value is reported as a conflict;
 * - added on either side: added to the other; deleted on one side: deleted on the other, unless the other side edited
 *   that row since (edits win, and the row comes back);
 * - formula columns are only ever read.
 *
 * Large deletions and rows whose identifying cells all changed at once stop the sync with an [OpsHold] instead.
 */
object OpsSheetSync {
    const val ID_HEADER = "Stillday ID"

    fun isIdHeader(header: String) = header.trim().equals(ID_HEADER, ignoreCase = true)

    fun plan(read: SheetRead, tables: List<OpsTable>, rows: List<OpsRow>, base: Map<String, OpsBaseRow>,
        choice: OpsHoldChoice? = null, newId: () -> String = ::newId): OpsPlan {
        val readIds = read.tabs.map { OpsTable.id(read.spreadsheetId, it.sheetId) }.toSet()
        val skippedIds = read.skippedTabIds.map { OpsTable.id(read.spreadsheetId, it) }.toSet()
        val mine = tables.filter { it.spreadsheetId == read.spreadsheetId }.map { it.id }.toSet()
        val appRows = rows.filter { it.tableId in mine }
        // Rows of tabs Ops does not sync now (header row unfrozen, say) stay exactly as they are.
        val keptTables = tables.filter { it.id in mine && it.id in skippedIds && it.id !in readIds }
        val keptRows = appRows.filter { it.tableId in keptTables.map { t -> t.id }.toSet() }
        val keptBase = base.filterValues { it.tableId in skippedIds && it.tableId !in readIds }

        val edits = mutableListOf<SheetEdit>()
        val conflicts = mutableListOf<OpsConflict>()
        val nextBase = LinkedHashMap<String, OpsBaseRow>(keptBase)
        val nextRows = mutableListOf<OpsRow>()
        val nextTables = mutableListOf<OpsTable>()
        val appById = appRows.associateBy { it.id }
        val claimed = mutableSetOf<String>()
        var sheetRemoved = 0; var appRemoved = 0; var moved = 0; var compared = 0
        val baseCount = base.count { it.value.tableId in mine || it.value.tableId in readIds }

        for ((tabIndex, tab) in read.tabs.withIndex()) {
            val tableId = OpsTable.id(read.spreadsheetId, tab.sheetId)
            val idColumn = tab.headers.indexOfFirst(::isIdHeader).takeIf { it >= 0 }
            val columns = tab.headers.withIndex().filter { (i, h) -> i != idColumn && h.isNotBlank() }
            val headers = columns.map { it.value.trim() }
            val readOnly = tab.readOnly.intersect(headers.toSet())
            val table = OpsTable(tableId, read.spreadsheetId, tab.sheetId, read.title, tab.title, headers,
                tab.choices.filterKeys { it in headers }, headers.filter { it in readOnly }, tabIndex)
            nextTables += table
            val writeColumn = idColumn ?: (tab.headers.indexOfLast { it.isNotBlank() } + 1).also { column ->
                edits += SheetEdit.AddIdColumn(tab.sheetId, tab.title, column, (column + 1).takeIf { it > tab.columnCount })
            }
            fun cellsOf(values: List<String>) = columns.mapNotNull { (i, h) ->
                values.getOrNull(i)?.trim()?.takeIf { it.isNotEmpty() }?.let { h.trim() to it }
            }.toMap()

            // Rows in the sheet, by ID. A row without one gets a new ID; a copied row with a duplicate ID is removed when
            // it is an exact copy, otherwise it becomes a row of its own.
            data class SheetRow(val index: Int, val id: String, val cells: Map<String, String>)
            val sheetRows = mutableListOf<SheetRow>()
            val seen = mutableMapOf<String, Map<String, String>>()
            for ((i, values) in tab.rows.withIndex()) {
                val gridRow = i + 1
                val cells = cellsOf(values)
                val existing = idColumn?.let { values.getOrNull(it)?.trim() }.orEmpty()
                if (existing.isEmpty() && cells.isEmpty()) continue
                val id = when {
                    existing.isEmpty() -> newId().also { edits += SheetEdit.SetCells(tab.sheetId, tab.title, gridRow, mapOf(writeColumn to it)) }
                    existing in seen || existing in claimed -> {
                        if (seen[existing] == cells) { edits += SheetEdit.DeleteRow(tab.sheetId, tab.title, gridRow); continue }
                        newId().also { edits += SheetEdit.SetCells(tab.sheetId, tab.title, gridRow, mapOf(writeColumn to it)) }
                    }
                    else -> existing
                }
                seen[id] = cells; claimed += id
                sheetRows += SheetRow(gridRow, id, cells)
            }
            val sheetById = sheetRows.associateBy { it.id }
            // The two most distinctive columns (a title, a link) tell whether a row ID still sits on the same row.
            val identity = headers.filter { it !in readOnly }.withIndex()
                .sortedWith(compareByDescending<IndexedValue<String>> { (_, h) -> sheetRows.mapNotNull { it.cells[h] }.distinct().size }.thenBy { it.index })
                .take(2).map { it.value }

            val ids = (sheetRows.map { it.id } + appRows.filter { it.tableId == tableId }.map { it.id } +
                base.filter { it.value.tableId == tableId }.keys).distinct()
            var nextFree = (tab.rows.size + 1)
            var position = 0
            val ordered = mutableListOf<Pair<Int, OpsRow>>()
            for (id in ids) {
                val sheet = sheetById[id]; val app = appById[id]?.takeIf { it.tableId == tableId }; val was = base[id]?.takeIf { it.tableId == tableId }
                fun keep(cells: Map<String, String>, sortKey: Int) {
                    ordered += sortKey to OpsRow(id, tableId, cells.filterKeys { it in headers })
                    nextBase[id] = OpsBaseRow(tableId, cells.filterKeys { it in headers })
                }
                fun append(cells: Map<String, String>) {
                    val values = columns.mapNotNull { (i, h) -> cells[h.trim()]?.let { i to it } }.toMap() + (writeColumn to id)
                    edits += SheetEdit.AppendRow(tab.sheetId, tab.title, nextFree, values, (nextFree + 1).takeIf { it > tab.rowCount })
                    keep(cells, 1_000_000 + nextFree)
                    nextFree++
                }
                when {
                    sheet != null && app == null && was == null -> keep(sheet.cells, sheet.index)
                    sheet != null && app == null -> {
                        // Deleted in the app: delete from the sheet unless the sheet changed the row since.
                        if (sheet.cells == was!!.cells) { edits += SheetEdit.DeleteRow(tab.sheetId, tab.title, sheet.index); appRemoved++ }
                        else keep(sheet.cells, sheet.index)
                    }
                    sheet == null && app != null && was == null ->
                        // Added in the app and not yet in the sheet. A row that reached the sheet once and is gone was deleted there.
                        if (app.unsynced || choice == OpsHoldChoice.RESTORE_SHEET) append(app.cells) else sheetRemoved++
                    sheet == null && app != null -> {
                        val edited = app.cells.filterKeys { it in headers } != was!!.cells.filterKeys { it in headers }
                        if (edited || choice == OpsHoldChoice.RESTORE_SHEET) append(app.cells) else sheetRemoved++
                    }
                    sheet == null -> Unit // Gone from both.
                    else -> {
                        val baseCells = was?.cells.orEmpty()
                        if (was != null && identity.isNotEmpty() && identity.all { h -> sheet.cells[h] != baseCells[h] } &&
                            identity.any { baseCells[it] != null }) moved++
                        compared++
                        val merged = LinkedHashMap<String, String>()
                        val writes = mutableMapOf<Int, String>()
                        for ((i, rawHeader) in columns) {
                            val h = rawHeader.trim()
                            val s = sheet.cells[h].orEmpty(); val a = app!!.cells[h].orEmpty(); val b = baseCells[h].orEmpty()
                            val value = when {
                                h in readOnly || s == a -> s
                                a == b -> s
                                s == b -> a.also { writes[i] = it }
                                else -> s.also { conflicts += OpsConflict(id, h, a, s) }
                            }
                            if (value.isNotEmpty()) merged[h] = value
                        }
                        if (writes.isNotEmpty()) edits += SheetEdit.SetCells(tab.sheetId, tab.title, sheet.index, writes)
                        keep(merged, sheet.index)
                    }
                }
            }
            ordered.sortedBy { it.first }.forEach { (_, row) -> nextRows += row.copy(position = position++) }
        }

        // Tabs that vanished from the spreadsheet: their rows count as removed from the sheet.
        val vanished = appRows.filter { it.tableId !in readIds && it.tableId !in skippedIds }
        sheetRemoved += vanished.count { !it.unsynced }

        val hold = when {
            choice != null -> null
            large(sheetRemoved, baseCount) -> OpsHold(OpsHoldReason.SHEET_ROWS_REMOVED, sheetRemoved, read.title)
            large(appRemoved, baseCount) -> OpsHold(OpsHoldReason.APP_ROWS_REMOVED, appRemoved, read.title)
            moved > 3 && moved * 5 > compared -> OpsHold(OpsHoldReason.ROWS_MOVED, moved, read.title)
            else -> null
        }
        if (hold != null) return OpsPlan(tables.filter { it.id in mine }, appRows, emptyList(), base, emptyList(), hold)
        return OpsPlan(nextTables + keptTables, nextRows + keptRows, ordered(edits), nextBase, conflicts)
    }

    /** More than 5 rows and more than a third of what was there. */
    private fun large(count: Int, total: Int) = count > 5 && count * 3 > total

    /** Writes first, then deletions from the bottom up so earlier row numbers stay valid. */
    private fun ordered(edits: List<SheetEdit>): List<SheetEdit> {
        val (deletes, rest) = edits.partition { it is SheetEdit.DeleteRow }
        return rest + deletes.sortedWith(compareBy<SheetEdit>({ it.sheetId }).thenByDescending { (it as SheetEdit.DeleteRow).row })
    }
}
