package dev.stillday.domain

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoUnit
import java.util.Locale

/** What a linked tab holds, from its headers. Lists and logs stay reachable but are kept out of deadlines and the day. */
enum class OpsKind(val label: String) {
    PHD("PhD"), JOB("Jobs"), COMPETITION("Competitions"), APPLICATION("Applications"), WATCH("Watch list"),
    LOG("Log"), REFERENCE("Lists"), OTHER("Other");
    val tracked get() = this in setOf(PHD, JOB, COMPETITION, APPLICATION, WATCH, OTHER)
}

/** Where an entry stands for you, from its status cell. */
enum class OpsStage(val label: String) {
    NEW("New"), SHORTLIST("Shortlisted"), ACTIVE("In progress"), SUCCESS("Done"), CLOSED("Closed");
    /** Shortlisted and in-progress entries reach Today, Calendar and reminders. */
    val tracked get() = this == SHORTLIST || this == ACTIVE
}

/** The columns of a tab that Ops understands, found by header name. Null when the tab has no such column. */
data class OpsColumns(val title: String?, val organisation: String?, val country: String?, val deadline: String?,
    val opens: String?, val start: String?, val status: String?, val external: String?, val priority: String?,
    val funding: String?, val pay: String?, val link: String?, val notes: String?, val nextAction: String?,
    val nextActionDate: String?, val category: String?)

/**
 * A date as a sheet gives it: one day, or a span when only the month, season or year is known ("Fall 2027" is
 * 1 Sep – 30 Nov 2027). [label] names a span the way people say it; it is null for one day.
 */
data class OpsDate(val start: LocalDate, val end: LocalDate = start, val label: String? = null) {
    val exact get() = start == end && label == null
    /** Over: even the last day of the span is before [today]. */
    fun passed(today: LocalDate) = end.isBefore(today)
    fun contains(day: LocalDate) = !day.isBefore(start) && !day.isAfter(end)
    /** Whether the span is one calendar month (or a part of one), so it sorts and groups with that month's dates. */
    val withinMonth get() = start.year == end.year && start.month == end.month
}

/** What an entry's key date is: its deadline, your next action, or (with no deadline) when it opens or starts. */
enum class OpsDateRole(val label: String) { DEADLINE("Deadline"), NEXT_ACTION("Next action"), OPENS("Opens"), STARTS("Starts") }

data class OpsKeyDate(val date: OpsDate, val role: OpsDateRole)

/**
 * One entry as Ops shows it. [due] is the deadline, exact or approximate ("Fall 2027"); [deadline] is set only for an
 * exact one, for reminders and the calendar. [deadlineText] is the cell as written ("Rolling", "Not stated").
 */
data class OpsItem(val row: OpsRow, val table: OpsTable, val kind: OpsKind, val title: String, val subtitle: String,
    val deadline: LocalDate?, val deadlineText: String, val stage: OpsStage, val status: String, val priority: String,
    val link: String?, val nextAction: String, val nextActionDate: LocalDate?, val tracked: Boolean,
    val due: OpsDate? = deadline?.let { OpsDate(it) }, val opens: OpsDate? = null, val starts: OpsDate? = null) {
    fun daysLeft(today: LocalDate): Long? = deadline?.let { ChronoUnit.DAYS.between(today, it) }
    val open get() = stage != OpsStage.SUCCESS && stage != OpsStage.CLOSED
}

/**
 * Reads dates as they appear in sheets: 2027-01-08, 08-Jan-2027, 8 Jan 2027, Jan 8, 2027, 08/01/2027 and sheet serial
 * numbers ([parse]); and, with [read], also the approximate ones trackers use: "September 2027", "Sep–Nov 2027",
 * "Fall 2027", "Early 2027", "Mid-January 2027", "Q3 2027", "2027".
 */
object OpsDates {
    private fun pattern(p: String): DateTimeFormatter = DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(p).toFormatter(Locale.ENGLISH)
    private val patterns = listOf("uuuu-M-d", "d-MMM-uuuu", "d MMM uuuu", "d MMM, uuuu", "MMM d, uuuu", "MMMM d, uuuu", "d MMMM uuuu",
        "d/M/uuuu", "uuuu/M/d").map(::pattern)
    /** Google Sheets counts days from 30 Dec 1899. */
    private val epoch = LocalDate.of(1899, 12, 30)

