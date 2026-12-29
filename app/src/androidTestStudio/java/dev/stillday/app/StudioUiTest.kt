package dev.stillday.app

import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.platform.app.InstrumentationRegistry
import dev.stillday.app.ui.*
import dev.stillday.domain.ThemeChoice
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

class StudioUiTest {
    @get:Rule val rule = createAndroidComposeRule<StudioActivity>()
    private val repo get() = (rule.activity.application as StilldayApplication).repository
    private val fixed = LocalDateTime.of(2026,11,26,11,45)
    private val model get() = rule.onNodeWithContentDescription("Activity 3D model")
    private fun text(label: String) = rule.onNodeWithText(label)
    private val report get() = File(rule.activity.getExternalFilesDir(null), "studio-3d").apply { mkdirs() }
    private val capture get() = InstrumentationRegistry.getArguments().getString("capture") == "1"

    @Before fun showFixture() {
        rule.waitUntil(30000) { rule.onAllNodesWithContentDescription("Activity 3D model").fetchSemanticsNodes().isNotEmpty() }
        runBlocking {
            repo.change { StudioSample.create(fixed.toLocalDate(), StudioSample.preferences) }
            repo.preferences { StudioSample.preferences }
        }
        rule.runOnUiThread {
            rule.activity.setContent {
                CompositionLocalProvider(LocalDayClock provides { fixed }) {
                    AndroidPlannerApp(viewModel(), studioDay = { vm, state, agenda, open, navigate ->
                        if (agenda) StudioDay(vm, state, open, navigate) else StudioLanding(vm, state, open, navigate)
                    }, studioNavigation = { tab, select, navigate, quiz, content ->
                        StudioGlassNavigation(tab, select, navigate, quiz, content)
                    })
                }
            }
        }
        rule.waitUntil(15000) { rule.onAllNodesWithText("Circuits Lab").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun meshPixels(): IntArray? = rule.runOnIdle {
        fun find(view: View): StudioModelView? = when (view) {
            is StudioModelView -> view
            is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
            else -> null
        }
        val mesh = find(rule.activity.window.decorView)
        if (mesh?.isAvailable != true) return@runOnIdle null
        val image = mesh.getBitmap(144,144) ?: return@runOnIdle null
        IntArray(144*144).also {
            image.getPixels(it,0,144,0,0,144,144)
            image.recycle()
        }
    }

    private fun waitForModel() {
        rule.waitUntil(10000) { meshPixels()?.count { it ushr 24 > 200 }?.let { it > 200 } == true }
    }

    private fun shot(name: String) {
        if (!capture) return
        rule.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(report,"$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
        bitmap.recycle()
    }

    private fun tapMargin() = rule.onRoot().performTouchInput { click(Offset(10f,height * .36f)) }
    private fun doubleTapMargin() = rule.onRoot().performTouchInput { doubleClick(Offset(10f,height * .36f)) }
    private fun openMenu(label: String) {
        rule.onNodeWithContentDescription("More").performClick()
        text(label).performClick()
    }
    private fun awaitText(label: String) = rule.waitUntil(6000) {
        rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun liveMeshRotatesAndTapRevealsUpcomingRows() {
        waitForModel()
        text("10:05–12:20").assertIsDisplayed()
        text("Upcoming meal").assertDoesNotExist()
        shot("today-paper")
        val before = checkNotNull(meshPixels())
        model.performTouchInput { swipe(Offset(width * .22f, centerY), Offset(width * .80f, centerY)) }
        rule.waitUntil(6000) { meshPixels()?.zip(before)?.count { (a,b) -> a != b }?.let { it > 1500 } == true }
        text("Upcoming meal").assertDoesNotExist()
        shot("today-rotated")
        model.performTouchInput { click() }
        awaitText("Upcoming meal")
        text("Upcoming meal").performScrollTo().assertIsDisplayed()
        text("Rice, fish & lentils").performScrollTo().assertIsDisplayed()
        text("12:30").assertIsDisplayed()
        shot("upcoming-paper")
        doubleTapMargin()
        rule.waitUntil(6000) { rule.onAllNodesWithText("Upcoming meal").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun marginOpensAndAdvancesCarouselAndDoubleTapReturns() {
        val before = repo.state.value.data
        tapMargin()
        rule.waitUntil(6000) { rule.onNodeWithContentDescription("Back to now").isDisplayed() }
        model.performTouchInput { click() }
        awaitText("EEE 202 · Lab 204")
        text("EEE 202 · Lab 204").assertIsDisplayed()
        waitForModel()
        shot("carousel-lab-details")
        tapMargin()
        awaitText("After Circuits Lab")
        text("After Circuits Lab").assertIsDisplayed()
        text("EEE 202 · Lab 204").assertDoesNotExist()
        tapMargin()
        awaitText("Lunch")
        text("Lunch").assertIsDisplayed()
        waitForModel()
        shot("carousel-meal")
        model.performTouchInput { click() }
        awaitText("Rice, fish & lentils")
        text("Rice, fish & lentils").assertIsDisplayed()
        rule.onNodeWithContentDescription("Next activity").performClick()
        text("Kirchhoff's laws").assertIsDisplayed()
        waitForModel()
        shot("carousel-study")
        model.performTouchInput { doubleClick() }
        awaitText("Circuits Lab")
        text("Circuits Lab").assertIsDisplayed()
        rule.onNodeWithContentDescription("Back to now").assertDoesNotExist()
        assertEquals(before.copy(plans=emptyList()),repo.state.value.data.copy(plans=emptyList()))
    }

    @Test fun dockLetsYouCompareLayoutsAndReachDayPlan() {
        runBlocking { repo.preferences { it.copy(theme=ThemeChoice.CHARCOAL) } }
        waitForModel()
        shot("today-charcoal")
        openMenu("Day plan")
        val strip = rule.onNodeWithContentDescription("Preview day timeline")
        val timeline = SceneTime.live(fixed, repo.state.value.data, repo.state.value.preferences)
        strip.performSemanticsAction(SemanticsActions.SetProgress) {
            it(timeline.offset(fixed.withHour(13).withMinute(0)).toFloat())
        }
        text("Choose work").performScrollTo().performClick()
        text("Choose study / project work").assertIsDisplayed()
        repeat(2) { rule.onNodeWithContentDescription("Back").performClick() }
        openMenu("Settings")
        text("Original").performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        text("Lab 204").assertIsDisplayed()
        text("Rice, fish & lentils").assertIsDisplayed()
    }

    @Test fun modelAndUpcomingMealRemainReachableAtLargeText() {
        model.assertIsDisplayed()
        text("Circuits Lab").assertIsDisplayed()
        waitForModel()
        shot("today-large-text")
        model.performClick()
        awaitText("Upcoming meal")
        text("Upcoming meal").performScrollTo().assertIsDisplayed()
        text("Rice, fish & lentils").performScrollTo().assertIsDisplayed()
    }
}
