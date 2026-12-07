package dev.stillday.domain

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class TravelLocationTest {
    private val home = SavedLocation(0.0, 0.0)
    private val university = SavedLocation(0.0, 0.02)
    private val now = LocalDateTime.parse("2026-12-07T12:30")

    @Test fun classifiesBothPlacesAndAwayWithUncertaintyNearTheBoundary() {
        fun at(longitude: Double, accuracy: Double = 10.0) =
            TravelLocation.classify(SavedLocation(0.0, longitude), accuracy, home, university)
        assertEquals(Place.HOME, at(0.003))
        assertEquals(Place.UNIVERSITY, at(0.019))
        assertEquals(Place.OTHER, at(0.01))
        assertNull(at(0.0045))
        assertNull(at(0.0, 600.0))
        assertEquals(Place.HOME, at(0.0044, 0.0))
        assertEquals(Place.OTHER, at(0.0046, 0.0))
    }

    @Test fun overlappingPlacesChooseTheNearestAndDistanceCrossesTheDateLine() {
        val nearby = SavedLocation(0.0, 0.004)
        assertEquals(Place.UNIVERSITY, TravelLocation.classify(SavedLocation(0.0, 0.003), 10.0, home, nearby))
        assertEquals(Place.HOME, TravelLocation.classify(SavedLocation(0.0, -179.999), 10.0,
            SavedLocation(0.0, 179.999), university))
    }

    @Test fun awayMealsFollowReturnTimeAndOverridesStillWin() {
        val away = LocationVisit(Place.OTHER, now.toString(), PlannedReturn(Place.UNIVERSITY, now.plusHours(2).toString()))
        val prefs = Preferences(homeLocation = home, universityLocation = university, locationVisit = away)
        val day = now.toLocalDate()
        val menus = listOf(MealTemplate("lunch", day.dayOfWeek.value, "Lunch", "13:15", "Hall lunch", MealDefault.SKIP),
            MealTemplate("dinner", day.dayOfWeek.value, "Dinner", "19:00", "Hall dinner"))
        val data = Snapshot(meals = menus)
        val meals = LifeResolver.meals(day, data, prefs)
        assertEquals("Away · meal unplanned", meals[1].description)
        assertEquals("13:00", meals[1].time)
        assertFalse(meals[1].skipped)
        assertEquals("Hall dinner", meals[2].description)
        assertEquals("19:00", meals[2].time)
        val overrides = data.copy(mealOverrides = listOf(MealOverride(date = day.toString(), slot = "Lunch",
            action = MealAction.DIFFERENT, food = "Sandwich", time = "14:00")))
        assertEquals("Sandwich", LifeResolver.meals(day, overrides, prefs)[1].description)
        assertTrue(DayPlanner.build(day, data, prefs).blocks.any { it.kind == DayBlockKind.MEAL && it.detail == "Hall dinner" })
        val homePlan = prefs.copy(locationVisit = away.copy(plannedReturn = away.plannedReturn!!.copy(place = Place.HOME)))
        assertEquals("Home meal · flexible", LifeResolver.meals(day, data, homePlan)[2].description)
    }

    @Test fun reopeningPreservesTheReturnPlanUntilItExpiresOrArrivalIsDetected() {
        val away = LocationVisit(Place.OTHER, now.toString(), PlannedReturn(Place.HOME, now.plusHours(2).toString()))
        assertSame(away, TravelLocation.observe(Place.OTHER, now.plusHours(1), away, emptyList()))
        assertNull(TravelLocation.observe(Place.OTHER, now.plusHours(2), away, emptyList()).plannedReturn)
        val arrived = TravelLocation.observe(Place.HOME, now.plusHours(1), away, emptyList())
        assertEquals(Place.HOME, arrived.place)
        assertNull(arrived.plannedReturn)
    }

    @Test fun aFutureManualTripStillAppliesAndFreshDetectionOverridesAnOldTrip() {
        val trip = TravelLeg(destination = Place.HOME, departure = now.plusHours(1).toString(), arrival = now.plusHours(2).toString())
        val data = Snapshot(travel = listOf(trip))
        val visit = LocationVisit(Place.UNIVERSITY, now.toString())
        val prefs = Preferences(locationVisit = visit)
        assertNull(LifeResolver.resolveLocation(now.plusMinutes(70), data, prefs).place)
        assertEquals(Place.HOME, LifeResolver.resolveLocation(now.plusHours(3), data, prefs).place)
        val checked = prefs.copy(locationVisit = TravelLocation.observe(Place.UNIVERSITY, now.plusHours(3), visit, data.travel))
        assertEquals(Place.UNIVERSITY, LifeResolver.resolveLocation(now.plusHours(3), data, checked).place)
    }

    @Test fun unconfiguredBackupsStayCompatibleAndSavedPlacesRoundTrip() {
        assertNull(Json.decodeFromString<Preferences>("{}").locationVisit)
        val prefs = Preferences(homeLocation = home, universityLocation = university, locationVisit = LocationVisit(Place.HOME, now.toString()))
        assertEquals(prefs, Json.decodeFromString<Preferences>(Json.encodeToString(prefs)))
    }
}
