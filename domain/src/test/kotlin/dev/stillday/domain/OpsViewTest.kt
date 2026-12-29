package dev.stillday.domain

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** Header rows as they appear in the three trackers; the content is made up. */
class OpsViewTest {
    private val phdHeaders = listOf("Date Found", "Position Title", "University", "Department", "Supervisor", "Country", "Research Area",
        "Research Fit", "Funding Type", "Stipend/Salary", "Tuition Coverage", "BSc Eligibility", "Master's Required", "Application Deadline",
        "Start Date", "English Requirements", "Official Application URL", "Application Status", "Notes")
    private val jobHeaders = listOf("Date Discovered", "Employer", "Role Title", "Engineering Category", "Country", "City / Region", "Work Mode",
        "Industry / Sector", "Employment Type", "Graduate Programme / Direct Entry", "Opening Date", "Application Deadline", "Salary / Compensation",
        "Degree / Eligibility Requirements", "International Applicants Eligible", "Visa Sponsorship", "Language Requirements", "Program Duration",
        "Source Platform", "Job Posting URL", "Application URL", "Date Verified", "Vacancy Status", "Fit Rating", "Key Skills / Tech Stack",
        "Contact / Recruiter", "My Application Status", "Personal Notes")
    private val competitionHeaders = listOf("Competition ID", "Competition Name", "Category", "Subcategory", "Organizer", "Host Country",
        "Competition Format", "Participation Mode", "Individual / Team", "International Eligibility", "Bangladesh Eligibility", "Registration Status",
        "Registration Opens", "Registration Deadline", "Competition Start Date", "Competition End Date", "Registration Fee", "Prize / Awards",
        "Official Website", "Registration Link", "Eligibility Requirements", "Competition Description", "Relevance to My Background", "Priority",
        "Last Verified", "Date Discovered", "Notes")
    private val today = LocalDate.of(2026, 12, 29)

    private fun table(title: String, headers: List<String>) = OpsTable("s:$title", "s", title.length, "Tracker", title, headers)

    @Test fun datesInEveryFormatTheTrackersUse() {
        assertEquals(LocalDate.of(2027, 1, 8), OpsDates.parse("2027-01-08"))
        assertEquals(LocalDate.of(2026, 9, 1), OpsDates.parse("01-Sep-2026"))
        assertEquals(LocalDate.of(2027, 9, 1), OpsDates.parse("46631"))
        assertEquals(LocalDate.of(2027, 1, 8), OpsDates.parse("8 Jan 2027"))
        assertEquals(LocalDate.of(2027, 1, 8), OpsDates.parse("Jan 8, 2027"))
        assertEquals(LocalDate.of(2027, 1, 8), OpsDates.parse("2027-01-08 23:59"))
        listOf("", "Not stated", "Fall 2027", "Early 2027", "Rolling", "42").forEach { assertNull(it, OpsDates.parse(it)) }
    }

    @Test fun eachTrackerIsRecognisedWithItsColumns() {
        val phd = table("Opportunities", phdHeaders)
        assertEquals(OpsKind.PHD, OpsView.kind(phd))
        OpsView.columns(phd).let {
            assertEquals("Position Title", it.title); assertEquals("University", it.organisation)
            assertEquals("Application Deadline", it.deadline); assertEquals("Application Status", it.status)
            assertEquals("Official Application URL", it.link); assertEquals("Research Fit", it.priority)
        }
        val jobs = table("Job Database", jobHeaders)
        assertEquals(OpsKind.JOB, OpsView.kind(jobs))
        OpsView.columns(jobs).let {
            assertEquals("Role Title", it.title); assertEquals("Employer", it.organisation)
            assertEquals("My Application Status", it.status); assertEquals("Vacancy Status", it.external)
            assertEquals("Application URL", it.link); assertEquals("Personal Notes", it.notes)
        }
        val competitions = table("Master Competition Tracker", competitionHeaders)
        assertEquals(OpsKind.COMPETITION, OpsView.kind(competitions))
        OpsView.columns(competitions).let {
            assertEquals("Competition Name", it.title); assertEquals("Registration Deadline", it.deadline)
            assertNull(it.status); assertEquals("Registration Status", it.external); assertEquals("Priority", it.priority)
        }
        assertEquals(OpsKind.APPLICATION, OpsView.kind(table("Application Tracker", listOf("Employer", "Role Title", "Country",
            "Application Deadline", "Date Applied", "Application Status", "Application URL", "Next Action", "Next Action Date"))))
        assertEquals(OpsKind.WATCH, OpsView.kind(table("Future Opportunities", listOf("Employer", "Programme / Role Name",
            "Country / Region", "Expected Opening Date", "Expected Deadline", "Engineering Category", "Career Portal URL", "Last Checked", "Status"))))
        assertEquals(OpsKind.LOG, OpsView.kind(table("Daily Discovery Log", listOf("Search Date", "Competition Name", "Competition ID",
            "Discovery Type", "What Changed", "Source Link", "Action Taken"))))
        assertEquals(OpsKind.REFERENCE, OpsView.kind(table("Reference Lists", listOf("Category", "Competition Format", "Priority"))))
    }

