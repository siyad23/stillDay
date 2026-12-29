package dev.stillday.app.ui

import dev.stillday.app.ops.OpsSyncPhase
import dev.stillday.domain.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class OpsModelTest {
    private val today = LocalDate.of(2026, 12, 29)
    private val phd = OpsTable("s:1", "s", 1, "PhD tracker", "Positions",
        listOf("Position Title", "University", "Country", "Research Fit", "Application Deadline", "Application Status", "Notes", "Next Action", "Next Action Date"))
    private val log = OpsTable("s:2", "s", 2, "PhD tracker", "Search Log", listOf("Search Date", "Query", "Results"), position = 1)
    private val jobs = OpsTable("j:1", "j", 1, "Jobs tracker", "Graduate roles", listOf("Role Title", "Employer", "Application Deadline", "My Application Status"))

    private fun row(id: String, status: String, deadline: String = "", fit: String = "", next: String = "", position: Int = 0) =
        OpsRow(id, phd.id, mapOf("Position Title" to "Position $id", "University" to "Uni", "Country" to "Norway",
            "Research Fit" to fit, "Application Deadline" to deadline, "Application Status" to status, "Next Action Date" to next)
            .filterValues { it.isNotEmpty() }, position)

    private fun items(vararg rows: OpsRow) = OpsView.items(Snapshot(opsTables = listOf(phd), opsRows = rows.toList()), today)

    private fun labels(groups: List<OpsModel.Group>) = groups.map { it.label to it.items.map { item -> item.row.id } }

    @Test fun deadlinesShowEveryOpenEntryAheadByWeekThenMonthThenSpan() {
        val groups = OpsModel.deadlines(items(
            row("march", "Not applied", "2027-03-01"),
            row("soon", "Considering", "2027-01-03"),
            row("today", "Preparing", "2026-12-29"),
            row("fortnight", "", "2027-01-10"),
            row("jan-late", "Not applied", "2027-01-25"),
            row("fall", "Not applied", "Fall 2027"),
            row("sep", "Not applied", "September 2027"),
            row("december", "Not applied", "December 2026"),
            row("early", "Not applied", "Early 2027"),
            row("rolling", "Shortlisted", "Rolling"),
            row("waiting", "Applied", "2026-12-01"),
            row("missed", "Not applied", "2026-12-01"),
            row("undated", "Not applied"),
            row("rejected", "Rejected", "2027-01-02")), today)
        assertEquals(listOf(
            OpsModel.THIS_WEEK to listOf("today", "december", "soon"),
            OpsModel.NEXT_TWO_WEEKS to listOf("fortnight"),
            "January 2027" to listOf("jan-late"),
            "Early 2027" to listOf("early"),
            "March 2027" to listOf("march"),
            "September 2027" to listOf("sep"),
            "Fall 2027" to listOf("fall"),
            OpsModel.NO_DATE to listOf("rolling"),
            OpsModel.DEADLINE_PASSED to listOf("waiting")), labels(groups))
        assertEquals(OpsModel.Tone.URGENT, groups[0].tone)
        assertEquals(OpsModel.Tone.LATER, groups[2].tone)
    }

    @Test fun aNextActionBeforeTheDeadlineIsTheKeyDate() {
        val item = items(row("a", "Applied", "2027-02-20", next = "2027-01-02")).single()
        val key = OpsView.keyDate(item, today)!!
        assertEquals(OpsDateRole.NEXT_ACTION, key.role)
        assertEquals("Next action 2 Jan · 4 days", OpsModel.keyLabel(key, today))
        assertEquals(OpsModel.THIS_WEEK, OpsModel.deadlines(listOf(item), today).single().label)
        assertEquals("20 Feb · 53 days", OpsModel.deadlineLabel(item, today))
        assertEquals(OpsDateRole.DEADLINE, OpsModel.rowDate(item, today, deadlines = false)!!.role)
    }

    @Test fun labelsAndTilesReadDateFirstForDaysAndSpans() {
        val (a, b, c, d, e) = items(row("a", "", "2027-01-08"), row("b", "", "2026-12-30"), row("c", "", "2026-12-20"),
            row("d", "", "Rolling"), row("e", "", "2027-09-01"))
        assertEquals("8 Jan · 10 days", OpsModel.deadlineLabel(a, today))
        assertEquals("30 Dec · Tomorrow", OpsModel.deadlineLabel(b, today))
        assertEquals("Passed", OpsModel.deadlineLabel(c, today))
        assertEquals("Rolling", OpsModel.deadlineLabel(d, today))
        assertEquals("1 Sep, 2027 · 246 days", OpsModel.deadlineLabel(e, today))
        assertNull(OpsModel.deadlineLabel(items(row("f", "")).single(), today))
        assertEquals("29 Dec · Today", OpsModel.deadlineLabel(items(row("g", "", "2026-12-29")).single(), today))
        assertEquals("Fall 2027 · in ~9 months", OpsModel.deadlineLabel(items(row("h", "", "Fall 2027")).single(), today))
        assertEquals("Nov 2026 · Passed", OpsModel.deadlineLabel(items(row("i", "", "November 2026")).single(), today))
        assertEquals("This month", OpsModel.relative(OpsDates.read("Dec 2026")!!, today))
        assertEquals("Now", OpsModel.relative(OpsDates.read("Late 2026")!!, today))
        assertEquals("Soon", OpsModel.relative(OpsDates.read("Early 2027")!!, today))
        assertEquals("Next month", OpsModel.relative(OpsDates.read("Late January 2027")!!, today))
        assertEquals("in ~2 months", OpsModel.relative(OpsDates.read("February 2027")!!, today))
        assertEquals("8" to "JAN", OpsModel.tile(OpsDates.read("2027-01-08")))
        assertEquals("Fall" to "2027", OpsModel.tile(OpsDates.read("Fall 2027")))
        assertEquals("Sep–Nov" to "2027", OpsModel.tile(OpsDates.read("September–November 2027")))
        assertEquals("Mid Jan" to "2027", OpsModel.tile(OpsDates.read("Mid-January 2027")))
        assertEquals("2027" to "", OpsModel.tile(OpsDates.read("2027")))
        assertEquals("–" to "", OpsModel.tile(null))
    }

    @Test fun tabListsGroupByMonthWithUndatedAndPassedLast() {
        val groups = OpsModel.listGroups(items(
            row("undated-high", "", fit = "High", position = 0),
            row("passed-old", "", "2026-10-01", position = 1),
            row("jan-low", "", "2027-01-08", fit = "Low", position = 2),
            row("jan-high", "", "2027-01-08", fit = "5 - Excellent", position = 3),
            row("dec", "", "2026-12-31", position = 4),
            row("passed-recent", "", "2026-12-20", position = 5),
            row("undated", "", position = 6),
            row("fall", "", "Fall 2027", position = 7),
            row("jan-fuzzy", "", "Mid January 2027", position = 8)), today)
        assertEquals(listOf("December 2026" to listOf("dec"), "January 2027" to listOf("jan-high", "jan-low", "jan-fuzzy"),
            "Fall 2027" to listOf("fall"), OpsModel.NO_DATE to listOf("undated-high", "undated"),
            OpsModel.PASSED to listOf("passed-recent", "passed-old")), labels(groups))
        assertEquals(listOf("dec", "jan-high", "jan-low", "jan-fuzzy", "fall", "undated-high", "undated", "passed-recent", "passed-old"),
            OpsModel.sorted(groups.flatMap { it.items }, today).map { it.row.id })
        assertEquals(OpsModel.Tone.URGENT, groups[0].tone)
    }

    @Test fun overviewCountsTheWeekAndWhereYouStand() {
        val overview = OpsModel.overview(items(row("a", "Applied", "2027-01-02"), row("b", "Shortlisted", "2027-02-02"),
            row("c", "Not applied", "2026-12-31"), row("d", "Rejected", "2027-01-01")), today)
        assertEquals(OpsModel.Overview(thisWeek = 2, applying = 1, shortlisted = 1), overview)
    }

    @Test fun rowMetaIsOneQuietLine() {
        val item = items(row("a", "Not applied", "2027-01-02", fit = "High")).single()
        assertEquals("PhD · Fit: High", OpsModel.meta(item, showKind = true))
        assertEquals("Fit: High", OpsModel.meta(item, showKind = false))
        assertEquals("Preparing · Fit: High", OpsModel.meta(items(row("p", "Preparing", fit = "High")).single(), showKind = false))
        val jobs = OpsTable("j:2", "j", 2, "Jobs", "Job Database", listOf("Role Title", "Fit Rating", "My Application Status"))
        val job = OpsView.item(jobs, OpsRow("j", jobs.id, mapOf("Role Title" to "Engineer", "Fit Rating" to "5 - Top Fit")), today)
        assertEquals("Top Fit", OpsModel.meta(job, showKind = false))
        val shortlisted = items(row("s", "", "2027-01-02")).single().copy(stage = OpsStage.SHORTLIST)
        assertEquals("Shortlisted", OpsModel.meta(shortlisted, showKind = false))
    }

    @Test fun entryDetailsShowSheetDatesReadably() {
        val table = OpsTable("s:9", "s", 9, "PhD", "Opportunities", listOf("Position Title", "Start Date", "Funding Type"))
        val rows = listOf(OpsRow("a", table.id, mapOf("Start Date" to "46631")), OpsRow("b", table.id, mapOf("Start Date" to "Fall 2027")))
        assertEquals("1 Sep, 2027", OpsModel.displayValue(table, "Start Date", "46631", rows))
        assertEquals("Fall 2027", OpsModel.displayValue(table, "Start Date", "Fall 2027", rows))
        assertEquals("46631", OpsModel.displayValue(table, "Funding Type", "46631", rows))
    }

    @Test fun stageFiltersAppearOnlyWhenTheyNarrowSomething() {
        assertTrue(OpsModel.stageFilters(items(row("a", "Not applied"), row("b", "Not applied"))).isEmpty())
        assertEquals(listOf(OpsModel.StageFilter.ALL to 3, OpsModel.StageFilter.NEW to 2, OpsModel.StageFilter.DONE to 1),
            OpsModel.stageFilters(items(row("a", "Not applied"), row("b", ""), row("c", "Rejected"))))
    }

    @Test fun priorityScoresUnderstandWordsAndRatings() {
        assertTrue(OpsModel.priorityScore("High") > OpsModel.priorityScore("Medium"))
        assertTrue(OpsModel.priorityScore("Medium") > OpsModel.priorityScore("Low"))
        assertTrue(OpsModel.priorityScore("5 - Excellent") > OpsModel.priorityScore("3 - Fair"))
        assertEquals(0, OpsModel.priorityScore(""))
        assertEquals("Fit", OpsModel.priorityName("Research Fit"))
        assertEquals("Fit", OpsModel.priorityName("Fit Rating"))
        assertEquals("Priority", OpsModel.priorityName("Priority"))
    }

    @Test fun stageFilterAndSearchNarrowTheList() {
        val list = items(row("a", "Shortlisted", "2027-01-08"), row("b", "Applied"), row("c", "Rejected"), row("d", "Accepted"),
            OpsRow("e", phd.id, mapOf("Position Title" to "Robotics PhD", "University" to "ETH Zurich", "Notes" to "ask about funding")))
        assertEquals(listOf("a"), OpsModel.filter(list, OpsModel.StageFilter.SHORTLIST, "", today).map { it.row.id })
        assertEquals(listOf("b"), OpsModel.filter(list, OpsModel.StageFilter.ACTIVE, "", today).map { it.row.id })
        assertEquals(setOf("c", "d"), OpsModel.filter(list, OpsModel.StageFilter.DONE, "", today).map { it.row.id }.toSet())
        assertEquals(listOf("e"), OpsModel.filter(list, OpsModel.StageFilter.ALL, "eth FUNDING", today).map { it.row.id })
        assertEquals(listOf("e"), OpsModel.filter(list, OpsModel.StageFilter.NEW, "robotics", today).map { it.row.id })
        assertEquals(5, OpsModel.filter(list, OpsModel.StageFilter.ALL, "  ", today).size)
    }

    @Test fun homeFiltersOfferPresentKindsAndListTheRestUnderMore() {
        assertEquals(listOf(OpsKind.PHD, OpsKind.JOB), OpsModel.kindsPresent(listOf(jobs, log, phd)))
        assertEquals(listOf(log), OpsModel.moreTables(listOf(jobs, log, phd)))
    }

    @Test fun calendarDatesCoverTrackedOpenEntriesOnly() {
        val dates = OpsModel.calendarDates(items(row("a", "Applied", "2027-01-08", next = "2027-01-02"), row("b", "Shortlisted", "2027-01-05", next = "2027-01-05"),
            row("c", "Not applied", "2027-01-04"), row("d", "Rejected", "2027-01-04")))
        assertEquals(listOf(Triple("a", "2027-01-08", false), Triple("a", "2027-01-02", true), Triple("b", "2027-01-05", false)),
            dates.map { Triple(it.first.row.id, it.second.toString(), it.third) })
    }

    @Test fun calendarShowsOpsEntriesAsAllDayDeadlinesThatOpenTheEntry() {
        val data = Snapshot(opsTables = listOf(phd), opsRows = listOf(row("a", "Applied", "2027-01-08", next = "2027-01-02"), row("c", "Not applied", "2027-01-08")))
        val calendar = CalendarEvents(data, Preferences(), today)
        val deadline = calendar.on(LocalDate.of(2027, 1, 8), setOf(CalendarGroup.TASKS)).single()
        assertEquals("ops:a", deadline.route)
        assertEquals(ActivityCategory.OPS, deadline.category)
        assertNull(deadline.start)
        assertEquals("Deadline · Uni · Norway", deadline.detail)
        assertEquals("ops:a", calendar.on(LocalDate.of(2027, 1, 2), setOf(CalendarGroup.TASKS)).single().route)
        assertTrue(calendar.on(LocalDate.of(2027, 1, 8), setOf(CalendarGroup.CLASSES, CalendarGroup.EXAMS)).isEmpty())
    }

    @Test fun editorOffersIsoDatesAndWritesOnlyWhatChanged() {
        val row = OpsRow("r", phd.id, mapOf("Position Title" to "A", "Application Deadline" to "08-Jan-2027", "Notes" to "x"))
        val initial = OpsModel.editorValues(phd, row, listOf(row))
        assertEquals("2027-01-08", initial["Application Deadline"])
        assertEquals("", initial["University"])
        assertTrue(OpsModel.changes(initial, initial, emptyList()).isEmpty())
        val edited = initial + mapOf("Notes" to "y", "University" to "Oslo ")
        assertEquals(mapOf("Notes" to "y", "University" to "Oslo "), OpsModel.changes(initial, edited, emptyList()))
        assertEquals(mapOf("University" to "Oslo "), OpsModel.changes(initial, edited, listOf("Notes")))
    }

    @Test fun syncLineAndNotesReadNaturally() {
        val now = LocalDate.of(2026, 12, 29).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals("Synced 2 min ago · me@example.com",
            OpsModel.syncLine(OpsSyncPhase.SYNCED, "me@example.com", null, now - 2 * 60_000, now, ZoneOffset.UTC))
        assertEquals("Synced just now", OpsModel.syncLine(OpsSyncPhase.IDLE, null, null, now - 10_000, now, ZoneOffset.UTC))
        assertEquals("Synced on 27 Dec, 2026", OpsModel.syncLine(OpsSyncPhase.SYNCED, null, null, now - 2 * 86_400_000L, now, ZoneOffset.UTC))
        assertEquals("Syncing…", OpsModel.syncLine(OpsSyncPhase.SYNCING, "me", null, null, now))
        assertEquals("Offline", OpsModel.syncLine(OpsSyncPhase.ERROR, "me", "Offline", null, now))
        assertEquals("Waiting to sync · me", OpsModel.syncLine(OpsSyncPhase.IDLE, "me", null, null, now))
        assertEquals("1 cell changed in both places; the sheet's value was kept.", OpsModel.conflictNote(1))
        assertEquals("3 cells changed in both places; the sheet's value was kept.", OpsModel.conflictNote(3))
        assertEquals("1 tab · 42 rows", OpsModel.spreadsheetSummary(1, 42))
    }
}
