package dev.stillday.app.ui

import dev.stillday.domain.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class PlannerNavigationTest {
    @Test fun deletedRecordsCloseTheirPagesAndEverythingOpenedFromThemInEveryTab() {
        val data = Snapshot(semesters = listOf(Semester("s", "Semester 7", "2026-10-01", "2027-03-01")),
            courses = listOf(Course("c", "s", "Math")), projects = listOf(Project("p", "App", "2027-01-01")))
        val nav = PlannerNavigation().selectTab("Projects").navigate("project:p")
            .selectTab("University").navigate("semester:s").navigate("course:c").navigate("chapter:gone").navigate("class:o")
        assertSame(nav.histories, nav.prune { true }.histories)
        val pruned = nav.prune { routeExists(it, data) }
        assertEquals(listOf("University", "semester:s", "course:c"), pruned.stack)
        assertEquals(listOf("Projects", "project:p"), pruned.histories.getValue("Projects"))
        val noCourse = data.copy(courses = emptyList(), projects = emptyList())
        val again = nav.prune { routeExists(it, noCourse) }
        assertEquals(listOf("University", "semester:s"), again.stack)
        assertEquals(listOf("Projects"), again.histories.getValue("Projects"))
        assertEquals("University", again.selectedTab)
    }
    @Test fun pagesThatAreNotAboutOneRecordAlwaysExist() {
        listOf("Today", "Settings", "Ops", "ops:row", "ops-tab:t", OPS_SETTINGS, "work-slot:2026-11-12:work:x", "Notifications")
            .forEach { assertTrue(it, routeExists(it, Snapshot())) }
        listOf("semester:x", "course:x", "chapter:x", "assessment:x", "experiment:x", "class:x", "assignment:x", "project:x", "exam-period:x")
            .forEach { assertFalse(it, routeExists(it, Snapshot())) }
    }
    @Test fun courseAttendanceBackReturnsThroughEveryActualParent() {
        var nav = PlannerNavigation().selectTab("University").navigate("semester:s").navigate("course:c").navigate("class:o")
        listOf("course:c", "semester:s", "University", "Today").forEach { expected -> nav = nav.back(); assertEquals(expected, nav.route) }
        assertFalse(nav.canGoBack)
    }
    @Test fun settingsAndCalendarPreserveTheScreenThatOpenedThem() {
        val course = PlannerNavigation().selectTab("University").navigate("semester:s").navigate("course:c")
        assertEquals(course, course.navigate("Settings").back())
        assertEquals("Today", PlannerNavigation().navigate("Calendar").back().route)
        assertEquals("Calendar", PlannerNavigation().navigate("Calendar").navigate("class:o").back().route)
    }
    @Test fun switchingMainTabsRetainsTheirIndependentHistories() {
        val nav = PlannerNavigation().selectTab("University").navigate("semester:s").navigate("course:c")
            .selectTab("Projects").navigate("project:p")
        assertEquals("course:c", nav.selectTab("University").route)
        assertEquals("project:p", nav.selectTab("University").selectTab("Projects").route)
        assertEquals("Projects", nav.selectTab("Projects").route)
    }
    @Test fun chapterAssessmentAndAssignmentDetailsPopToTheSameCourse() {
        val parent = PlannerNavigation().selectTab("University").navigate("semester:s").navigate("course:c")
        listOf("chapter:ch", "assessment:a", "assignment:work").forEach { assertEquals(parent, parent.navigate(it).back()) }
    }
    @Test fun externalLinksHaveSensibleRootsAndOpeningTheSamePageDoesNotDuplicateIt() {
        assertEquals("Today", PlannerNavigation.start("Calendar").back().route)
        assertEquals("Projects", PlannerNavigation.start("project:p").back().route)
        assertEquals("Today", PlannerNavigation.start("class:o").back().route)
        val settings = PlannerNavigation.start("Settings")
        assertEquals(settings, settings.navigate("Settings"))
    }
    @Test fun completeNavigationStateRoundTripsForActivityAndProcessRestoration() {
        val nav = PlannerNavigation().selectTab("University").navigate("semester:s").navigate("course:c").navigate("class:o")
            .selectTab("Projects").navigate("project:p").navigate("Settings")
        val restored = Json.decodeFromString<PlannerNavigation>(Json.encodeToString(nav))
        assertEquals(nav, restored)
        assertEquals("project:p", restored.back().route)
        assertEquals("class:o", restored.selectTab("University").route)
    }
    @Test fun opsLinksOpenInTheOpsTabAndBackReturnsThroughIt() {
        listOf("ops:row", "ops-tab:sheet:1", OPS_SETTINGS).forEach { route ->
            val nav = PlannerNavigation.start(route)
            assertEquals("Ops", nav.selectedTab)
            assertEquals(route, nav.route)
            assertEquals("Ops", nav.back().route)
            assertEquals("Today", nav.back().back().route)
        }
        assertEquals("Ops", PlannerNavigation.start("Ops").route)
        assertTrue(PlannerNavigation.isOpsRoute("ops:r") && PlannerNavigation.isOpsRoute("ops-tab:t") && !PlannerNavigation.isOpsRoute("project:p"))
    }
    @Test fun opsIsTheLastTabWithItsOwnHistory() {
        assertEquals("Ops", PlannerNavigation.tabs.last())
        val nav = PlannerNavigation().selectTab("Ops").navigate("ops-tab:t").navigate("ops:r").selectTab("Life")
        assertEquals("ops:r", nav.selectTab("Ops").route)
        assertEquals("Ops", nav.selectTab("Ops").selectTab("Ops").route)
        assertEquals("ops-tab:t", nav.selectTab("Ops").back().route)
    }
    @Test fun aHistorySavedBeforeTheOpsTabExistedStillOpensIt() {
        val old = Json.decodeFromString<PlannerNavigation>("""{"selectedTab":"Life","histories":{"Today":["Today"],"Life":["Life"]}}""")
        val ops = old.selectTab("Ops")
        assertEquals("Ops", ops.route)
        assertEquals("ops:r", ops.navigate("ops:r").route)
        assertEquals("Ops", ops.navigate("ops:r").back().route)
    }
    @Test fun tabLabelsShortenThenShrinkInsteadOfBeingCutOff() {
        val width: (String) -> Float = { it.length * 10f }
        assertEquals("University" to 1f, tabLabel("University", 100f, width))
        assertEquals("Courses" to 1f, tabLabel("University", 80f, width))
        assertEquals("Courses", tabLabel("University", 56f, width).first)
        assertEquals(0.8f, tabLabel("University", 56f, width).second, 0.001f)
        assertEquals("Projects", tabLabel("Projects", 64f, width).first)
        assertEquals(0.6f, tabLabel("Projects", 10f, width).second, 0.001f)
    }
}
