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

    @Test fun sheetLinksAndBareIdsAreAccepted() {
        assertEquals("1dq7mhXVKw3PlDykjiN0byTIMHnslnHhtfjG9SgfrGk8",
            spreadsheetIdFrom("https://docs.google.com/spreadsheets/d/1dq7mhXVKw3PlDykjiN0byTIMHnslnHhtfjG9SgfrGk8/edit?usp=sharing"))
        assertEquals("1dq7mhXVKw3PlDykjiN0byTIMHnslnHhtfjG9SgfrGk8", spreadsheetIdFrom(" 1dq7mhXVKw3PlDykjiN0byTIMHnslnHhtfjG9SgfrGk8 "))
        assertNull(spreadsheetIdFrom("https://example.org/not-a-sheet"))
    }
}
