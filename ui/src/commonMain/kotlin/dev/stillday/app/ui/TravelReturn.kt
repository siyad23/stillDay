package dev.stillday.app.ui

import dev.stillday.app.PlannerController
import dev.stillday.domain.*

/** The result of the latest check of where the user is. Location detection itself is platform-specific. */
enum class LocationCheck { IDLE, CHECKING, NO_PERMISSION, UNAVAILABLE, UNCERTAIN, SAVE_FAILED, DETECTED }

fun returnForm(vm: PlannerController, visit: LocationVisit): FormSpec {
    val plan = visit.plannedReturn?.takeIf { it.at.dateTime() > vm.repository.now() }
    val suggested = plan?.at?.dateTime() ?: vm.repository.now().plusHours(1).withSecond(0).withNano(0)
    return FormSpec("When will you be back?", listOf(
        FormField("place", "Returning to", (plan?.place ?: Place.UNIVERSITY).name,
            listOf(Choice(Place.UNIVERSITY.name, "University"), Choice(Place.HOME.name, "Home"))),
        FormField("date", "Return date", suggested.toLocalDate().toString()),
        FormField("time", "Return time", suggested.toLocalTime().toString())
    ), "Meals will follow the return time you enter.") { values ->
        val at = values.at()
        require(at.dateTime() > vm.repository.now()) { "Choose a return time in the future." }
        vm.preferences { p ->
            val active = p.locationVisit
            if (active?.place != Place.OTHER || active.since != visit.since) p
            else p.copy(locationVisit = active.copy(plannedReturn = PlannedReturn(Place.valueOf(values.required("place")), at)))
        }
    }
}

fun returnPlace(place: Place): String = if (place == Place.HOME) "Home" else "University"
