package dev.stillday.app.ops

import kotlinx.serialization.json.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Behaves like Google Sheets API v4 for the calls Ops makes: field-masked metadata, values:batchGet (formatted or
 * formulas), values:batchUpdate with USER_ENTERED input, and batchUpdate with deleteDimension and grid growth.
 * Writes past the grid are refused, as Google does. A column can display dates in its own format.
 */
internal class FakeSheets : Dispatcher() {
    class Tab(var sheetId: Int, var title: String, val grid: MutableList<MutableList<String>>, var frozen: Int = 1,
        var rowCount: Int = 1000, var columnCount: Int = 26, var hidden: Boolean = false) {
        /** Column header to dropdown values, applied from row 2 down. */
        val choices = mutableMapOf<String, List<String>>()
        /** Column header to a date display format; entered dates are shown in it. */
        val dateFormats = mutableMapOf<String, String>()
        /** Cells holding formulas: (row, column) to formula; [grid] holds the displayed value. */
        val formulas = mutableMapOf<Pair<Int, Int>, String>()
        fun cell(row: Int, header: String) = grid.getOrNull(row)?.getOrNull(grid[0].indexOf(header)).orEmpty()
        fun find(header: String, value: String) = grid.indexOfFirst { it.getOrNull(grid[0].indexOf(header)) == value }
    }
    class Spreadsheet(val id: String, var title: String, val tabs: MutableList<Tab> = mutableListOf())

    val spreadsheets = mutableMapOf<String, Spreadsheet>()
    val calls = mutableListOf<String>()
    var acceptedToken = "sheets-token"
    var forbidden = false
    var busy = false

    fun spreadsheet(id: String, title: String, build: Spreadsheet.() -> Unit = {}) = Spreadsheet(id, title).also { it.build(); spreadsheets[id] = it }

    fun Spreadsheet.tab(sheetId: Int, title: String, vararg rows: List<String>, frozen: Int = 1) =
        Tab(sheetId, title, rows.map { it.toMutableList() }.toMutableList(), frozen).also { tabs += it }

    @Synchronized override fun dispatch(request: RecordedRequest): MockResponse {
        val url = request.requestUrl!!
        calls += "${request.method} ${url.encodedPath}"
        if (request.getHeader("Authorization") != "Bearer $acceptedToken") return error(401, "UNAUTHENTICATED", "Request had invalid authentication credentials.")
        if (busy) return error(429, "RESOURCE_EXHAUSTED", "Quota exceeded")
        val match = Regex("""/v4/spreadsheets/([^/:]+)(.*)""").find(url.encodedPath) ?: return error(404, "NOT_FOUND", "Not found")
        val sheet = spreadsheets[match.groupValues[1]] ?: return error(404, "NOT_FOUND", "Requested entity was not found.")
        if (forbidden) return error(403, "PERMISSION_DENIED", "The caller does not have permission")
        return try { route(sheet, match.groupValues[2], request) } catch (e: BadRange) { error(400, "INVALID_ARGUMENT", e.message!!) }
    }

    /** Runs before each write reaches the sheet, as a person editing at that moment would. */
    var beforeWrite: (() -> Unit)? = null

    private fun route(sheet: Spreadsheet, method: String, request: RecordedRequest): MockResponse {
        val url = request.requestUrl!!
        if (method.contains("batchUpdate")) beforeWrite?.let { beforeWrite = null; it() }
        return when (method) {
            "" -> if (url.queryParameterValues("ranges").isEmpty()) ok(metadata(sheet)) else ok(validation(sheet, url.queryParameterValues("ranges").filterNotNull()))
            "/values:batchGet" -> ok(batchGet(sheet, url.queryParameterValues("ranges").filterNotNull(), url.queryParameter("valueRenderOption") == "FORMULA"))
            "/values:batchUpdate" -> { valuesUpdate(sheet, Json.parseToJsonElement(request.body.readUtf8()).jsonObject) }
            ":batchUpdate" -> structureUpdate(sheet, Json.parseToJsonElement(request.body.readUtf8()).jsonObject)
            else -> error(404, "NOT_FOUND", "Unknown method")
        }
    }

    private fun metadata(sheet: Spreadsheet) = buildJsonObject {
        putJsonObject("properties") { put("title", sheet.title) }
        putJsonArray("sheets") {
            sheet.tabs.forEachIndexed { index, tab ->
                addJsonObject { putJsonObject("properties") {
                    put("sheetId", tab.sheetId); put("title", tab.title); put("index", index)
                    if (tab.hidden) put("hidden", true)
                    putJsonObject("gridProperties") {
                        put("rowCount", tab.rowCount); put("columnCount", tab.columnCount)
                        if (tab.frozen > 0) put("frozenRowCount", tab.frozen)
                    }
                } }
            }
        }
    }

    /** Range "'Tab Name'!B5", "'Tab'!2:2" or "'Tab'". */
    private fun parse(sheet: Spreadsheet, range: String): Pair<Tab, String?> {
        val name = if (range.startsWith("'")) range.substring(1, range.indexOf("'!").takeIf { it > 0 } ?: range.lastIndexOf('\'')).replace("''", "'")
            else range.substringBefore('!')
        val tab = sheet.tabs.firstOrNull { it.title == name } ?: throw BadRange("Unable to parse range: $range")
        return tab to range.substringAfter("!", "").ifEmpty { null }
    }
    private class BadRange(message: String) : Exception(message)

