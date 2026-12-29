package dev.stillday.app.ui

import dev.stillday.app.ops.OpsSyncPhase
import dev.stillday.domain.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** The plain rules behind the Ops screens: grouping, sorting, filtering and wording. Kept out of composables to test. */
object OpsModel {
    /** The kinds that get their own filter on the Ops home, in this order. Other tabs are listed under More. */
    val kindFilters = listOf(OpsKind.PHD, OpsKind.JOB, OpsKind.COMPETITION, OpsKind.APPLICATION, OpsKind.WATCH)

    /** Deadline windows, soonest first. Passed holds entries still open whose deadline is over and have nothing ahead. */
    enum class Window(val label: String) {
        THIS_WEEK("This week"), NEXT_TWO_WEEKS("Next 2 weeks"), LATER("Later"), NO_DATE("No fixed date"), PASSED("Deadline passed")
    }

    /** The finished stages share one filter. */
    enum class StageFilter(val label: String, val stages: Set<OpsStage>) {
        ALL("All", OpsStage.entries.toSet()), NEW("New", setOf(OpsStage.NEW)), SHORTLIST("Shortlisted", setOf(OpsStage.SHORTLIST)),
        ACTIVE("In progress", setOf(OpsStage.ACTIVE)), DONE("Done", setOf(OpsStage.SUCCESS, OpsStage.CLOSED))
    }

    /** The next date that needs you: the deadline or the next action, whichever comes first from [today]. */
    fun keyDate(item: OpsItem, today: LocalDate): LocalDate? =
        listOfNotNull(item.deadline, item.nextActionDate).filter { !it.isBefore(today) }.minOrNull()

    /** Whether [keyDate] is the next action rather than the deadline. */
    fun keyIsNextAction(item: OpsItem, today: LocalDate): Boolean {
        val key = keyDate(item, today) ?: return false
        return key == item.nextActionDate && key != item.deadline
    }

    fun window(item: OpsItem, today: LocalDate): Window {
        val key = keyDate(item, today) ?: return if (item.deadline != null) Window.PASSED else Window.NO_DATE
        val days = ChronoUnit.DAYS.between(today, key)
        return when {
            days < 7 -> Window.THIS_WEEK
            days < 21 -> Window.NEXT_TWO_WEEKS
            else -> Window.LATER
        }
    }

    /** Open, tracked entries by window, soonest first inside each; empty windows are left out. */
    fun deadlines(items: List<OpsItem>, today: LocalDate): List<Pair<Window, List<OpsItem>>> {
        val open = items.filter { it.tracked && it.open && it.kind.tracked }
        return open.groupBy { window(it, today) }.toSortedMap().map { (window, rows) ->
            window to rows.sortedWith(compareBy<OpsItem>({ keyDate(it, today) ?: it.deadline ?: LocalDate.MAX },
                { -priorityScore(it.priority) }, { it.title.lowercase() }))
        }
    }

    /** Higher is more important: "High", "5 - Excellent" or "4/5" from the trackers' fit and priority columns. */
    fun priorityScore(value: String): Int {
        val text = value.trim().lowercase()
        text.firstOrNull()?.digitToIntOrNull()?.let { return it.coerceIn(0, 9) }
        return when {
            text.startsWith("very high") || text.startsWith("excellent") || text.startsWith("top") -> 6
            text.startsWith("high") || text.startsWith("strong") -> 5
            text.startsWith("medium") || text.startsWith("moderate") || text.startsWith("good") -> 3
            text.startsWith("low") || text.startsWith("weak") -> 1
            else -> 0
        }
    }

    /**
     * A tab's list: by deadline, soonest first, then undated, then deadlines already passed (most recent first); higher
     * priority first on the same date.
     */
    fun sorted(items: List<OpsItem>, today: LocalDate): List<OpsItem> = items.sortedWith(
        compareBy<OpsItem>({ item -> item.deadline.let { when { it == null -> 1; it.isBefore(today) -> 2; else -> 0 } } },
            { item -> item.deadline?.let { if (it.isBefore(today)) -it.toEpochDay() else it.toEpochDay() } ?: 0L },
            { -priorityScore(it.priority) }, { it.row.position }))

    /** Case-insensitive match against every cell, so an organisation, country or note finds the entry. */
    fun matches(item: OpsItem, query: String): Boolean {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val text = (item.row.cells.values + item.title).joinToString(" ").lowercase()
        return words.all { it in text }
    }

    fun filter(items: List<OpsItem>, stage: StageFilter, query: String, today: LocalDate): List<OpsItem> =
        sorted(items.filter { it.stage in stage.stages && matches(it, query) }, today)

    /** The kind filters to offer: those with at least one tab, in [kindFilters] order. */
    fun kindsPresent(tables: List<OpsTable>): List<OpsKind> {
        val kinds = tables.map { OpsView.kind(it) }.toSet()
        return kindFilters.filter { it in kinds }
    }