    fun parse(text: String?): LocalDate? {
        val value = text?.trim()?.removeSuffix(".")?.takeIf { it.isNotEmpty() } ?: return null
        value.toIntOrNull()?.takeIf { it in 36_526..73_051 }?.let { return epoch.plusDays(it.toLong()) } // 2000–2099
        val head = value.substringBefore(' ').takeIf { Regex("""\d{4}-\d{1,2}-\d{1,2}""").matches(it) } ?: value
        return patterns.firstNotNullOfOrNull { runCatching { LocalDate.parse(head, it) }.getOrNull() }
    }

    private const val MONTH = "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"
    private const val YEAR = "(20\\d{2})"
    private val monthNames = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val shortMonths = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    private fun month(word: String) = monthNames.indexOf(word.lowercase().take(3)) + 1
    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private val dashes = "\\s*(?:-|–|—|to|through|until|till)\\s*"

    private val dayMonthYear = rx("\\b(\\d{1,2})(?:st|nd|rd|th)?[\\s-]+$MONTH\\.?,?[\\s-]+$YEAR\\b")
    private val monthDayYear = rx("\\b$MONTH\\.?\\s+(\\d{1,2})(?:st|nd|rd|th)?,?\\s+$YEAR\\b")
    private val isoInText = rx("\\b$YEAR-(\\d{1,2})-(\\d{1,2})\\b")
    private val partOfMonth = rx("\\b(early|beginning of|start of|mid|middle of|late|end of)[\\s-]*$MONTH\\.?,?\\s+$YEAR\\b")
    private val monthRange = rx("\\b$MONTH\\.?$dashes$MONTH\\.?,?\\s+$YEAR\\b")
    private val monthYear = rx("\\b$MONTH\\.?,?\\s+$YEAR\\b")
    private val isoMonth = rx("\\b$YEAR-(\\d{1,2})\\b(?!-)")
    private val season = rx("\\b(spring|summer|fall|autumn|winter)(?:\\s+(?:semester|term|intake|session|cycle))?,?\\s+$YEAR\\b")
    private val yearSeason = rx("\\b$YEAR\\s+(spring|summer|fall|autumn|winter)\\b")
    private val quarterRange = rx("\\br?q([1-4])\\s*(?:/|-|–|or|to)\\s*r?q([1-4]),?\\s+$YEAR\\b")
    private val quarter = rx("\\br?q([1-4]),?\\s+$YEAR\\b")
    private val half = rx("\\bh([12]),?\\s+$YEAR\\b")
    private val partOfYear = rx("\\b(early|beginning of|start of|mid|middle of|late|end of)[\\s-]*$YEAR\\b")
    private val bareYear = rx("\\b$YEAR\\b")

    private fun span(start: LocalDate, end: LocalDate, label: String) = OpsDate(start, end, label)
    private fun monthSpan(year: Int, from: Int, to: Int = from): OpsDate? = runCatching {
        // "Nov–Jan 2028" runs from November of the year before.
        val start = LocalDate.of(if (to < from) year - 1 else year, from, 1)
        val end = LocalDate.of(year, to, 1).let { it.withDayOfMonth(it.lengthOfMonth()) }
        val label = if (from == to) "${shortMonths[from - 1]} $year" else "${shortMonths[from - 1]}–${shortMonths[to - 1]} $year"
        span(start, end, label)
    }.getOrNull()
    private fun day(year: String, month: Int, day: String): OpsDate? =
        runCatching { OpsDate(LocalDate.of(year.toInt(), month, day.toInt())) }.getOrNull()

