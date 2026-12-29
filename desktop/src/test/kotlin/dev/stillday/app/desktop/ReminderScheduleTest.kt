package dev.stillday.app.desktop

import dev.stillday.app.data.AppState
import dev.stillday.domain.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class ReminderScheduleTest {
    @get:Rule val folder = TemporaryFolder()

    private val day = LocalDate.of(2026, 9, 7)
    /** Only the morning briefing, so the expected times do not depend on meal or prayer defaults. */
    private fun state(notifications: Boolean = true, briefing: Boolean = true) = AppState(Snapshot(), Preferences(notifications = notifications,
        morningTime = "07:00", onboardingComplete = true,
        notificationRules = ReminderCategory.entries.associateWith { NotificationRule(enabled = briefing && it == ReminderCategory.BRIEFING) }), true)

    @Test fun firesAtTheMorningTimeThenWaitsForTomorrow() {
        val schedule = ReminderSchedule()
        val (none, next) = schedule.check(day.atTime(6, 0), state())
        assertTrue(none.isEmpty())
        assertEquals(day.atTime(7, 0), next)
        val (due, after) = schedule.check(day.atTime(7, 0, 20), state())
        assertEquals(listOf("brief:$day"), due.map { it.key })
        assertEquals("Today", due.single().route)
        assertTrue(due.single().body.contains("study sessions"))
        assertEquals(day.plusDays(1).atTime(7, 0), after)
        assertTrue("shown once", schedule.check(day.atTime(7, 1), state()).first.isEmpty())
    }

    @Test fun startingTheAppDoesNotReplayEarlierReminders() {
        val schedule = ReminderSchedule()
        assertTrue(schedule.check(day.atTime(7, 5), state()).first.isEmpty())
        assertEquals(day.plusDays(1).atTime(7, 0), schedule.check(day.atTime(7, 6), state()).second)
    }

    @Test fun remindersMissedWhileAsleepAreSkippedAfterTheGracePeriod() {
        val schedule = ReminderSchedule()
        schedule.check(day.atTime(6, 0), state())
        assertTrue(schedule.check(day.atTime(8, 0), state()).first.isEmpty())
        val late = ReminderSchedule()
        late.check(day.atTime(6, 0), state())
        assertEquals(1, late.check(day.atTime(7, 20), state()).first.size)
    }

    @Test fun switchedOffRemindersNeverFire() {
        val off = ReminderSchedule()
        off.check(day.atTime(6, 0), state(notifications = false))
        val (due, next) = off.check(day.atTime(7, 0), state(notifications = false))
        assertTrue(due.isEmpty()); assertNull(next)
        val category = ReminderSchedule()
        category.check(day.atTime(6, 0), state(briefing = false))
        assertTrue(category.check(day.atTime(7, 0), state(briefing = false)).first.isEmpty())
    }

    @Test fun classRemindersUseTheLeadTimeAndOpenTheClass() {
        val course = Course(id = "c1", semesterId = "s1", name = "Thermodynamics")
        val occurrence = Occurrence(id = "o1", courseId = "c1", ruleId = "r1", originalDate = day.toString(), start = "${day}T10:00", end = "${day}T11:00", location = "Room 4")
        val base = state()
        val prefs = base.preferences.copy(eventLeadMinutes = 15, notificationRules = base.preferences.notificationRules + (ReminderCategory.CLASS to NotificationRule()))
        val app = AppState(Snapshot(semesters = listOf(Semester("s1", "S", "2026-08-01", "2026-12-20")), courses = listOf(course), occurrences = listOf(occurrence)), prefs, true)
        val schedule = ReminderSchedule()
        assertEquals(day.atTime(9, 45), schedule.check(day.atTime(8, 0), app).second)
        val (due, _) = schedule.check(day.atTime(9, 45), app)
        assertEquals("class:o1", due.single().route)
        assertEquals("Thermodynamics", due.single().title)
    }

    @Test fun schedulerUsesTheInjectedClockAndNotifies() = runBlocking {
        val storage = DesktopStorage(folder.root)
        val repository = storage.repository()
        repository.initialize()
        repository.preferences { state().preferences }
        var now = day.atTime(6, 59, 59, 900_000_000)
        val shown = mutableListOf<ReminderNotice>()
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val reminders = DesktopReminders(repository, scope, notify = { synchronized(shown) { shown += it } }, now = { now })
        reminders.start()
        delay(150)
        now = day.atTime(7, 0, 1)
        withTimeout(5_000) { while (synchronized(shown) { shown.isEmpty() }) delay(20) }
        assertEquals("brief:$day", shown.single().key)
        scope.cancel()
    }
}