    /** Tabs listed under More: logs, lists and anything Ops doesn't recognise. */
    fun moreTables(tables: List<OpsTable>): List<OpsTable> = tables.filter { OpsView.kind(it) !in kindFilters }
        .sortedWith(compareBy({ it.spreadsheetTitle }, { it.position }))

    private val dayMonth = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

    /** "8 Jan" within half a year of [today], else "8 Jan, 2028". */
    fun shortDate(date: LocalDate, today: LocalDate): String =
        if (kotlin.math.abs(ChronoUnit.DAYS.between(today, date)) <= 180) date.format(dayMonth) else DisplayDates.format(date)

    fun daysText(days: Long): String = when {
        days < 0 -> "Passed"
        days == 0L -> "Today"
        days == 1L -> "Tomorrow"
        else -> "$days days"
    }

    /** "8 Jan · 10 days", "Passed", or the deadline as written ("Rolling"). Null when the entry has no deadline. */
    fun deadlineLabel(item: OpsItem, today: LocalDate): String? {
        val deadline = item.deadline ?: return item.deadlineText.trim().ifEmpty { null }
        val days = ChronoUnit.DAYS.between(today, deadline)
        return if (days < 0) "Passed" else "${shortDate(deadline, today)} · ${daysText(days)}"
    }

    /** The label for [keyDate]: the deadline's, or the next action's date when that comes first. */
    fun keyLabel(item: OpsItem, today: LocalDate): String? {
        if (!keyIsNextAction(item, today)) return deadlineLabel(item, today)
        val date = item.nextActionDate!!
        return "${shortDate(date, today)} · ${daysText(ChronoUnit.DAYS.between(today, date))}"
    }

    /** "Fit" for fit and rating columns, otherwise "Priority". */
    fun priorityName(header: String?): String = if (header?.lowercase()?.let { "fit" in it || "rating" in it } == true) "Fit" else "Priority"

    /** The sync line on the Ops home. */
    fun syncLine(phase: OpsSyncPhase, account: String?, message: String?, lastSynced: Long?, now: Long,
        zone: ZoneId = ZoneId.systemDefault()): String {
        val who = account?.let { " · $it" }.orEmpty()
        return when (phase) {
            OpsSyncPhase.SIGNED_OUT -> "Google Sheets isn't connected"
            OpsSyncPhase.SYNCING -> "Syncing…"
            OpsSyncPhase.PAUSED -> "Sync paused · a spreadsheet needs your decision"
            OpsSyncPhase.ERROR -> message ?: "Ops couldn't reach Google Sheets. It will try again."
            else -> lastSynced?.let { "Synced ${ago(it, now, zone)}$who" } ?: "Waiting to sync$who"
        }
    }

    /** "just now", "2 min ago", "3 h ago", or the date. */
    fun ago(then: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val minutes = (now - then).coerceAtLeast(0) / 60_000
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min ago"
            minutes < 24 * 60 -> "${minutes / 60} h ago"
            else -> "on ${DisplayDates.format(Instant.ofEpochMilli(then).atZone(zone).toLocalDate())}"
        }
    }

    /** "1 cell changed in both places…" for the conflicts note. */
    fun conflictNote(count: Int): String =
        "${if (count == 1) "1 cell" else "$count cells"} changed in both places; the sheet's value was kept."

    /** "3 tabs · 42 rows" for a linked spreadsheet. */
    fun spreadsheetSummary(tables: Int, rows: Int): String =
        "${if (tables == 1) "1 tab" else "$tables tabs"} · ${if (rows == 1) "1 row" else "$rows rows"}"

    /** Calendar items: the deadline and next action of each open, tracked entry. */
    fun calendarDates(items: List<OpsItem>): List<Triple<OpsItem, LocalDate, Boolean>> = items
        .filter { it.tracked && it.open && it.kind.tracked }
        .flatMap { item ->
            listOfNotNull(item.deadline?.let { Triple(item, it, false) },
                item.nextActionDate?.takeIf { it != item.deadline }?.let { Triple(item, it, true) })
        }

    /**
     * The values the editor starts from: dates that read as dates become ISO so the date field can show and pick them.
     * Only fields changed from these are written, so an untouched date keeps the sheet's own format.
     */
    fun editorValues(table: OpsTable, row: OpsRow?, rows: List<OpsRow>): Map<String, String> = table.headers.associateWith { header ->
        val value = row?.get(header).orEmpty()
        if (OpsView.isDateColumn(table, header, rows)) OpsDates.parse(value)?.toString() ?: value else value
    }

    fun changes(initial: Map<String, String>, edited: Map<String, String>, readOnly: List<String>): Map<String, String> =
        edited.filter { (header, value) -> header !in readOnly && value.trim() != initial[header].orEmpty().trim() }
}