    /** One reading of [text]: the first rule that matches, most precise first. */
    private fun readOne(text: String): OpsDate? {
        parse(text)?.let { return OpsDate(it) }
        dayMonthYear.find(text)?.let { m -> day(m.groupValues[3], month(m.groupValues[2]), m.groupValues[1])?.let { return it } }
        monthDayYear.find(text)?.let { m -> day(m.groupValues[3], month(m.groupValues[1]), m.groupValues[2])?.let { return it } }
        isoInText.find(text)?.let { m -> m.groupValues[2].toIntOrNull()?.let { mo -> day(m.groupValues[1], mo, m.groupValues[3])?.let { return it } } }
        partOfMonth.find(text)?.let { m ->
            val year = m.groupValues[3].toInt(); val mo = month(m.groupValues[2])
            val first = LocalDate.of(year, mo, 1); val last = first.withDayOfMonth(first.lengthOfMonth())
            val (word, start, end) = when (m.groupValues[1].lowercase().substringBefore(' ')) {
                "early", "beginning", "start" -> Triple("Early", first, first.withDayOfMonth(10))
                "mid", "middle" -> Triple("Mid", first.withDayOfMonth(11), first.withDayOfMonth(20))
                else -> Triple("Late", first.withDayOfMonth(21), last)
            }
            return span(start, end, "$word ${shortMonths[mo - 1]} $year")
        }
        monthRange.find(text)?.let { m -> monthSpan(m.groupValues[3].toInt(), month(m.groupValues[1]), month(m.groupValues[2]))?.let { return it } }
        monthYear.find(text)?.let { m -> monthSpan(m.groupValues[2].toInt(), month(m.groupValues[1]))?.let { return it } }
        isoMonth.find(text)?.let { m -> m.groupValues[2].toIntOrNull()?.takeIf { it in 1..12 }?.let { mo -> monthSpan(m.groupValues[1].toInt(), mo)?.let { return it } } }
        (season.find(text)?.let { it.groupValues[1] to it.groupValues[2] } ?: yearSeason.find(text)?.let { it.groupValues[2] to it.groupValues[1] })?.let { (name, y) ->
            val year = y.toInt()
            val word = name.lowercase().replaceFirstChar { it.uppercase() }
            val (from, to) = when (name.lowercase()) { "spring" -> 3 to 5; "summer" -> 6 to 8; "winter" -> 1 to 2; else -> 9 to 11 }
            return span(LocalDate.of(year, from, 1), LocalDate.of(year, to, 1).let { it.withDayOfMonth(it.lengthOfMonth()) }, "$word $year")
        }
        quarterRange.find(text)?.let { m ->
            val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt(); val year = m.groupValues[3].toInt()
            if (b >= a) return span(LocalDate.of(year, a * 3 - 2, 1), LocalDate.of(year, b * 3, 1).let { it.withDayOfMonth(it.lengthOfMonth()) }, "Q$a–Q$b $year")
        }
        quarter.find(text)?.let { m ->
            val q = m.groupValues[1].toInt(); val year = m.groupValues[2].toInt()
            return span(LocalDate.of(year, q * 3 - 2, 1), LocalDate.of(year, q * 3, 1).let { it.withDayOfMonth(it.lengthOfMonth()) }, "Q$q $year")
        }
        half.find(text)?.let { m ->
            val h = m.groupValues[1].toInt(); val year = m.groupValues[2].toInt()
            return span(LocalDate.of(year, if (h == 1) 1 else 7, 1), LocalDate.of(year, if (h == 1) 6 else 12, if (h == 1) 30 else 31), "H$h $year")
        }
        partOfYear.find(text)?.let { m ->
            val year = m.groupValues[2].toInt()
            return when (m.groupValues[1].lowercase().substringBefore(' ')) {
                "early", "beginning", "start" -> span(LocalDate.of(year, 1, 1), LocalDate.of(year, 4, 30), "Early $year")
                "mid", "middle" -> span(LocalDate.of(year, 5, 1), LocalDate.of(year, 8, 31), "Mid $year")
                else -> span(LocalDate.of(year, 9, 1), LocalDate.of(year, 12, 31), "Late $year")
            }
        }
        bareYear.find(text)?.let { m -> val year = m.groupValues[1].toInt(); return span(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31), "$year") }
        return null
    }

    /**
     * An exact or approximate date, or null for "Not stated", "Rolling" and the like. The text before a bracket is read
     * first, so "August 2027 (Fall 2027)" is August and "Sep–Nov 2027 (up to Jan 31, 2028)" is September to November.
     */
    fun read(text: String?): OpsDate? {
        val value = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val head = value.substringBefore('(').trim()
        return (if (head.isNotEmpty() && head != value) readOne(head) else null) ?: readOne(value)
    }
}

object OpsView {
    private fun find(headers: List<String>, vararg names: String): String? {
        val byName = headers.associateBy { it.trim().lowercase() }
        return names.firstNotNullOfOrNull { byName[it.lowercase()] }
    }

