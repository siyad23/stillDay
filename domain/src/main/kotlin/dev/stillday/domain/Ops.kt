package dev.stillday.domain

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * A tab of a linked Google spreadsheet that Ops keeps in sync. [id] is "<spreadsheetId>:<sheetId>", so a renamed tab
 * stays the same table. [headers] are the tab's first row in order, without the Stillday ID column. [choices] are each
 * column's dropdown values from the sheet's data validation; [readOnly] columns hold formulas and are never written.
 */
@Entity(tableName = "ops_tables") @Serializable
data class OpsTable(@PrimaryKey val id: String, val spreadsheetId: String, val sheetId: Int, val spreadsheetTitle: String,
    val title: String, val headers: List<String>, val choices: Map<String, List<String>> = emptyMap(),
    val readOnly: List<String> = emptyList(), val position: Int = 0) {
    companion object {
        fun id(spreadsheetId: String, sheetId: Int) = "$spreadsheetId:$sheetId"
    }
}

/**
 * One row of an [OpsTable]. [id] is the row's value in the sheet's "Stillday ID" column. [cells] are keyed by header and
 * leave out blank cells. [position] is the row's order in the sheet. [unsynced] marks a row added in the app that has
 * not reached the sheet yet; any other row missing from the sheet was deleted there.
 */
@Entity(tableName = "ops_rows", indices = [Index("tableId")]) @Serializable
data class OpsRow(@PrimaryKey val id: String, val tableId: String, val cells: Map<String, String> = emptyMap(),
    val position: Int = 0, val unsynced: Boolean = false) {
    operator fun get(header: String?): String = header?.let { cells[it] }.orEmpty()
}

/** Changes the app makes to Ops records. Sync carries them to the sheet. */
object OpsEdits {
    /** Sets [changes] (header to value; blank clears the cell) on a row. Unknown and read-only columns are refused. */
    fun setCells(s: Snapshot, rowId: String, changes: Map<String, String>): Snapshot {
        val row = s.opsRows.firstOrNull { it.id == rowId } ?: error("This entry was removed. Refresh Ops and try again.")
        val table = s.opsTables.first { it.id == row.tableId }
        changes.keys.forEach { header ->
            require(header in table.headers) { "The column \"$header\" is no longer in ${table.title}." }
            require(header !in table.readOnly) { "\"$header\" is calculated in the sheet and can't be edited here." }
        }
        val cells = (row.cells + changes.mapValues { it.value.trim() }).filterValues { it.isNotBlank() }
        return s.copy(opsRows = s.opsRows.map { if (it.id == rowId) it.copy(cells = cells) else it })
    }

    fun addRow(s: Snapshot, tableId: String, cells: Map<String, String>, id: String = newId()): Snapshot {
        val table = s.opsTables.firstOrNull { it.id == tableId } ?: error("This sheet tab is no longer linked.")
        val clean = cells.mapValues { it.value.trim() }.filter { (k, v) -> v.isNotBlank() && k in table.headers && k !in table.readOnly }
        require(clean.isNotEmpty()) { "Fill in at least one field." }
        val position = (s.opsRows.filter { it.tableId == tableId }.maxOfOrNull { it.position } ?: -1) + 1
        return s.copy(opsRows = s.opsRows + OpsRow(id, tableId, clean, position, unsynced = true))
    }

    fun deleteRow(s: Snapshot, rowId: String): Snapshot = s.copy(opsRows = s.opsRows.filterNot { it.id == rowId })

    /** Removes a spreadsheet's tabs and rows from the app. The spreadsheet itself is untouched. */
    fun unlink(s: Snapshot, spreadsheetId: String): Snapshot {
        val tables = s.opsTables.filter { it.spreadsheetId == spreadsheetId }.map { it.id }.toSet()
        return s.copy(opsTables = s.opsTables.filterNot { it.id in tables }, opsRows = s.opsRows.filterNot { it.tableId in tables })
    }
}

/** Reads the spreadsheet ID from a Google Sheets link, or accepts a bare ID. Null when it is neither. */
fun spreadsheetIdFrom(text: String): String? {
    val trimmed = text.trim()
    Regex("""/spreadsheets/d/([A-Za-z0-9_-]{20,})""").find(trimmed)?.let { return it.groupValues[1] }
    return trimmed.takeIf { Regex("""[A-Za-z0-9_-]{20,}""").matches(it) }
}