    @Test fun statusWordingFromTheTrackersMapsToStages() {
        mapOf("Not Applied" to OpsStage.NEW, "Not Started" to OpsStage.NEW, "" to OpsStage.NEW, "Considering" to OpsStage.SHORTLIST,
            "Contacted Supervisor" to OpsStage.ACTIVE, "Preparing Application" to OpsStage.ACTIVE, "Online Assessment" to OpsStage.ACTIVE,
            "Technical Interview" to OpsStage.ACTIVE, "Accepted" to OpsStage.SUCCESS, "Offer Received" to OpsStage.SUCCESS,
            "Rejected" to OpsStage.CLOSED, "Withdrawn" to OpsStage.CLOSED).forEach { (status, stage) -> assertEquals(status, stage, OpsView.stage(status)) }
    }

    @Test fun onlyShortlistedOrActiveEntriesAreTracked() {
        val phd = table("Opportunities", phdHeaders)
        fun row(status: String) = OpsRow(status, phd.id, mapOf("Position Title" to "PhD in CFD", "University" to "UCL", "Country" to "United Kingdom",
            "Application Deadline" to "2027-01-08", "Application Status" to status, "Official Application URL" to "https://example.org/phd"))
        val applied = OpsView.item(phd, row("Preparing Application"), today)
        assertTrue(applied.tracked)
        assertEquals("PhD in CFD", applied.title); assertEquals("UCL · United Kingdom", applied.subtitle)
        assertEquals(10L, applied.daysLeft(today)); assertEquals("https://example.org/phd", applied.link)
        assertFalse(OpsView.item(phd, row("Not Applied"), today).tracked)
        assertFalse(OpsView.item(phd, row("Rejected"), today).open)
    }

    @Test fun aHighPriorityOpenCompetitionIsTrackedWithoutAStatusColumn() {
        val competitions = table("Master Competition Tracker", competitionHeaders)
        fun row(priority: String, registration: String, deadline: String) = OpsRow(priority + registration, competitions.id,
            mapOf("Competition Name" to "SUAS 2027", "Priority" to priority, "Registration Status" to registration, "Registration Deadline" to deadline))
        assertTrue(OpsView.item(competitions, row("High", "Open", "01-Apr-2027"), today).tracked)
        assertFalse(OpsView.item(competitions, row("Medium", "Open", "01-Apr-2027"), today).tracked)
        assertFalse(OpsView.item(competitions, row("High", "Closed", "01-Apr-2027"), today).tracked)
        assertFalse(OpsView.item(competitions, row("High", "Open", "01-Dec-2026"), today).tracked)
    }

