package dev.stillday.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.stillday.app.data.DemoData
import dev.stillday.app.ui.AndroidPlannerApp
import dev.stillday.app.ui.StudioDay
import dev.stillday.app.ui.StudioLanding
import dev.stillday.app.ui.StudioGlassNavigation
import dev.stillday.domain.*
import kotlinx.coroutines.launch
import java.time.LocalDate

class StudioActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch {
            val repo = (application as StilldayApplication).repository
            repo.initialize()
            if (!repo.state.value.preferences.onboardingComplete) {
                val prefs = StudioSample.preferences
                val day = LocalDate.now(java.time.ZoneId.of(prefs.timezone))
                repo.change { StudioSample.create(day, prefs) }
                repo.preferences { prefs }
            }
            setContent {
                AndroidPlannerApp(viewModel(), studioDay = { vm, state, agenda, open, navigate ->
                    if (agenda) StudioDay(vm, state, open, navigate)
                    else StudioLanding(vm, state, open, navigate)
                }, studioNavigation = { tab, select, navigate, quiz, content ->
                    StudioGlassNavigation(tab, select, navigate, quiz, content)
                })
            }
        }
    }
}

internal object StudioSample {
    val preferences = Preferences(timezone = "Asia/Dhaka", theme = ThemeChoice.PAPER,
        onboardingComplete = true, demoData = true, reminderSetupDone = true, lunchTime = "12:30",
        prayerTimes = mapOf("FAJR" to "05:12", "DHUHR" to "13:40", "ASR" to "15:45", "MAGHRIB" to "17:20", "ISHA" to "19:25"),
        jummahTime = "13:35")

    fun create(day: LocalDate, prefs: Preferences): Snapshot {
        val data = DemoData.create(day)
        val rules = data.rules.map { rule -> when (rule.courseId) {
            "demo-lab" -> rule.copy(weekday = day.dayOfWeek.value, time = "10:05", durationMinutes = 135,
                intervalWeeks = 1, location = "Lab 204")
            "demo-math" -> rule.copy(time = "08:40", location = "Room 301")
            else -> rule.copy(time = "14:15", location = "Room 606")
        } }
        val sample = data.copy(rules = rules, occurrences = rules.flatMap { rule ->
            Recurrence.generateOccurrences(data.semesters.single(), data.courses.first { it.id == rule.courseId }, rule)
        }, meals = data.meals.map { if (it.slot == "Lunch") it.copy(time = prefs.lunchTime, food = "Rice, fish & lentils") else it })
        val afterLunch = DayPlanner.build(day, sample, prefs).blocks.firstOrNull { it.flexible && it.start >= day.atTime(12, 50) }
            ?: return sample
        return sample.copy(workSlots = listOf(WorkSlotAssignment(afterLunch.id, day.toString(), afterLunch.start.toString(),
            afterLunch.end.toString(), WorkMode.STUDY, topicIds = listOf("demo-t3"))))
    }
}