    private fun batchGet(sheet: Spreadsheet, ranges: List<String>, formulas: Boolean) = buildJsonObject {
        putJsonArray("valueRanges") {
            for (range in ranges) {
                val (tab, cells) = parse(sheet, range)
                val rows = if (cells == null) tab.grid.indices.toList() else listOf(0)
                addJsonObject {
                    put("range", range)
                    val values = rows.map { r -> tab.grid[r].mapIndexed { c, v -> if (formulas) tab.formulas[r to c] ?: v else v }.dropLastWhile { it.isEmpty() } }
                        .dropLastWhile { it.isEmpty() }
                    if (values.isNotEmpty()) putJsonArray("values") { values.forEach { row -> addJsonArray { row.forEach { add(it) } } } }
                }
            }
        }
    }

    private fun validation(sheet: Spreadsheet, ranges: List<String>) = buildJsonObject {
        putJsonArray("sheets") {
            for (range in ranges) {
                val (tab, _) = parse(sheet, range)
                addJsonObject {
                    putJsonObject("properties") { put("sheetId", tab.sheetId) }
                    putJsonArray("data") { addJsonObject { putJsonArray("rowData") { addJsonObject { putJsonArray("values") {
                        tab.grid[0].forEach { header ->
                            addJsonObject {
                                tab.choices[header]?.let { list ->
                                    putJsonObject("dataValidation") { putJsonObject("condition") {
                                        put("type", "ONE_OF_LIST")
                                        putJsonArray("values") { list.forEach { addJsonObject { put("userEnteredValue", it) } } }
                                    } }
                                }
                            }
                        }
                    } } } } }
                }
            }
        }
    }

    private fun valuesUpdate(sheet: Spreadsheet, body: JsonObject): MockResponse {
        if (body["valueInputOption"]?.jsonPrimitive?.content != "USER_ENTERED") return error(400, "INVALID_ARGUMENT", "valueInputOption required")
        // Google validates the whole batch before writing any of it.
        val writes = body["data"]!!.jsonArray.map { item ->
            val o = item.jsonObject
            val (tab, a1) = parse(sheet, o["range"]!!.jsonPrimitive.content)
            val m = Regex("""([A-Z]+)(\d+)""").matchEntire(a1!!) ?: return error(400, "INVALID_ARGUMENT", "Bad range $a1")
            val column = m.groupValues[1].fold(0) { acc, ch -> acc * 26 + (ch - 'A' + 1) } - 1
            val row = m.groupValues[2].toInt() - 1
            val values = o["values"]!!.jsonArray.single().jsonArray.map { it.jsonPrimitive.content }
            if (row >= tab.rowCount || column + values.size > tab.columnCount)
                return error(400, "INVALID_ARGUMENT", "Range ($a1) exceeds grid limits. Max rows: ${tab.rowCount}, max columns: ${tab.columnCount}")
            Triple(tab, row to column, values)
        }
        for ((tab, at, values) in writes) {
            val (row, column) = at
            while (tab.grid.size <= row) tab.grid += mutableListOf<String>()
            val r = tab.grid[row]
            values.forEachIndexed { i, v ->
                while (r.size <= column + i) r += ""
                val header = tab.grid[0].getOrNull(column + i)
                r[column + i] = tab.dateFormats[header]?.let { format -> enteredDate(v)?.format(DateTimeFormatter.ofPattern(format, Locale.ENGLISH)) } ?: v
                tab.formulas.remove(row to column + i)
            }
        }
        return ok(buildJsonObject { put("totalUpdatedCells", writes.sumOf { it.third.size }) })
    }

    private fun enteredDate(text: String) = runCatching { LocalDate.parse(text) }.getOrNull()

    private fun structureUpdate(sheet: Spreadsheet, body: JsonObject): MockResponse {
        for (request in body["requests"]!!.jsonArray.map { it.jsonObject }) {
            request["deleteDimension"]?.jsonObject?.get("range")?.jsonObject?.let { range ->
                val tab = sheet.tabs.first { it.sheetId == range["sheetId"]!!.jsonPrimitive.int }
                val start = range["startIndex"]!!.jsonPrimitive.int; val end = range["endIndex"]!!.jsonPrimitive.int
                repeat(end - start) { if (start < tab.grid.size) tab.grid.removeAt(start) }
                tab.rowCount -= end - start
            }
            request["updateSheetProperties"]?.jsonObject?.let { update ->
                val properties = update["properties"]!!.jsonObject
                val tab = sheet.tabs.first { it.sheetId == properties["sheetId"]!!.jsonPrimitive.int }
                properties["gridProperties"]?.jsonObject?.let { grid ->
                    grid["rowCount"]?.jsonPrimitive?.int?.let { tab.rowCount = it }
                    grid["columnCount"]?.jsonPrimitive?.int?.let { tab.columnCount = it }
                }
            }
        }
        return ok(buildJsonObject { put("replies", JsonArray(emptyList())) })
    }

    private fun ok(body: JsonObject) = MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body.toString())
    private fun error(code: Int, status: String, message: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json")
        .setBody(buildJsonObject { putJsonObject("error") { put("code", code); put("message", message); put("status", status) } }.toString())
}