    @Test fun trackedDeadlinesBecomeRemindersAndUpcomingEntries() {
        val phd = table("Opportunities", phdHeaders)
        val rows = listOf(
            OpsRow("soon", phd.id, mapOf("Position Title" to "PhD soon", "Application Deadline" to "2027-01-08", "Application Status" to "Applied")),
            OpsRow("later", phd.id, mapOf("Position Title" to "PhD later", "Application Deadline" to "2027-06-01", "Application Status" to "Applied")),
            OpsRow("untracked", phd.id, mapOf("Position Title" to "PhD new", "Application Deadline" to "2027-01-05", "Application Status" to "Not Applied")))
        val data = Snapshot(opsTables = listOf(phd), opsRows = rows)
        assertEquals(listOf("soon"), OpsView.upcoming(data, today, 14).map { it.row.id })
        val reminders = ReminderPlanner.build(LocalDateTime.of(2026, 12, 29, 6, 0), data, Preferences(timezone = "Asia/Dhaka", notifications = true))
            .filter { it.category == ReminderCategory.OPS }
        assertEquals(listOf("ops:soon:deadline:7", "ops:soon:deadline:2", "ops:soon:deadline:0"), reminders.map { it.key })
        assertEquals(LocalDateTime.of(2027, 1, 1, 7, 0), reminders[0].at)
        assertEquals("ops:soon", reminders[0].route)
    }

    private fun span(text: String) = OpsDates.read(text)?.let { Triple(it.start.toString(), it.end.toString(), it.label) }

    /** The approximate dates in the trackers' date columns, as written there. */
    @Test fun approximateDatesReadAsSpansWithAPlainName() {
        assertEquals(Triple("2027-09-01", "2027-11-30", "Fall 2027"), span("Fall 2027"))
        assertEquals(Triple("2027-09-01", "2027-11-30", "Autumn 2027"), span("autumn 2027 intake"))
        assertEquals(Triple("2027-08-01", "2027-08-31", "Aug 2027"), span("August 2027 (Fall 2027)"))
        assertEquals(Triple("2027-09-01", "2027-11-30", "Sep–Nov 2027"), span("September–November 2027 (up to Jan 31, 2028)"))
        assertEquals(Triple("2027-07-01", "2027-12-31", "Q3–Q4 2027"), span("RQ3/RQ4 2027 or RQ1 2028"))
        assertEquals(Triple("2027-01-01", "2027-12-31", "2027"), span("According to agreement (2027)"))
        assertEquals(Triple("2027-01-01", "2027-04-30", "Early 2027"), span("Early 2027"))
        assertEquals(Triple("2027-09-01", "2027-09-30", "Sep 2027"), span("September 2027"))
        assertEquals(Triple("2027-09-01", "2027-09-30", "Sep 2027"), span("Sept. 2027"))
        assertEquals(Triple("2027-01-11", "2027-01-20", "Mid Jan 2027"), span("Mid-January 2027"))
        assertEquals(Triple("2027-02-21", "2027-02-28", "Late Feb 2027"), span("late Feb 2027"))
        assertEquals(Triple("2027-01-01", "2027-03-31", "Q1 2027"), span("Q1 2027"))
        assertEquals(Triple("2027-03-01", "2027-05-31", "Spring 2027"), span("2027 Spring"))
        assertEquals(Triple("2027-01-01", "2027-02-28", "Winter 2027"), span("Winter 2027"))
        assertEquals(Triple("2026-09-01", "2026-12-31", "Late 2026"), span("late 2026"))
        assertEquals(Triple("2027-07-01", "2027-12-31", "H2 2027"), span("H2 2027"))
        assertEquals(Triple("2027-11-01", "2028-01-31", "Nov–Jan 2028"), span("Nov - Jan 2028"))
        assertEquals(Triple("2027-09-01", "2027-09-30", "Sep 2027"), span("2027-09"))
        assertEquals(Triple("2028-02-01", "2028-02-29", "Feb 2028"), span("February 2028"))
    }

