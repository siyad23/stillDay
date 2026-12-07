package dev.stillday.app

import android.Manifest
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.stillday.domain.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TravelLocationUiTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun reopeningWhileAwayAsksForReturnAndSchedulesTheHallMenuAfterIt() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("away_location") == "true")
        val packageName = instrumentation.targetContext.packageName
        for (permission in listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) {
            instrumentation.uiAutomation.grantRuntimePermission(packageName, permission)
        }
        val repository = (rule.activity.application as StilldayApplication).repository
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        runBlocking {
            repository.initialize()
            (rule.activity.application as StilldayApplication).driveBackup.disconnect()
            val today = repository.today()
            repository.change { Snapshot(meals = (1..7).map { weekday ->
                MealTemplate(weekday = weekday, slot = "Dinner", time = "20:00", food = "Hall dinner")
            }) }
            repository.preferences { Preferences(onboardingComplete = true, reminderSetupDone = true,
                homeLocation = SavedLocation(23.0, 90.0), universityLocation = SavedLocation(24.0, 90.0),
                locationVisit = LocationVisit(Place.HOME, today.atStartOfDay().toString())) }
        }
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitUntil(20_000) { rule.onAllNodesWithText("When will you be back?").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Return date").performTextReplacement(DisplayDates.format(repository.today().plusDays(1)))
        rule.onNodeWithText("Return time").performTextReplacement("08:00")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        rule.onNodeWithText("Save", substring = false).performClick()
        rule.waitUntil(10_000) { repository.state.value.preferences.locationVisit?.plannedReturn != null }
        val state = repository.state.value
        assertEquals(Place.OTHER, state.preferences.locationVisit?.place)
        assertEquals(Place.UNIVERSITY, state.preferences.locationVisit?.plannedReturn?.place)
        assertEquals("Hall dinner", LifeResolver.meals(repository.today().plusDays(1), state.data, state.preferences).last().description)
        rule.onNode(hasText("Life") and isSelectable()).performClick()
        rule.onNode(hasText("Travel") and isSelectable()).performClick()
        rule.onNodeWithText("Away", substring = false).assertIsDisplayed()
        rule.onNodeWithText("Edit return", substring = false).assertIsDisplayed()
        rule.onNodeWithText("Planned trips", substring = false).assertExists()
        rule.onNodeWithText("Add travel", substring = false).assertDoesNotExist()
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitUntil(20_000) { rule.onAllNodesWithText("Checking location…").fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithText("When will you be back?").assertDoesNotExist()
        assertEquals(state.preferences.locationVisit, repository.state.value.preferences.locationVisit)
    }
}
