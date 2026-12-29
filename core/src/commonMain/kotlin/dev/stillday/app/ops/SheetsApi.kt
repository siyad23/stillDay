package dev.stillday.app.ops

import dev.stillday.domain.OpsSheetSync
import dev.stillday.domain.SheetEdit
import dev.stillday.domain.SheetRead
import dev.stillday.domain.SheetTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

const val SHEETS_SCOPE = "https://www.googleapis.com/auth/spreadsheets"

/** Access tokens for the Sheets API, for the account Ops is connected to. */
interface OpsTokens {
    /** The connected Google account, or null when signed out. */
    val account: String?
    suspend fun token(): String
    suspend fun invalidate(token: String)
}

/** Google refused the token or the sign-in lacks spreadsheet access: the user must connect again. */
class OpsAuthException(message: String = "Connect Google Sheets again to keep Ops in sync.") : IOException(message)
/** The account may not open or edit this spreadsheet, or the Sheets API is off for the Cloud project. */
class OpsAccessException(message: String) : IOException(message)
/** Google is busy or rate limiting: try again later. */
class OpsRetryLaterException(message: String) : IOException(message)

/** A tab of a spreadsheet as its metadata describes it. */
data class TabInfo(val sheetId: Int, val title: String, val index: Int, val rowCount: Int, val columnCount: Int, val frozenRows: Int, val hidden: Boolean) {
    /** Tabs with a frozen header row are tables; dashboards and hidden helper tabs are left alone. */
    val synced get() = frozenRows >= 1 && !hidden
}
data class SpreadsheetInfo(val id: String, val title: String, val tabs: List<TabInfo>)

/** Dropdown choices and formula columns of a tab, read less often than its values. */
data class TabStructure(val headers: List<String>, val choices: Map<String, List<String>>, val readOnly: Set<String>)

/**
 * Google Sheets API v4, used as Ops's database. Reads ask only for the fields they use; writes enter values as a user
 * would type them (USER_ENTERED), so dates and numbers keep the sheet's formats.
 */
