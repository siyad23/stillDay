package dev.stillday.domain

import kotlinx.serialization.Serializable
import java.time.LocalDateTime
import kotlin.math.*

@Serializable
data class SavedLocation(val latitude: Double, val longitude: Double) {
    init {
        require(latitude in -90.0..90.0 && longitude in -180.0..180.0) { "Enter valid latitude and longitude." }
    }

    internal fun distanceTo(other: SavedLocation): Double {
        val latitudeGap = Math.toRadians(other.latitude - latitude)
        val longitudeGap = Math.toRadians(other.longitude - longitude)
        val halfChord = sin(latitudeGap / 2).pow(2) +
            cos(Math.toRadians(latitude)) * cos(Math.toRadians(other.latitude)) * sin(longitudeGap / 2).pow(2)
        return 12_742_000 * asin(sqrt(halfChord.coerceIn(0.0, 1.0)))
    }
}

@Serializable data class PlannedReturn(val place: Place, val at: String)
@Serializable data class LocationVisit(val place: Place, val since: String, val plannedReturn: PlannedReturn? = null)

object TravelLocation {
    private const val RADIUS_METRES = 500.0

    /** A fix whose accuracy overlaps the boundary leaves the previous location in place. */
    fun classify(point: SavedLocation, accuracyMetres: Double, home: SavedLocation, university: SavedLocation): Place? {
        if (!accuracyMetres.isFinite() || accuracyMetres !in 0.0..RADIUS_METRES) return null
        val homeDistance = home.distanceTo(point)
        val universityDistance = university.distanceTo(point)
        val (nearest, distance) = if (homeDistance <= universityDistance) Place.HOME to homeDistance
            else Place.UNIVERSITY to universityDistance
        return when {
            distance + accuracyMetres <= RADIUS_METRES -> nearest
            distance - accuracyMetres > RADIUS_METRES -> Place.OTHER
            else -> null
        }
    }

    fun observe(place: Place, now: LocalDateTime, previous: LocationVisit?, travel: List<TravelLeg>): LocationVisit {
        val priorStart = previous?.since?.dateTime()
        val newerTrip = priorStart != null && travel.any {
            val departure = it.departure.dateTime()
            departure > priorStart && departure <= now
        }
        if (previous?.place == place && priorStart != null && priorStart <= now && !newerTrip &&
            previous.plannedReturn?.at?.dateTime()?.let { it <= now } != true) {
            return previous
        }
        return LocationVisit(place, now.toString(), previous?.plannedReturn?.takeIf {
            place == Place.OTHER && previous.place == Place.OTHER && it.at.dateTime() > now
        })
    }
}
