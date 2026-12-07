package dev.stillday.app

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.stillday.app.data.DemoData
import dev.stillday.domain.*
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.junit.Assert.assertTrue

@RunWith(AndroidJUnit4::class)
class CalendarViewsUiTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as StilldayApplication
    private val repo get() = app.repository
    private lateinit var day: LocalDate

    @Before fun setup() = runBlocking {
        repo.initialize()
        app.driveBackup.disconnect()
        repo.preferences { Preferences(timezone = "Asia/Dhaka", theme = ThemeChoice.AMOLED,
            onboardingComplete = true, reminderSetupDone = true, demoData = true) }
        day = repo.today().plusDays(1)
        val demo = DemoData.create(day)
        val rows = demo.occurrences.filterNot { it.originalDate == day.toString() }
        fun lesson(id: String, course: String, schedule: String, starts: Int, ends: Int, room: String): Occurrence {
            val start = day.atStartOfDay().plusMinutes(starts.toLong())
            return Occurrence(id, course, schedule, day.toString(), start.toString(),
                day.atStartOfDay().plusMinutes(ends.toLong()).toString(), room, overridden = true)
        }
        repo.change {
            demo.copy(occurrences = rows + listOf(
                lesson("calendar-math", "demo-math", "demo-slot-1", 480, 555, "Room 606"),
                lesson("calendar-circuits", "demo-circuits", "demo-slot-2", 630, 705, "Room 411"),
                lesson("calendar-lab", "demo-lab", "demo-slot-3", 870, 960, "Lab 204")),
                todos = demo.todos.map { if (it.id == "demo-todo3") it.copy(plannedDate = day.toString()) else it },
                assignments = demo.assignments.map { it.copy(dueAt = day.atTime(11, 15).toString()) },
                assessments = demo.assessments.map { it.copy(at = day.atTime(10, 45).toString(), durationMinutes = 30) })
        }
    }

    private fun openCalendar() {
        rule.waitUntil(15000) { rule.onAllNodesWithContentDescription("Open calendar").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("Open calendar").performClick()
    }

    private fun text(label: String) = rule.onNodeWithText(label)

    @Test fun monthOpensFirstAndDayShowsGapsWithDetailsAndSuggestedWorkToggle() {
        openCalendar()
        text("Month").assertIsSelected()
        rule.onNodeWithContentDescription("Calendar filter: Overview").assertIsSelected()
        rule.onNode(hasTestTag("calendar-date-$day") and hasText("Quiz · Differential equations")).performScrollTo().assertIsDisplayed()
        val captureSuffix = if (rule.activity.resources.configuration.fontScale > 1.3f) "-large" else ""
        screenshot("month$captureSuffix")
        rule.onNodeWithTag("calendar-date-$day").performScrollTo().performClick()
        text("Day").assertIsSelected()
        val suggestionSwitch = rule.onNodeWithContentDescription("Show suggested work")
        suggestionSwitch.assertIsOff()
        val lesson = rule.onNode(hasText("Engineering Mathematics") and hasText("08:00–09:15"))
        lesson.performScrollTo().assertIsDisplayed()
        screenshot("day$captureSuffix")
        lesson.performClick()
        text("Attendance").assertExists()
        rule.onNodeWithContentDescription("Back").performClick()
        text("Day").assertIsSelected()
        lesson.assertIsDisplayed()
        text("Show all day").performClick()
        text("Sketch the home page").assertExists()
        text("Hide").performClick()
        suggestionSwitch.performClick()
        suggestionSwitch.assertIsOn()
        rule.onAllNodesWithContentDescription("Choose work for", substring = true).onFirst().assertExists()
        suggestionSwitch.performClick()
        rule.onAllNodesWithContentDescription("Choose work for", substring = true).assertCountEquals(0)
        text("Month").performClick()
        rule.onNodeWithContentDescription("Calendar filter: Overview").assertIsSelected()
    }

    @Test fun monthNavigationCrossesYearBoundary() {
        openCalendar()
        val monthFormat = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)
        val thisMonth = repo.today().withDayOfMonth(1)
        text(thisMonth.format(monthFormat)).assertExists()
        rule.onNodeWithContentDescription("Next month").performClick()
        text(thisMonth.plusMonths(1).format(monthFormat)).assertExists()
        rule.onNodeWithContentDescription("Previous month").performClick()
        text(thisMonth.format(monthFormat)).assertExists()
    }

    @Test fun semesterAndQuickQuizShowTheSameAlphabeticalCourseOrder() {
        rule.waitUntil(15000) { rule.onAllNodesWithContentDescription("Open calendar").fetchSemanticsNodes().isNotEmpty() }
        val inOrder = listOf("Circuits Lab", "Electrical Circuits", "Engineering Mathematics")
        text("University").performClick()
        text("Semester 3").performClick()
        assertTrue(inOrder.map { text(it).fetchSemanticsNode().positionInRoot.y }.zipWithNext().all { (a, b) -> a < b })
        text("Today").performClick()
        rule.onNodeWithContentDescription("Quick add quiz").performClick()
        text("Course").performClick()
        val positions = inOrder.map { course ->
            rule.onAllNodesWithText(course).onLast().fetchSemanticsNode().positionInRoot.y
        }
        assertTrue(positions.zipWithNext().all { (a, b) -> a < b })
    }

    private fun screenshot(name: String) {
        rule.waitForIdle()
        android.os.SystemClock.sleep(250)
        val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        val folder = File(rule.activity.getExternalFilesDir(null), "calendar-views").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }
}