class SheetsApi(private val tokens: OpsTokens, private val client: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS).writeTimeout(45, TimeUnit.SECONDS)
    .followRedirects(false).build(), private val baseUrl: String = "https://sheets.googleapis.com/") {
    private val json = Json { ignoreUnknownKeys = true }
    private val type = "application/json; charset=utf-8".toMediaType()

    suspend fun info(spreadsheetId: String): SpreadsheetInfo {
        val body = get("v4/spreadsheets/$spreadsheetId", listOf("fields" to
            "properties.title,sheets.properties(sheetId,title,index,hidden,gridProperties(rowCount,columnCount,frozenRowCount))"))
        val tabs = body["sheets"]?.jsonArray.orEmpty().map { it.jsonObject["properties"]!!.jsonObject }.map { p ->
            val grid = p["gridProperties"]?.jsonObject
            TabInfo(p.int("sheetId"), p.text("title"), p.int("index"), grid?.int("rowCount") ?: 1000, grid?.int("columnCount") ?: 26,
                grid?.int("frozenRowCount") ?: 0, p["hidden"]?.jsonPrimitive?.booleanOrNull == true)
        }
        return SpreadsheetInfo(spreadsheetId, body["properties"]?.jsonObject?.text("title").orEmpty().ifBlank { "Spreadsheet" }, tabs)
    }

    /** Every synced tab's displayed values, as the plan needs them. [structures] supply choices and formula columns. */
    suspend fun values(info: SpreadsheetInfo, structures: Map<Int, TabStructure>): SheetRead {
        val tabs = info.tabs.filter { it.synced }
        val ranges = batchGet(info.id, tabs.map { range(it.title) }, "FORMATTED_VALUE")
        return SheetRead(info.id, info.title, tabs.zip(ranges).map { (tab, rows) ->
            val headers = rows.firstOrNull().orEmpty()
            val structure = structures[tab.sheetId]
            SheetTab(tab.sheetId, tab.title, headers, rows.drop(1), tab.rowCount, tab.columnCount,
                structure?.choices.orEmpty(), structure?.readOnly.orEmpty())
        }, info.tabs.filterNot { it.synced }.map { it.sheetId }.toSet())
    }

    /** Reads each synced tab's formulas and the dropdown rules of its first data row. */
    suspend fun structure(info: SpreadsheetInfo): Map<Int, TabStructure> {
        val tabs = info.tabs.filter { it.synced }
        if (tabs.isEmpty()) return emptyMap()
        val formulas = batchGet(info.id, tabs.map { range(it.title) }, "FORMULA")
        val validation = get("v4/spreadsheets/${info.id}", tabs.map { "ranges" to "${range(it.title)}!2:2" } +
            ("fields" to "sheets(properties.sheetId,data(rowData(values(dataValidation(condition(type,values(userEnteredValue)))))))"))
        val rules = validation["sheets"]?.jsonArray.orEmpty().associate { sheet ->
            val id = sheet.jsonObject["properties"]!!.jsonObject.int("sheetId")
            val cells = sheet.jsonObject["data"]?.jsonArray?.firstOrNull()?.jsonObject?.get("rowData")?.jsonArray?.firstOrNull()
                ?.jsonObject?.get("values")?.jsonArray.orEmpty()
            id to cells.map { it.jsonObject["dataValidation"]?.jsonObject?.get("condition")?.jsonObject }
        }
        return tabs.zip(formulas).associate { (tab, rows) ->
            val headers = rows.firstOrNull().orEmpty()
            val readOnly = headers.indices.filter { c -> rows.drop(1).any { it.getOrNull(c)?.startsWith("=") == true } }
                .mapNotNull { headers.getOrNull(it)?.trim()?.takeIf(String::isNotEmpty) }.toSet()
            val choices = rules[tab.sheetId].orEmpty().withIndex().mapNotNull { (c, condition) ->
                val header = headers.getOrNull(c)?.trim()?.takeIf { it.isNotEmpty() && !OpsSheetSync.isIdHeader(it) } ?: return@mapNotNull null
                choicesOf(info.id, condition)?.takeIf { it.isNotEmpty() }?.let { header to it }
            }.toMap()
            tab.sheetId to TabStructure(headers, choices, readOnly)
        }
    }

    private suspend fun choicesOf(spreadsheetId: String, condition: JsonObject?): List<String>? {
        val values = condition?.get("values")?.jsonArray.orEmpty().mapNotNull { it.jsonObject["userEnteredValue"]?.jsonPrimitive?.contentOrNull }
        return when (condition?.get("type")?.jsonPrimitive?.contentOrNull) {
            "ONE_OF_LIST" -> values
            // A list kept in another range, such as a Reference Lists tab: "='Reference Lists'!$D$2:$D$20".
            "ONE_OF_RANGE" -> values.firstOrNull()?.removePrefix("=")?.replace("$", "")?.let { range ->
                runCatching { batchGet(spreadsheetId, listOf(range), "FORMATTED_VALUE").single().flatten().map { it.trim() }.filter { it.isNotEmpty() }.distinct() }.getOrNull()
            }
            else -> null
        }
    }

    /** Applies a plan's edits: grows grids, writes values in one batch, then deletes rows (already ordered bottom-up). */
    suspend fun apply(spreadsheetId: String, edits: List<SheetEdit>) {
        if (edits.isEmpty()) return
        val grow = buildList {
            edits.filterIsInstance<SheetEdit.AddIdColumn>().filter { it.growTo != null }.forEach { add(growRequest(it.sheetId, "columnCount", it.growTo!!)) }
            edits.filterIsInstance<SheetEdit.AppendRow>().filter { it.growTo != null }.groupBy { it.sheetId }
                .forEach { (sheetId, rows) -> add(growRequest(sheetId, "rowCount", rows.maxOf { it.growTo!! })) }
        }
        if (grow.isNotEmpty()) batchUpdate(spreadsheetId, grow)

        val data = buildJsonArray {
            for (edit in edits) when (edit) {
                is SheetEdit.AddIdColumn -> add(valueRange(edit.tab, 0, edit.column, listOf(OpsSheetSync.ID_HEADER)))
                is SheetEdit.SetCells -> edit.cells.forEach { (column, value) -> add(valueRange(edit.tab, edit.row, column, listOf(value))) }
                is SheetEdit.AppendRow -> {
                    val last = edit.values.keys.maxOrNull() ?: continue
                    add(valueRange(edit.tab, edit.row, 0, (0..last).map { edit.values[it].orEmpty() }))
                }
                is SheetEdit.DeleteRow -> Unit
            }
        }
        if (data.isNotEmpty()) send("v4/spreadsheets/$spreadsheetId/values:batchUpdate",
            buildJsonObject { put("valueInputOption", "USER_ENTERED"); put("data", data) })

        val deletes = edits.filterIsInstance<SheetEdit.DeleteRow>().map { edit ->
            buildJsonObject { putJsonObject("deleteDimension") { putJsonObject("range") {
                put("sheetId", edit.sheetId); put("dimension", "ROWS"); put("startIndex", edit.row); put("endIndex", edit.row + 1)
            } } }
        }
        if (deletes.isNotEmpty()) batchUpdate(spreadsheetId, deletes)
    }

    private fun growRequest(sheetId: Int, field: String, size: Int) = buildJsonObject {
        putJsonObject("updateSheetProperties") {
            putJsonObject("properties") { put("sheetId", sheetId); putJsonObject("gridProperties") { put(field, size) } }
            put("fields", "gridProperties.$field")
        }
    }

    private fun valueRange(tab: String, row: Int, column: Int, values: List<String>) = buildJsonObject {
        put("range", "${range(tab)}!${columnName(column)}${row + 1}")
        put("majorDimension", "ROWS")
        putJsonArray("values") { addJsonArray { values.forEach { add(it) } } }
    }

    private suspend fun batchUpdate(spreadsheetId: String, requests: List<JsonObject>) =
        send("v4/spreadsheets/$spreadsheetId:batchUpdate", buildJsonObject { put("requests", JsonArray(requests)) })

    private suspend fun batchGet(spreadsheetId: String, ranges: List<String>, render: String): List<List<List<String>>> {
        if (ranges.isEmpty()) return emptyList()
        val body = get("v4/spreadsheets/$spreadsheetId/values:batchGet", ranges.map { "ranges" to it } +
            listOf("valueRenderOption" to render, "majorDimension" to "ROWS"))
        val result = body["valueRanges"]?.jsonArray.orEmpty().map { range ->
            range.jsonObject["values"]?.jsonArray.orEmpty().map { row -> row.jsonArray.map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() } }
        }
        if (result.size != ranges.size) throw IOException("Google Sheets returned ${result.size} of ${ranges.size} tabs. Try again.")
        return result
    }

    private suspend fun get(path: String, query: List<Pair<String, String>>): JsonObject {
        val url = (baseUrl + path).toHttpUrl().newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        return call { Request.Builder().url(url).get() }
    }

    private suspend fun send(path: String, body: JsonObject): JsonObject =
        call { Request.Builder().url(baseUrl + path).post(body.toString().toRequestBody(type)) }

    /** Retries once with a fresh token when Google refuses the cached one. */
    private suspend fun call(build: () -> Request.Builder): JsonObject {
        repeat(2) { attempt ->
            val token = tokens.token()
            val (code, text) = withContext(Dispatchers.IO) {
                client.newCall(build().header("Authorization", "Bearer $token").build()).execute().use { response ->
                    response.code to (response.body?.let { body ->
                        if (body.contentLength() > MAX_BYTES) throw IOException("The spreadsheet is too large for Ops.")
                        body.source().apply { request(MAX_BYTES + 1) }.buffer.let { if (it.size > MAX_BYTES) throw IOException("The spreadsheet is too large for Ops.") }
                        body.string()
                    }.orEmpty())
                }
            }
            if (code in 200..299) return runCatching { json.parseToJsonElement(text).jsonObject }.getOrElse { throw IOException("Google Sheets sent an unreadable reply.") }
            val error = runCatching { json.parseToJsonElement(text).jsonObject["error"]?.jsonObject }.getOrNull()
            val message = error?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty()
            val reason = error?.get("status")?.jsonPrimitive?.contentOrNull.orEmpty()
            when {
                code == 401 && attempt == 0 -> tokens.invalidate(token)
                code == 401 -> throw OpsAuthException()
                code == 403 && (reason == "PERMISSION_DENIED" && "has not been used" in message || "disabled" in message) ->
                    throw OpsAccessException("The Google Sheets API is off in your Google Cloud project. Turn it on (see the Sheets setup guide) and try again.")
                code == 403 && "insufficient" in message.lowercase() -> throw OpsAuthException("Stillday needs permission to edit your spreadsheets. Connect Google Sheets again and allow it.")
                code == 403 -> throw OpsAccessException("This Google account can't edit that spreadsheet. Share it with ${tokens.account ?: "your account"} as an editor.")
                code == 404 -> throw OpsAccessException("That spreadsheet wasn't found. Check the link, or whether it was deleted.")
                code == 429 || code >= 500 -> throw OpsRetryLaterException("Google Sheets is busy (HTTP $code). Ops will try again shortly.")
                else -> throw IOException("Google Sheets refused the request (HTTP $code${message.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()}).")
            }
        }
        throw OpsAuthException()
    }

    private fun JsonObject.int(key: String) = this[key]?.jsonPrimitive?.intOrNull ?: 0
    private fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.contentOrNull.orEmpty()

    companion object {
        /** A spreadsheet's values are a few hundred KB; this stops a runaway response. */
        const val MAX_BYTES = 16L * 1024 * 1024

        /** A tab name quoted for A1 notation: 'Job Database', with quotes doubled. */
        fun range(title: String) = "'" + title.replace("'", "''") + "'"

        /** 0 → A, 25 → Z, 26 → AA. */
        fun columnName(index: Int): String {
            var n = index + 1
            val out = StringBuilder()
            while (n > 0) { val r = (n - 1) % 26; out.insert(0, 'A' + r); n = (n - 1) / 26 }
            return out.toString()
        }
    }
}
