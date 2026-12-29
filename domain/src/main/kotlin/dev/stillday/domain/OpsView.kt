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

/** One entry as Ops shows it. [deadlineText] is the cell as written when it is not a date ("Rolling", "Fall 2027"). */
data class OpsItem(val row: OpsRow, val table: OpsTable, val kind: OpsKind, val title: String, val subtitle: String,
    val deadline: LocalDate?, val deadlineText: String, val stage: OpsStage, val status: String, val priority: String,
    val link: String?, val nextAction: String, val nextActionDate: LocalDate?, val tracked: Boolean) {
    fun daysLeft(today: LocalDate): Long? = deadline?.let { ChronoUnit.DAYS.between(today, it) }
    val open get() = stage != OpsStage.SUCCESS && stage != OpsStage.CLOSED
}

/** Reads dates as they appear in sheets: 2027-01-08, 08-Jan-2027, 8 Jan 2027, Jan 8, 2027, 08/01/2027 and sheet serial numbers. */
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
        val deadline = OpsDates.parse(deadlineText)
        // Without a status of your own, the organiser's status says whether an entry is still open.
        if (c.status == null && stage(row[c.external]) == OpsStage.CLOSED) stage = OpsStage.CLOSED
        val priority = row[c.priority]
        val highPriority = priority.trim().lowercase().let { it == "high" || it.startsWith("5") }
        // A competition tracker has no status column of yours; high priority while registration is open stands in for it.
        val tracked = kind.tracked && (stage.tracked || (c.status == null && highPriority && stage == OpsStage.NEW &&
            stage(row[c.external]) != OpsStage.CLOSED && (deadline == null || !deadline.isBefore(today))))
        val title = row[c.title].ifBlank { row.cells.values.firstOrNull().orEmpty() }.ifBlank { "Untitled" }
        val subtitle = listOf(row[c.organisation], row[c.country]).filter { it.isNotBlank() }.joinToString(" · ")
        return OpsItem(row, table, kind, title, subtitle, deadline, deadlineText, stage, status, priority,
            row[c.link].takeIf { it.startsWith("http://") || it.startsWith("https://") }, row[c.nextAction],
            OpsDates.parse(row[c.nextActionDate]), tracked)
    }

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
