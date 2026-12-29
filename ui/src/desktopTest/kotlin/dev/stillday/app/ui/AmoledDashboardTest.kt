package dev.stillday.app.ui

import dev.stillday.app.data.initialPreferences
import dev.stillday.domain.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class AmoledDashboardTest {
    private val now = LocalDateTime.of(2026, 12, 7, 0, 15)

    @Test fun freshInstallUsesAmoledWhileExistingAndLegacyPreferencesKeepTheirTheme() {
        assertEquals(ThemeChoice.AMOLED, initialPreferences(null, Snapshot()).theme)
        assertEquals(ThemeChoice.SYSTEM, initialPreferences("{}", Snapshot()).theme)
        assertEquals(ThemeChoice.PAPER, initialPreferences("""{"theme":"PAPER"}""", Snapshot()).theme)
        val semester = Semester(title = "Semester 3", start = "2026-11-01", end = "2027-02-01")
        assertEquals(ThemeChoice.SYSTEM, initialPreferences(null, Snapshot(semesters = listOf(semester))).theme)
    }

    @Test fun agendaKeepsAnOvernightCommitmentAndLimitsTheChronologicalList() {
        fun block(id: String, offset: Long, duration: Long, kind: DayBlockKind) =
            DayBlock(id, id, now.plusMinutes(offset), now.plusMinutes(offset + duration), kind)

        val overnight = block("Travel", -50, 90, DayBlockKind.TRAVEL)
        val prayer = block("Prayer", 5, 25, DayBlockKind.PRAYER)
        val meal = block("Meal", 35, 20, DayBlockKind.MEAL)
        val lab = block("Lab", 90, 120, DayBlockKind.LAB)
        val rows = listOf(lab, prayer, overnight, meal, prayer,
            block("Finished", -90, 90, DayBlockKind.CLASS),
            block("Preparation", 80, 10, DayBlockKind.PREPARATION),
            block("Rest", 55, 30, DayBlockKind.REST),
            block("Study", 250, 40, DayBlockKind.STUDY))

        assertEquals(listOf(overnight, prayer, meal, lab), dashboardActivities(now, rows))
        assertTrue(dashboardActivities(now, emptyList()).isEmpty())
    }
}
