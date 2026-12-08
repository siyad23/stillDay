package dev.stillday.app

import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.stillday.app.data.DemoData
import dev.stillday.domain.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class TodayGlanceUiTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as StilldayApplication
    private val repo get() = app.repository

    @Before fun prepare() = runBlocking {
        repo.initialize(); app.driveBackup.disconnect()
        repo.preferences { Preferences(timezone = "Asia/Dhaka", onboardingComplete = true, reminderSetupDone = true, demoData = true, theme = ThemeChoice.PAPER) }
        val now = repo.now().withSecond(0).withNano(0)
        val date = now.toLocalDate()
        val demo = DemoData.create(date)
        repo.change { demo.copy(
            occurrences = demo.occurrences.map { row ->
                when {
                    row.originalDate != date.toString() -> row
                    row.courseId == "demo-math" -> row.copy(start = now.minusMinutes(10).toString(),
                        end = now.plusMinutes(50).toString(), location = "Room 301", overridden = true)
                    else -> row.copy(cancelled = true)
                }
            } + Occurrence("glance-following", "demo-circuits", "demo-slot-2", date.plusDays(1).toString(),
                date.plusDays(1).atTime(14, 30).toString(), date.plusDays(1).atTime(15, 45).toString(), "Room 606"),
            periods = listOf(ExamPeriod("glance-mid", "demo-semester", "Midsemester", date.plusDays(4).toString(),
                date.plusDays(4).toString(), focusOverride = FocusOverride.OFF)),
            assessments = demo.assessments + Assessment("glance-exam", "demo-circuits", "Electrical Circuits · Midsemester",
                AssessmentKind.MIDSEMESTER, date.plusDays(4).atTime(9, 30).toString(), periodId = "glance-mid"),
            mealOverrides = listOf(MealOverride("glance-meal", date.toString(), "Lunch", MealAction.DIFFERENT,
                food = "Rice, chicken & vegetables", time = now.toLocalTime().toString()))) }
    }

    private fun text(value: String) = rule.onNodeWithText(value, substring = false)
    private fun tileText(tag: String, value: String) = rule.onNode(hasText(value) and hasTestTag(tag))
    private fun openHome() {
        rule.waitUntil(15_000) { rule.onAllNodesWithText("Class now", substring = false).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun back() = rule.onNodeWithContentDescription("Back").performClick()

    @Test fun amoledDashboardAndMainTabs() {
        runBlocking { repo.preferences { it.copy(theme = ThemeChoice.AMOLED) } }
        openHome()
        tileText("class-glance", "Room 301").assertIsDisplayed()
        val food = tileText("meal-glance", "Rice, chicken & vegetables")
        if (rule.activity.resources.configuration.fontScale <= 1.25f) food.assertIsDisplayed()
        else food.performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("following-class-glance-following").assert(hasText("14:30–15:45 · Room 606"))
        val exam = tileText("exam-glance", "Midsemester")
        exam.assert(hasText("Electrical Circuits") and hasText("09:30", substring = true))
        if (rule.activity.resources.configuration.fontScale <= 1.25f) {
            val classBounds = rule.onNodeWithTag("class-glance").fetchSemanticsNode().boundsInRoot
            val mealBounds = food.fetchSemanticsNode().boundsInRoot
            val examBounds = exam.fetchSemanticsNode().boundsInRoot
            assertTrue(classBounds.width > mealBounds.width && classBounds.width > examBounds.width)
            assertEquals(mealBounds.top, examBounds.top, 1f)
        }
        text("Today’s activity").assertExists()
        screenshot("amoled-today")
        for ((tab, heading) in listOf("University" to "Semesters", "Projects" to "All projects", "Life" to "Weekly hall menu")) {
            rule.onNode(hasText(tab) and isSelectable()).performClick()
            text(heading).assertExists()
            screenshot("amoled-${tab.lowercase()}")
        }
        rule.onNode(hasText("Today") and isSelectable()).performClick()
        rule.onNodeWithContentDescription("Open calendar").performClick()
        rule.onNodeWithContentDescription("Calendar filter: Overview").assertExists()
        screenshot("amoled-calendar")
        back()
        rule.onNodeWithContentDescription("Settings").performClick()
        text("AMOLED · true black").assertExists()
        screenshot("amoled-settings")
    }

    @Test fun amoledAtLargeTextKeepsBothGlanceTilesAndBottomNavigationReachable() {
        runBlocking { repo.preferences { it.copy(theme = ThemeChoice.AMOLED) } }
        openHome()
        tileText("class-glance", "Room 301").assertIsDisplayed()
        tileText("meal-glance", "Rice, chicken & vegetables").performScrollTo().assertIsDisplayed()
        tileText("exam-glance", "Midsemester").performScrollTo().assertIsDisplayed()
        rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true) and hasText("Today")).assertIsDisplayed()
        screenshot("amoled-large-text")
    }

    @Test fun currentClassRoomAndMealFitOnTodayAndDetailsLiveOnTheirOwnPages() {
        openHome()
        tileText("class-glance", "Room 301").assertIsDisplayed()
        text("Lunch now").assertIsDisplayed()
        tileText("meal-glance", "Rice, chicken & vegetables").assertIsDisplayed()
        text("Study progress").assertDoesNotExist()
        text("Everyday tasks").assertDoesNotExist()
        text("Your time").assertDoesNotExist()
        screenshot("today-glance-paper")
        runBlocking { repo.preferences { it.copy(theme = ThemeChoice.CHARCOAL) } }
        rule.waitForIdle(); screenshot("today-glance-charcoal")
        tileText("class-glance", "Room 301").performClick(); text("Attendance").assertExists(); back()
        rule.onNodeWithTag("following-class-glance-following").performScrollTo().performClick(); text("Attendance").assertExists(); back()
        tileText("exam-glance", "Midsemester").performScrollTo().performClick(); text("Syllabus checklist").assertExists(); back()
        text("Lunch now").performScrollTo().performClick(); text("Change one meal").assertExists(); text("Cancel").performClick()
        text("Day plan").performScrollTo().performClick(); text("Your time").assertExists(); back()
        text("Study").performScrollTo().performClick(); text("Study progress").assertExists(); back()
        text("Tasks").performScrollTo().performClick(); text("Everyday tasks").assertExists(); back()
        text("Class now").performScrollTo().assertIsDisplayed()
    }

    @Test fun recurringEditFromClassUpdatesFutureTimeAndRoomInCalendarAndKeepsAnOverride() {
        openHome(); tileText("class-glance", "Room 301").performClick()
        val today = repo.today()
        val ruleId = "demo-slot-1"
        val future = repo.state.value.data.occurrences.first { it.ruleId == ruleId && it.originalDate == today.plusWeeks(1).toString() }
        text("Edit recurring slot").performScrollTo().performClick()
        text("Start time").performScrollTo().performTextReplacement("11:25")
        text("Room / location for this slot").performScrollTo().performTextReplacement("Room 606")
        Espresso.closeSoftKeyboard()
        text("Save").performClick()
        rule.waitUntil(10_000) { repo.state.value.data.occurrences.any { it.id == future.id && it.location == "Room 606" } }
        assertEquals("${future.originalDate}T11:25", repo.state.value.data.occurrences.first { it.id == future.id }.start)
        assertEquals("Room 301", repo.state.value.data.occurrences.first { it.ruleId == ruleId && it.originalDate == today.toString() }.location)
        back(); rule.onNodeWithContentDescription("Open calendar").performClick()
        text("Week").performClick()
        text("Date").performTextReplacement(DisplayDates.format(today.plusWeeks(1)))
        Espresso.closeSoftKeyboard()
        rule.onNode(hasText("Engineering Mathematics") and hasText("11:25") and hasText("Room 606")).performScrollTo().assertIsDisplayed()
    }

    @Test fun earlierQuizAppearsInTheNextExamCardAndOpensItsDetails() {
        runBlocking {
            val quizTime = repo.today().plusDays(2).atTime(8, 15).toString()
            repo.change { data -> data.copy(assessments = data.assessments.map { exam ->
                if (exam.kind == AssessmentKind.QUIZ) exam.copy(at = quizTime) else exam
            }) }
        }
        openHome()
        rule.onNodeWithTag("class-glance").assertIsDisplayed()
        rule.onNodeWithTag("meal-glance").assertExists()
        rule.onNodeWithContentDescription("Open calendar").assertIsDisplayed()
        text("Month").assertDoesNotExist()
        val quiz = tileText("exam-glance", "Next quiz")
        quiz.performScrollTo().assertIsDisplayed()
        quiz.assert(hasText("Quiz · Differential equations") and hasText("Engineering Mathematics") and hasText("08:15", substring = true))
        quiz.performClick()
        text("Syllabus checklist").assertExists()
    }

    private fun screenshot(name: String) {
        rule.waitForIdle()
        val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        val folder = File(rule.activity.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }
}
