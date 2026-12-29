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

    /** How a group of entries is drawn: due within a week, within three weeks, later, or nothing ahead. */
    enum class Tone { URGENT, SOON, LATER, QUIET }

    /** A titled run of entries, such as "This week" or "February 2027". */
    data class Group(val label: String, val tone: Tone, val items: List<OpsItem>)

    /** The finished stages share one filter. */
    enum class StageFilter(val label: String, val stages: Set<OpsStage>) {
        ALL("All", OpsStage.entries.toSet()), NEW("New", setOf(OpsStage.NEW)), SHORTLIST("Shortlisted", setOf(OpsStage.SHORTLIST)),
        ACTIVE("In progress", setOf(OpsStage.ACTIVE)), DONE("Done", setOf(OpsStage.SUCCESS, OpsStage.CLOSED))
    }

    const val THIS_WEEK = "This week"
    const val NEXT_TWO_WEEKS = "Next 2 weeks"
    const val NO_DATE = "No date yet"
    const val DEADLINE_PASSED = "Deadline passed"
    const val PASSED = "Passed"

    private val monthYear = DateTimeFormatter.ofPattern("MMMM uuuu", Locale.ENGLISH)

    /** The group a date falls in after the first three weeks: its month, or the span's own name ("Fall 2027"). */
    fun period(date: OpsDate): String = if (date.exact || date.withinMonth) date.start.format(monthYear) else date.label ?: date.start.format(monthYear)

    /**
     * The day that decides how soon a date is: the day itself, or the last day of a span, so "Early 2027" isn't due
     * this week just because it starts on 1 January.
     */
    private fun urgencyDay(date: OpsDate): LocalDate = if (date.exact) date.start else date.end

    /** The day an entry sorts on: a span already under way sorts on its last day, others on their first. */
    private fun sortDay(date: OpsDate, today: LocalDate): LocalDate = if (!date.exact && date.contains(today)) date.end else date.start

    private fun byDate(today: LocalDate, key: (OpsItem) -> OpsKeyDate?) = compareBy<OpsItem>(
        { key(it)?.date?.let { date -> sortDay(date, today) } ?: LocalDate.MAX }, { if (key(it)?.date?.exact == true) 0 else 1 }, { key(it)?.date?.end ?: LocalDate.MAX },
        { if (it.tracked) 0 else 1 }, { -OpsView.priorityScore(it.priority) }, { it.title.lowercase() })

    /**
     * Orders period groups by the month they start in; a month's own group comes before a span starting that month, so
     * "January 2027" is followed by "Early 2027", then "February 2027".
     */
    private fun periods(items: List<OpsItem>, key: (OpsItem) -> OpsDate, tone: (OpsDate) -> Tone, today: LocalDate,
        order: (OpsItem) -> OpsKeyDate?): List<Group> =
        items.groupBy { period(key(it)) }.map { (label, rows) ->
            val first = rows.minOf { key(it).start }
            val monthly = rows.any { key(it).exact || key(it).withinMonth }
            val sorted = rows.sortedWith(byDate(today, order))
            Triple(java.time.YearMonth.from(first), if (monthly) 0 else 1, Group(label, tone(key(sorted.first())), sorted))
        }.sortedWith(compareBy({ it.first }, { it.second })).map { it.third }

    /**
     * The Deadlines view: open entries with a date ahead (exact or approximate), by when it falls: this week, the next two
     * weeks, then month by month and span by span. Entries you track with nothing ahead come last.
     */
    fun deadlines(items: List<OpsItem>, today: LocalDate): List<Group> {
        val watched = OpsView.watched(items, today)
        val keys = watched.associateWith { OpsView.keyDate(it, today) }
        val key = { item: OpsItem -> keys[item] }
        val dated = watched.filter { keys[it] != null }
        val (near, later) = dated.partition { ChronoUnit.DAYS.between(today, urgencyDay(keys[it]!!.date)) < 21 }
        val (week, twoWeeks) = near.partition { ChronoUnit.DAYS.between(today, urgencyDay(keys[it]!!.date)) < 7 }
        val undated = watched.filter { keys[it] == null }
        val (passed, none) = undated.partition { it.due?.passed(today) == true }
        return buildList {
            if (week.isNotEmpty()) add(Group(THIS_WEEK, Tone.URGENT, week.sortedWith(byDate(today, key))))
            if (twoWeeks.isNotEmpty()) add(Group(NEXT_TWO_WEEKS, Tone.SOON, twoWeeks.sortedWith(byDate(today, key))))
            addAll(periods(later, { keys[it]!!.date }, { Tone.LATER }, today, key))
            if (none.isNotEmpty()) add(Group(NO_DATE, Tone.QUIET, none.sortedWith(byDate(today, key))))
            if (passed.isNotEmpty()) add(Group(DEADLINE_PASSED, Tone.QUIET, passed.sortedByDescending { it.due!!.end }))
        }
    }

    /**
     * A tracker's list, already filtered: month by month (or span by span) from the soonest date, then entries without a
     * date, then those whose date has passed, most recent first.
     */
    fun listGroups(items: List<OpsItem>, today: LocalDate): List<Group> {
        val timeline = items.associateWith { OpsView.timeline(it, today) }
        val key = { item: OpsItem -> timeline[item] }
        val (dated, undated) = items.partition { timeline[it] != null }
        val (passed, ahead) = dated.partition { timeline[it]!!.date.passed(today) }
        return buildList {
            addAll(periods(ahead, { timeline[it]!!.date }, { date ->
                val days = ChronoUnit.DAYS.between(today, urgencyDay(date))
                when { days < 7 -> Tone.URGENT; days < 21 -> Tone.SOON; else -> Tone.LATER }
            }, today, key))
            if (undated.isNotEmpty()) add(Group(NO_DATE, Tone.QUIET, undated.sortedWith(compareBy<OpsItem>(
                { if (it.tracked) 0 else 1 }, { -OpsView.priorityScore(it.priority) }, { it.row.position }))))
            if (passed.isNotEmpty()) add(Group(PASSED, Tone.QUIET, passed.sortedByDescending { timeline[it]!!.date.end }))
        }
    }

    /** Higher is more important: "High", "5 - Top Fit" or "4/5" from the trackers' fit and priority columns. */
    fun priorityScore(value: String): Int = OpsView.priorityScore(value)

    /** A flat list in [listGroups] order. */
    fun sorted(items: List<OpsItem>, today: LocalDate): List<OpsItem> = listGroups(items, today).flatMap { it.items }

    /** Case-insensitive match against every cell, so an organisation, country or note finds the entry. */
    fun matches(item: OpsItem, query: String): Boolean {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val text = (item.row.cells.values + item.title).joinToString(" ").lowercase()
        return words.all { it in text }
    }

    fun filter(items: List<OpsItem>, stage: StageFilter, query: String, today: LocalDate): List<OpsItem> =
        sorted(items.filter { it.stage in stage.stages && matches(it, query) }, today)

    /** The stage filters worth offering, with counts: All, plus each stage that has entries, when there are two or more. */
    fun stageFilters(items: List<OpsItem>): List<Pair<StageFilter, Int>> {
        val counts = StageFilter.entries.associateWith { filter -> items.count { it.stage in filter.stages } }
        val used = StageFilter.entries.filter { it != StageFilter.ALL && counts.getValue(it) > 0 }
        return if (used.size < 2) emptyList() else (listOf(StageFilter.ALL) + used).map { it to counts.getValue(it) }
    }

    /** The kind filters to offer: those with at least one tab, in [kindFilters] order. */
    fun kindsPresent(tables: List<OpsTable>): List<OpsKind> {
        val kinds = tables.map { OpsView.kind(it) }.toSet()
        return kindFilters.filter { it in kinds }
    }

    /** Tabs listed under More: logs, lists and anything Ops doesn't recognise. */
    fun moreTables(tables: List<OpsTable>): List<OpsTable> = tables.filter { OpsView.kind(it) !in kindFilters }
        .sortedWith(compareBy({ it.spreadsheetTitle }, { it.position }))

    /** The three numbers at the top of Ops: due within a week, being applied to, and shortlisted. */
    data class Overview(val thisWeek: Int, val applying: Int, val shortlisted: Int)

    fun overview(items: List<OpsItem>, today: LocalDate): Overview {
        val open = items.filter { it.open && it.kind.tracked }
        return Overview(deadlines(items, today).firstOrNull { it.label == THIS_WEEK }?.items?.size ?: 0,
            open.count { it.stage == OpsStage.ACTIVE }, open.count { it.stage == OpsStage.SHORTLIST })
    }

    private val dayMonth = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

    /** "8 Jan" within half a year of [today], else "8 Jan, 2028". */
    fun shortDate(date: LocalDate, today: LocalDate): String =
        if (kotlin.math.abs(ChronoUnit.DAYS.between(today, date)) <= 180) date.format(dayMonth) else DisplayDates.format(date)

    /** "8 Jan" for a day, the span's name otherwise ("Fall 2027"). */
    fun dateText(date: OpsDate, today: LocalDate): String = if (date.exact) shortDate(date.start, today) else date.label ?: shortDate(date.start, today)

    fun daysText(days: Long): String = when {
        days < 0 -> "Passed"
        days == 0L -> "Today"
        days == 1L -> "Tomorrow"
        else -> "$days days"
    }

    /** How far off a date is: "Today", "10 days", "Passed"; for a span "This month", "Now" or "in ~8 months". */
    fun relative(date: OpsDate, today: LocalDate): String {
        if (date.exact) return daysText(ChronoUnit.DAYS.between(today, date.start))
        if (date.passed(today)) return "Passed"
        if (date.contains(today)) return if (date.withinMonth) "This month" else "Now"
        val months = ChronoUnit.MONTHS.between(today.withDayOfMonth(1), date.start.withDayOfMonth(1))
        return when {
            ChronoUnit.DAYS.between(today, date.start) < 7 -> "Soon"
            months <= 1 -> "Next month"
            else -> "in ~$months months"
        }
    }

    /** The two lines of a row's date tile: "8" over "JAN", "Fall" over "2027", or a dash when there is no date. */
    fun tile(date: OpsDate?): Pair<String, String> = when {
        date == null -> "–" to ""
        date.exact -> date.start.dayOfMonth.toString() to date.start.month.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH).uppercase()
        else -> {
            val label = date.label ?: date.start.year.toString()
            val words = label.split(' ')
            if (words.size == 1) label to "" else words.dropLast(1).joinToString(" ") to words.last()
        }
    }

    /** "8 Jan · 10 days", "Fall 2027 · in ~8 months", "Passed", or the deadline as written ("Rolling"). Null without one. */
    fun deadlineLabel(item: OpsItem, today: LocalDate): String? {
        val due = item.due ?: return item.deadlineText.trim().ifEmpty { null }
        if (due.passed(today)) return if (due.exact) "Passed" else "${dateText(due, today)} · Passed"
        return "${dateText(due, today)} · ${relative(due, today)}"
    }

    /** The row's date line: the key date's role when it isn't the deadline, its date and how far off it is. */
    fun keyLabel(key: OpsKeyDate, today: LocalDate): String {
        val role = if (key.role == OpsDateRole.DEADLINE) "" else "${key.role.label} "
        return "$role${dateText(key.date, today)} · ${relative(key.date, today)}"
    }

    /** The date an entry's row shows: its key date in Deadlines, its list date elsewhere. */
    fun rowDate(item: OpsItem, today: LocalDate, deadlines: Boolean): OpsKeyDate? =
        if (deadlines) OpsView.keyDate(item, today) ?: OpsView.timeline(item, today) else OpsView.timeline(item, today)

    /** "Fit" for fit and rating columns, otherwise "Priority". */
    fun priorityName(header: String?): String = if (header?.lowercase()?.let { "fit" in it || "rating" in it } == true) "Fit" else "Priority"

    /**
     * A row's quiet third line: kind (in mixed lists), status once you've acted on the entry ("Not Applied" on every new
     * row would only be noise), and priority, joined by dots.
     */
    fun meta(item: OpsItem, showKind: Boolean): String = listOfNotNull(
        item.kind.label.takeIf { showKind },
        (item.status.trim().ifBlank { null } ?: item.stage.label).takeIf { item.stage != OpsStage.NEW },
        priorityText(item)
    ).joinToString(" · ")

    /** "Top Fit" from "5 - Top Fit"; "Fit: High" or "Priority: High" when the value doesn't name itself. */
    fun priorityText(item: OpsItem): String? {
        val value = item.priority.trim().replace(Regex("^\\d+\\s*[-–:]\\s*"), "").ifBlank { return null }
        val name = priorityName(OpsView.columns(item.table).priority)
        return if (name.lowercase() in value.lowercase()) value else "$name: $value"
    }

    /** A cell as the entry page shows it: dates in date columns as "1 Sep, 2027" (also sheet serial numbers), else as written. */
    fun displayValue(table: OpsTable, header: String, value: String, rows: List<OpsRow>): String {
        if (value.isBlank() || !OpsView.isDateColumn(table, header, rows)) return value
        return OpsDates.parse(value)?.let { DisplayDates.format(it) } ?: value
    }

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

    fun entries(count: Int) = if (count == 1) "1 entry" else "$count entries"

    /** Calendar items: the exact deadline and next action of each open, tracked entry. */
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