    @Test fun exactDatesInsideTextStayExactAndNonDatesGiveNothing() {
        listOf("By 15 March 2027 (expected)" to "2027-03-15", "Jan 31st, 2028" to "2028-01-31", "46631" to "2027-09-01",
            "01-Sep-2026" to "2026-09-01", "2027-01-08" to "2027-01-08", "closes 2027-02-14 at noon" to "2027-02-14").forEach { (text, day) ->
            val date = OpsDates.read(text)!!
            assertTrue(text, date.exact); assertEquals(text, day, date.start.toString())
        }
        listOf("", "  ", "Not stated", "Rolling", "TBA", "Varies", "42", "31 Feb 2027 maybe").forEach { assertNull(it, OpsDates.read(it)?.takeIf { d -> d.exact }) }
        listOf("", "Not stated", "Rolling", "TBA", "Open until filled").forEach { assertNull(it, OpsDates.read(it)) }
        // An impossible day falls back to its month rather than failing.
        assertEquals(Triple("2027-02-01", "2027-02-28", "Feb 2027"), span("31 Feb 2027 maybe"))
    }

    @Test fun spansKnowWhenTheyArePassedOrCurrent() {
        val fall = OpsDates.read("Fall 2027")!!
        assertFalse(fall.exact); assertFalse(fall.passed(today)); assertFalse(fall.withinMonth)
        val december = OpsDates.read("December 2026")!!
        assertTrue(december.contains(today)); assertTrue(december.withinMonth); assertFalse(december.passed(today))
        assertTrue(OpsDates.read("November 2026")!!.passed(today))
    }

    @Test fun approximateDeadlinesOrderEntriesButStayOutOfReminders() {
        val phd = table("Opportunities", phdHeaders)
        val item = OpsView.item(phd, OpsRow("a", phd.id, mapOf("Position Title" to "PhD", "Application Deadline" to "Fall 2027",
            "Start Date" to "46631", "Application Status" to "Shortlisted")), today)
        assertNull(item.deadline)
        assertEquals("Fall 2027", item.due!!.label)
        assertEquals(LocalDate.of(2027, 9, 1), item.starts!!.start)
        assertEquals(OpsDateRole.DEADLINE, OpsView.keyDate(item, today)!!.role)
        val data = Snapshot(opsTables = listOf(phd), opsRows = listOf(item.row))
        assertTrue(OpsView.upcoming(data, today, 400).isEmpty())
        assertTrue(ReminderPlanner.build(LocalDateTime.of(2026, 12, 29, 6, 0), data, Preferences(timezone = "Asia/Dhaka", notifications = true))
            .none { it.category == ReminderCategory.OPS })
    }

    @Test fun withoutADeadlineTheOpeningOrCompetitionStartIsTheKeyDate() {
        val watch = table("Future Opportunities", listOf("Employer", "Programme / Role Name", "Country / Region", "Expected Opening Date",
            "Expected Deadline", "Status"))
        fun watchItem(opens: String, deadline: String = "Not stated") = OpsView.item(watch, OpsRow(opens + deadline, watch.id, mapOf(
            "Employer" to "Airbus", "Programme / Role Name" to "AGGP 2028", "Expected Opening Date" to opens, "Expected Deadline" to deadline,
            "Status" to "Upcoming")), today)
        OpsView.keyDate(watchItem("Early 2027"), today)!!.let { assertEquals(OpsDateRole.OPENS, it.role); assertEquals("Early 2027", it.date.label) }
        assertEquals(OpsDateRole.DEADLINE, OpsView.keyDate(watchItem("2027-02-01", "2027-04-01"), today)!!.role)
        assertNull("an opening already behind us says nothing", OpsView.keyDate(watchItem("2026-12-01"), today))
        assertNull(OpsView.keyDate(watchItem("Not stated"), today))
        val competitions = table("Master Competition Tracker", competitionHeaders)
        val competition = OpsView.item(competitions, OpsRow("c", competitions.id, mapOf("Competition Name" to "Hackathon", "Registration Status" to "Upcoming",
            "Competition Start Date" to "16-Jan-2027")), today)
        assertEquals(OpsDateRole.STARTS, OpsView.keyDate(competition, today)!!.role)
        val phd = table("Opportunities", phdHeaders)
        val phdItem = OpsView.item(phd, OpsRow("p", phd.id, mapOf("Position Title" to "PhD", "Start Date" to "Fall 2027")), today)
        assertNull("a PhD's start isn't something to act on", OpsView.keyDate(phdItem, today))
    }