    fun columns(table: OpsTable): OpsColumns {
        val h = table.headers
        return OpsColumns(
            title = find(h, "Position Title", "Role Title", "Competition Name", "Programme / Role Name", "Title", "Name") ?: h.firstOrNull(),
            organisation = find(h, "University", "Employer", "Organizer", "Organiser", "Company", "Organisation", "Organization"),
            country = find(h, "Country", "Host Country", "Country / Region", "Location"),
            deadline = find(h, "Application Deadline", "Registration Deadline", "Expected Deadline", "Deadline", "Due Date"),
            opens = find(h, "Registration Opens", "Opening Date", "Expected Opening Date"),
            start = find(h, "Start Date", "Competition Start Date"),
            status = find(h, "My Application Status", "My Status", "Application Status", "Status"),
            external = find(h, "Registration Status", "Vacancy Status"),
            priority = find(h, "Fit Rating", "Research Fit", "Priority", "Fit"),
            funding = find(h, "Funding Type", "Employment Type", "Competition Format"),
            pay = find(h, "Stipend/Salary", "Salary / Compensation", "Prize / Awards", "Salary"),
            link = find(h, "Official Application URL", "Application URL", "Registration Link", "Job Posting URL", "Official Website",
                "Career Portal URL", "Source Link", "URL", "Link"),
            notes = find(h, "Notes", "Personal Notes"),
            nextAction = find(h, "Next Action"),
            nextActionDate = find(h, "Next Action Date"),
            category = find(h, "Engineering Category", "Category", "Research Area"))
    }

    fun kind(table: OpsTable): OpsKind {
        val h = table.headers.map { it.trim().lowercase() }.toSet()
        val title = table.title.lowercase()
        return when {
            "search date" in h || "discovery type" in h || "log" in title -> OpsKind.LOG
            "reference" in title || "lists" in title -> OpsKind.REFERENCE
            "competition name" in h -> OpsKind.COMPETITION
            "position title" in h || "supervisor" in h -> OpsKind.PHD
            "date applied" in h || "next action" in h -> OpsKind.APPLICATION
            "expected opening date" in h || "future" in title -> OpsKind.WATCH
            "employer" in h || "role title" in h -> OpsKind.JOB
            else -> OpsKind.OTHER
        }
    }

    /** Higher is more important: "High", "5 - Top Fit" or "4/5" from the trackers' fit and priority columns. */
    fun priorityScore(value: String): Int {
        val text = value.trim().lowercase()
        text.firstOrNull()?.digitToIntOrNull()?.let { return it.coerceIn(0, 9) }
        return when {
            text.startsWith("very high") || text.startsWith("excellent") || text.startsWith("top") -> 6
            text.startsWith("high") || text.startsWith("strong") -> 5
            text.startsWith("medium-high") || text.startsWith("medium high") -> 4
            text.startsWith("medium") || text.startsWith("moderate") || text.startsWith("good") -> 3
            text.startsWith("low") || text.startsWith("weak") -> 1
            else -> 0
        }
    }

    /** From the wording the three trackers use; anything unrecognised but filled in counts as in progress. */
    fun stage(status: String): OpsStage {
        val s = status.trim().lowercase()
        return when {
            s.isEmpty() || s in setOf("not applied", "not started", "new", "not announced", "upcoming", "open", "unverified") -> OpsStage.NEW
            s in setOf("considering", "interested", "shortlisted", "shortlist", "watching") -> OpsStage.SHORTLIST
            listOf("accepted", "offer", "won", "winner", "admitted", "hired").any { it in s } -> OpsStage.SUCCESS
            listOf("reject", "withdrawn", "not pursuing", "declined", "cancelled", "closed", "completed", "deadline passed", "expired").any { it in s } -> OpsStage.CLOSED
            else -> OpsStage.ACTIVE
        }
    }

    fun item(table: OpsTable, row: OpsRow, today: LocalDate): OpsItem {
        val c = columns(table)
        val kind = kind(table)
        val status = row[c.status]
        var stage = stage(status)
        val deadlineText = row[c.deadline]
        val due = OpsDates.read(deadlineText)
        val deadline = due?.takeIf { it.exact }?.start
        // Before you act on an entry, the organiser's status says whether it is still open ("Closed", "Deadline Passed").
        if (stage == OpsStage.NEW && stage(row[c.external]) == OpsStage.CLOSED) stage = OpsStage.CLOSED
        val priority = row[c.priority]
        val highPriority = priority.trim().lowercase().let { it == "high" || it.startsWith("5") }
        // A competition tracker has no status column of yours; high priority while registration is open stands in for it.
        val tracked = kind.tracked && (stage.tracked || (c.status == null && highPriority && stage == OpsStage.NEW &&
            stage(row[c.external]) != OpsStage.CLOSED && (deadline == null || !deadline.isBefore(today))))
        val title = row[c.title].ifBlank { row.cells.values.firstOrNull().orEmpty() }.ifBlank { "Untitled" }
        val subtitle = listOf(row[c.organisation], row[c.country]).filter { it.isNotBlank() }.joinToString(" · ")
        return OpsItem(row, table, kind, title, subtitle, deadline, deadlineText, stage, status, priority,
            row[c.link].trim().takeIf { it.startsWith("http://") || it.startsWith("https://") }, row[c.nextAction],
            OpsDates.parse(row[c.nextActionDate]), tracked, due, OpsDates.read(row[c.opens]), OpsDates.read(row[c.start]))
    }

