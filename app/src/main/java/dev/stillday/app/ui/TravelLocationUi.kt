package dev.stillday.app.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.stillday.app.PlannerViewModel
import dev.stillday.app.Reminders
import dev.stillday.app.currentLocation
import dev.stillday.app.hasPreciseLocation
import dev.stillday.app.data.AppState
import dev.stillday.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class LocationCheck { IDLE, CHECKING, NO_PERMISSION, UNAVAILABLE, UNCERTAIN, SAVE_FAILED, DETECTED }

@Composable internal fun TravelLocationEffects(vm: PlannerViewModel, preferences: Preferences, refresh: Int,
    updateCheck: (LocationCheck) -> Unit, offerReturn: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val home = preferences.homeLocation
    val university = preferences.universityLocation
    val showReturn by rememberUpdatedState(offerReturn)
    LaunchedEffect(lifecycle, home, university, refresh) {
        if (home == null || university == null) {
            updateCheck(LocationCheck.IDLE)
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (!hasPreciseLocation(context)) {
                updateCheck(LocationCheck.NO_PERMISSION)
                return@repeatOnLifecycle
            }
            updateCheck(LocationCheck.CHECKING)
            val fix = currentLocation(context)
            val detected = fix?.let { TravelLocation.classify(it.point, it.accuracyMetres, home, university) }
            if (detected == null) {
                updateCheck(if (fix == null) LocationCheck.UNAVAILABLE else LocationCheck.UNCERTAIN)
                return@repeatOnLifecycle
            }
            val now = vm.repository.now()
            val before = vm.state.value.preferences.locationVisit
            try {
                vm.repository.preferences { p ->
                    if (p.homeLocation != home || p.universityLocation != university) p
                    else p.copy(locationVisit = TravelLocation.observe(detected, now, p.locationVisit, vm.state.value.data.travel))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                updateCheck(LocationCheck.SAVE_FAILED)
                return@repeatOnLifecycle
            }
            val visit = vm.state.value.preferences.locationVisit
            updateCheck(LocationCheck.DETECTED)
            if (before != visit) vm.action { Reminders.refresh(context.applicationContext, vm.repository) }
            if (visit?.place == Place.OTHER && visit.plannedReturn == null) showReturn()
        }
    }
}

private val foregroundPermissions = arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)

@Composable internal fun TravelPlaces(vm: PlannerViewModel, state: AppState, check: LocationCheck, refresh: () -> Unit,
    open: (FormSpec) -> Unit) {
    val context = LocalContext.current
    val preferences = state.preferences
    val visit = preferences.locationVisit
    val now = vm.repository.now()
    val location = LifeResolver.resolveLocation(now, state.data, preferences)
    val plannedReturn = visit?.plannedReturn?.takeIf { it.at.dateTime() > now && location.place == Place.OTHER }
    var editing by rememberSaveable { mutableStateOf<Place?>(null) }
    var requested by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }
    QuietCard {
        Text("Current location", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Text(location.name, style = MaterialTheme.typography.titleLarge)
        val status = when (check) {
            LocationCheck.CHECKING -> "Checking location…"
            LocationCheck.NO_PERMISSION -> "Allow precise location for the 500 m check."
            LocationCheck.UNAVAILABLE -> "Location unavailable. Check that location is on."
            LocationCheck.UNCERTAIN -> "Location is too uncertain for the 500 m check."
            LocationCheck.SAVE_FAILED -> "Couldn't save the current location."
            else -> null
        }
        status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        location.inferredArrival?.let { Text("Assumed Monday arrival · ${dateLabel(it)} · ${timeLabel(it)}") }
        plannedReturn?.let { Text("Back at ${returnPlace(it.place)} · ${dateLabel(it.at)} · ${timeLabel(it.at)}") }
        if (location.place == Place.OTHER && visit?.place == Place.OTHER) {
            TextButton(onClick = { open(returnForm(vm, visit)) }) { Text(if (plannedReturn == null) "Set return" else "Edit return") }
        }
        if (check == LocationCheck.NO_PERMISSION) {
            TextButton(onClick = {
                if (requested) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                else { requested = true; permission.launch(foregroundPermissions) }
            }) { Text(if (requested) "App permissions" else "Allow location") }
        } else if (check in listOf(LocationCheck.UNAVAILABLE, LocationCheck.UNCERTAIN, LocationCheck.SAVE_FAILED)) {
            TextButton(onClick = refresh) { Text("Check again") }
        }
    }
    SectionTitle("Saved places")
    QuietCard {
        ItemRow("Home", if (preferences.homeLocation == null) "Set location" else "Location saved",
            category = ActivityCategory.TRAVEL, onClick = { editing = Place.HOME })
        ItemRow("University", if (preferences.universityLocation == null) "Set location" else "Location saved",
            category = ActivityCategory.TRAVEL, onClick = { editing = Place.UNIVERSITY })
    }
    Text("Stillday checks within 500 m of these places when you open the app. Saved places are included in your Stillday backup.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    editing?.let { place ->
        SavedPlaceEditor(place, if (place == Place.HOME) preferences.homeLocation else preferences.universityLocation,
            onClose = { editing = null }) { coordinate ->
            vm.preferences { p ->
                val old = if (place == Place.HOME) p.homeLocation else p.universityLocation
                if (old == coordinate) p else if (place == Place.HOME) p.copy(homeLocation = coordinate, locationVisit = null)
                else p.copy(universityLocation = coordinate, locationVisit = null)
            }
            editing = null
        }
    }
}

@Composable private fun SavedPlaceEditor(place: Place, current: SavedLocation?, onClose: () -> Unit, save: (SavedLocation?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var latitude by rememberSaveable { mutableStateOf(current?.latitude?.toString().orEmpty()) }
    var longitude by rememberSaveable { mutableStateOf(current?.longitude?.toString().orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    fun useLocation() {
        checking = true
        error = null
        scope.launch {
            val fix = currentLocation(context)?.takeIf { it.accuracyMetres <= 100 }
            if (fix == null) error = "Couldn't get a precise location. Try again or enter coordinates."
            else {
                latitude = fix.point.latitude.toString()
                longitude = fix.point.longitude.toString()
            }
            checking = false
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true) useLocation()
        else error = "Allow precise location in Android settings or enter coordinates."
    }
    EditorDialog("Set ${returnPlace(place).lowercase()} location", onClose, onSave = {
        val point = runCatching { SavedLocation(latitude.trim().toDouble(), longitude.trim().toDouble()) }.getOrNull()
        if (point == null) error = "Enter valid latitude and longitude." else save(point)
    }) {
        OutlinedButton(enabled = !checking, onClick = {
            if (hasPreciseLocation(context)) useLocation() else permission.launch(foregroundPermissions)
        }, modifier = Modifier.fillMaxWidth()) { Text(if (checking) "Finding location…" else "Use current location") }
        OutlinedTextField(latitude, { latitude = it }, label = { Text("Latitude") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(longitude, { longitude = it }, label = { Text("Longitude") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (current != null) TextButton(onClick = { save(null) }) { Text("Remove saved location") }
    }
}

internal fun returnForm(vm: PlannerViewModel, visit: LocationVisit): FormSpec {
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

private fun returnPlace(place: Place): String = if (place == Place.HOME) "Home" else "University"