    @Test fun deadlinesWatchEveryOpenEntryWithADateAheadNotJustTrackedOnes() {
        val phd = table("Opportunities", phdHeaders)
        val jobs = table("Job Database", jobHeaders)
        val log = table("Daily Discovery Log", listOf("Search Date", "Competition Name", "Discovery Type", "Registration Deadline"))
        val items = listOf(
            OpsView.item(phd, OpsRow("phd-ahead", phd.id, mapOf("Position Title" to "A", "Application Deadline" to "2027-01-08", "Application Status" to "Not Applied")), today),
            OpsView.item(phd, OpsRow("phd-missed", phd.id, mapOf("Position Title" to "B", "Application Deadline" to "2026-12-20", "Application Status" to "Not Applied")), today),
            OpsView.item(phd, OpsRow("phd-applied", phd.id, mapOf("Position Title" to "C", "Application Deadline" to "2026-12-20", "Application Status" to "Applied")), today),
            OpsView.item(jobs, OpsRow("job-undated", jobs.id, mapOf("Role Title" to "D", "Application Deadline" to "Not stated", "Vacancy Status" to "Open")), today),
            OpsView.item(jobs, OpsRow("job-closed", jobs.id, mapOf("Role Title" to "E", "Application Deadline" to "2027-01-20", "Vacancy Status" to "Deadline Passed")), today),
            OpsView.item(jobs, OpsRow("job-applied-closed", jobs.id, mapOf("Role Title" to "F", "Application Deadline" to "2027-01-20",
                "Vacancy Status" to "Closed", "My Application Status" to "Applied")), today),
            OpsView.item(log, OpsRow("log", log.id, mapOf("Competition Name" to "G", "Registration Deadline" to "2027-01-08")), today))
        assertEquals(OpsStage.CLOSED, items[4].stage)
        assertEquals("your own application outlives the vacancy closing", OpsStage.ACTIVE, items[5].stage)
        assertEquals(listOf("phd-ahead", "phd-applied", "job-applied-closed"), OpsView.watched(items, today).map { it.row.id })
    }

    @Test fun dueSoonListsExactDatesInTheWeekTrackedFirstOnASharedDay() {
        val phd = table("Opportunities", phdHeaders)
        fun row(id: String, deadline: String, status: String = "Not Applied", fit: String = "") = OpsRow(id, phd.id,
            mapOf("Position Title" to id, "Application Deadline" to deadline, "Application Status" to status, "Research Fit" to fit))
        val data = Snapshot(opsTables = listOf(phd), opsRows = listOf(row("jan3-medium", "2027-01-03", fit = "Medium"),
            row("jan3-high", "2027-01-03", fit = "High"), row("jan3-tracked", "2027-01-03", "Shortlisted"), row("dec31", "2026-12-31"),
            row("jan20", "2027-01-20"), row("fall", "Fall 2027"), row("missed", "2026-12-01")))
        assertEquals(listOf("dec31", "jan3-tracked", "jan3-high", "jan3-medium"), OpsView.dueSoon(data, today, 7).map { it.first.row.id })
        assertTrue(OpsView.priorityScore("Medium-High") in (OpsView.priorityScore("Medium") + 1) until OpsView.priorityScore("High"))
    }

    @Test fun sheetLinksAndBareIdsAreAccepted() {
        assertEquals("1dq7mhXVKw3PlDykjiN0byTIMHnslnHhtfjG9SgfrGk8",
            spreadsheetIdFrom("https://docs.google.com/spreadsheets/d/1dq7mhXVKw3PlDykjiN0byTIMHnslnHhtfjG9SgfrGk8/edit?usp=sharing"))
        assertEquals("1dq7mhXVKw3PlDykjiN0byTIMHnslnHhtfjG9SgfrGk8", spreadsheetIdFrom(" 1dq7mhXVKw3PlDykjiN0byTIMHnslnHhtfjG9SgfrGk8 "))
        assertNull(spreadsheetIdFrom("https://example.org/not-a-sheet"))
    }
}