    /**
     * The date that places an entry in a list: its deadline (even a passed one); without any deadline, when it opens or
     * (for competitions) starts, if that is still ahead. "Not stated" and "Rolling" give none.
     */
    fun timeline(item: OpsItem, today: LocalDate): OpsKeyDate? {
        item.due?.let { return OpsKeyDate(it, OpsDateRole.DEADLINE) }
        item.opens?.takeIf { !it.passed(today) }?.let { return OpsKeyDate(it, OpsDateRole.OPENS) }
        if (item.kind == OpsKind.COMPETITION) item.starts?.takeIf { !it.passed(today) }?.let { return OpsKeyDate(it, OpsDateRole.STARTS) }
        return null
    }

    /** The next date that needs you, from [today]: the entry's [timeline] date or its next action, whichever comes first. */
    fun keyDate(item: OpsItem, today: LocalDate): OpsKeyDate? = listOfNotNull(
        timeline(item, today)?.takeIf { !it.date.passed(today) },
        item.nextActionDate?.takeIf { !it.isBefore(today) }?.let { OpsKeyDate(OpsDate(it), OpsDateRole.NEXT_ACTION) })
        .minWithOrNull(compareBy({ it.date.start }, { it.role.ordinal }))

    /**
     * Entries whose dates matter: open ones in trackers (not logs or lists) with a date ahead, and those you shortlisted
     * or are applying to even without one. New entries whose deadline passed, or that have no date, stay in their lists.
     */
    fun watched(items: List<OpsItem>, today: LocalDate): List<OpsItem> =
        items.filter { it.open && it.kind.tracked && (it.tracked || keyDate(it, today) != null) }

    /**
     * Open entries with an exact key date from [today] to [days] ahead, soonest first; on the same day, the ones you
     * track and then higher priority first. For the Today card.
     */
    fun dueSoon(s: Snapshot, today: LocalDate, days: Long): List<Pair<OpsItem, OpsKeyDate>> = watched(items(s, today), today)
        .mapNotNull { item -> keyDate(item, today)?.takeIf { it.date.exact && !it.date.start.isAfter(today.plusDays(days)) }?.let { item to it } }
        .sortedWith(compareBy({ it.second.date.start }, { if (it.first.tracked) 0 else 1 }, { -priorityScore(it.first.priority) }, { it.first.title.lowercase() }))

    fun items(s: Snapshot, today: LocalDate): List<OpsItem> {
        val tables = s.opsTables.associateBy { it.id }
        return s.opsRows.mapNotNull { row -> tables[row.tableId]?.let { item(it, row, today) } }
            .sortedWith(compareBy({ it.table.spreadsheetTitle }, { it.table.position }, { it.row.position }))
    }

    /** Open, tracked entries with a deadline or next action from [today] to [days] ahead, soonest first. */
    fun upcoming(s: Snapshot, today: LocalDate, days: Long): List<OpsItem> = items(s, today)
        .filter { it.tracked && it.open && it.kind.tracked }
        .filter { item -> listOfNotNull(item.deadline, item.nextActionDate).any { !it.isBefore(today) && !it.isAfter(today.plusDays(days)) } }
        .sortedBy { item -> listOfNotNull(item.deadline, item.nextActionDate).filter { !it.isBefore(today) }.minOrNull() }

    /** Whether a column holds dates, for a date picker: its name says so and its filled cells read as dates. */
    fun isDateColumn(table: OpsTable, header: String, rows: List<OpsRow>): Boolean {
        val name = header.lowercase()
        if (listOf("date", "deadline", "opens", "verified", "discovered", "found").none { it in name }) return false
        val values = rows.filter { it.tableId == table.id }.mapNotNull { it.cells[header] }.take(30)
        return values.isEmpty() || values.count { OpsDates.parse(it) != null } * 2 >= values.size
    }
}
