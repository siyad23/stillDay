package dev.stillday.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import dev.stillday.app.PlannerViewModel
import dev.stillday.app.data.AppState
import dev.stillday.domain.*
import java.time.DayOfWeek

@Composable fun LifeScreen(vm: PlannerViewModel, state: AppState, open: (FormSpec) -> Unit, navigate: (String) -> Unit) {
    var savedTab by rememberSaveable { mutableStateOf(0) }
    val tab = savedTab.coerceIn(0, 3)
    var weekday by rememberSaveable { mutableStateOf(vm.repository.today().dayOfWeek.value) }
    var expandedRoutine by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteTravel by remember { mutableStateOf<TravelLeg?>(null) }
    val s = state.data
    Page {
        ScrollableTabRow(tab, edgePadding = 0.dp, containerColor = MaterialTheme.colorScheme.background, divider = {}) {
            listOf("Meals", "Travel", "Routines", "Day plan").forEachIndexed { index, title -> Tab(tab == index, { savedTab = index }, text = { Text(title) }) }
        }
        when (tab) {
            0 -> {
                SectionTitle("Meal timing", "Edit times") { open(Forms.mealTiming(vm)) }
                Text("${state.preferences.mealMinutes} minutes per meal · weekly times below override your defaults.", style = MaterialTheme.typography.bodyMedium)
                SectionTitle("Weekly hall menu")
                ChoiceField("Day", weekday.toString(), weekdayChoices) { weekday = it.toInt() }
                Text("Each switch applies only to this weekday and repeats every week. Open a meal to edit its menu and time.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                listOf("Breakfast", "Lunch", "Dinner").forEach { slot ->
                    val meal = s.meals.find { it.weekday == weekday && it.slot == slot }
                    val skipped = meal?.defaultPlan == MealDefault.SKIP
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActivityCard(slot, if (skipped) "Skipped every ${DayOfWeek.of(weekday).name.pretty()}" else meal?.food?.ifBlank { "Menu not set" } ?: "Set your hall menu",
                        if (skipped) ActivityCategory.REST else ActivityCategory.MEAL, time = meal?.time,
                        badge = "Weekly meal", modifier = Modifier.weight(1f),
                        status = if (skipped) "Skipped" else null, onClick = { open(Forms.meal(vm, weekday, slot, meal)) })
                    val selectedDay = weekday
                    Switch(!skipped, { eat ->
                        vm.edit("Weekly meal updated") { current ->
                            val old = current.meals.find { it.weekday == selectedDay && it.slot == slot }
                            val time = when (slot) { "Lunch" -> state.preferences.lunchTime; "Dinner" -> state.preferences.dinnerTime; else -> state.preferences.breakfastTime }
                            val row = (old ?: MealTemplate(weekday = selectedDay, slot = slot, time = time, food = ""))
                                .copy(defaultPlan = if (eat) MealDefault.EAT else MealDefault.SKIP)
                            current.copy(meals = current.meals.filterNot { it.id == row.id } + row)
                        }
                    }, modifier = Modifier.semantics { contentDescription = "Eat " + slot.lowercase() + " every " + DayOfWeek.of(selectedDay).name.pretty() })
                    }
                }
                SectionTitle("Meal overrides", "Add") { open(Forms.mealOverride(vm)) }
                s.mealOverrides.sortedByDescending { it.date }.forEach { meal ->
                    QuietCard {
                        Text("${dateLabel(meal.date)} · ${meal.slot}", style = MaterialTheme.typography.titleMedium)
                        CategoryBadge(ActivityCategory.MEAL, "One day only")
                        Text(when (meal.action) { MealAction.SKIP -> "Not eating"; MealAction.OUTSIDE -> "Eating outside"; MealAction.DIFFERENT -> meal.food; MealAction.EAT -> "Eating as usual" })
                        TextButton(onClick = { vm.edit("Override removed") { it.copy(mealOverrides = it.mealOverrides.filterNot { row -> row.id == meal.id }) } }) { Text("Use weekly plan") }
                    }
                }
                Text("Hall meals apply while you're at university. Travel changes your location automatically, and a specific meal override always wins.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            1 -> {
                val location = LifeResolver.resolveLocation(vm.repository.now(), s)
                QuietCard {
                    Text("CURRENT LOCATION", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(location.name, style = MaterialTheme.typography.titleLarge)
                    location.inferredArrival?.let { Text("Assumed Monday arrival: ${dateLabel(it)} · ${timeLabel(it)}", style = MaterialTheme.typography.bodyMedium) }
                }
                SectionTitle("Travel plans", "Add travel") { open(Forms.travel(vm)) }
                s.travel.filterNot { it.isReturn }.sortedBy { it.departure }.forEach { trip ->
                    val back = s.travel.find { it.tripId == trip.tripId && it.isReturn }
                    QuietCard {
                        ItemRow("${trip.origin.name.pretty()} → ${if (trip.destination == Place.OTHER) trip.destinationName else trip.destination.name.pretty()}",
                            "${dateLabel(trip.departure)} ${timeLabel(trip.departure)} → ${dateLabel(trip.arrival)} ${timeLabel(trip.arrival)}", category = ActivityCategory.TRAVEL, onClick = { open(Forms.travel(vm, trip)) })
                        Text(back?.let { "Return ${dateLabel(it.departure)} ${timeLabel(it.departure)} · arrive ${timeLabel(it.arrival)}" }
                            ?: if (trip.destination == Place.HOME) "One way · Monday return assumed" else "One way", style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { deleteTravel = trip }) { Text("Remove trip") }
                    }
                }
                if (s.travel.isEmpty()) EmptyState("At university by default", "Add a home trip or another destination so your meal plan follows you.")
            }
            2 -> {
                SectionTitle("Recurring & one-off", "Add routine") { open(Forms.routine(vm)) }
                s.routines.forEach { routine -> QuietCard {
                    ItemRow(routine.title, "${routine.frequency.name.pretty()} · ${routine.time}–${timeLabel(ActivityTiming.end(routine.start, routine.time, routine.durationMinutes).toString())} · ${routine.durationMinutes}m\n${dateLabel(routine.start)} – ${dateLabel(routine.end)}", category = ActivityCategory.LIFE, onClick = { expandedRoutine = if (expandedRoutine == routine.id) null else routine.id })
                    TextButton(onClick = { open(Forms.routine(vm, routine)) }) { Text("Edit routine") }
                    if (expandedRoutine == routine.id) {
                        s.routineOccurrences.filter { it.routineId == routine.id && it.date >= vm.repository.today().minusWeeks(1).toString() }.sortedBy { it.date }.take(30).forEach { row ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(row.completed, { checked -> vm.edit("Routine updated") { it.copy(routineOccurrences = it.routineOccurrences.map { r -> if (r.id == row.id) r.copy(completed = checked, skipped = false) else r }) } })
                                Column(Modifier.weight(1f)) {
                                    Text("${dateLabel(row.date)} · ${row.time}–${timeLabel(ActivityTiming.end(row.date, row.time, row.durationMinutes).toString())}", style = MaterialTheme.typography.bodyMedium)
                                    if (row.skipped) Text("Skipped", style = MaterialTheme.typography.labelMedium)
                                }
                                TextButton(onClick = { open(FormSpec("Move this occurrence", listOf(FormField("date", "Date", row.date)) + Forms.timingFields(row.time, row.durationMinutes)) { v ->
                                    val date = v.dateValue("date"); val time = v.timeValue("time")
                                    val minutes = Forms.activityMinutes(v)
                                    vm.edit { it.copy(routineOccurrences = it.routineOccurrences.map { r -> if (r.id == row.id) r.copy(date = date, time = time, durationMinutes = minutes, overridden = true) else r }) }
                                }) }) { Text("Move") }
                            }
                        }
                    }
                } }
                if (s.routines.isEmpty()) EmptyState("Make repeat decisions once", "Add laundry, cleaning, bedsheets, or a one-off activity.")
            }
            3 -> DayPlanningControls(vm, state, open)
        }
    }
    deleteTravel?.let { trip -> AlertDialog(onDismissRequest = { deleteTravel = null }, title = { Text("Remove this trip?") },
        text = { Text("Both the outgoing and return travel will be removed. Meals will be recalculated.") },
        confirmButton = { TextButton(onClick = { vm.edit("Trip removed") { it.copy(travel = it.travel.filterNot { row -> row.tripId == trip.tripId }) }; deleteTravel = null }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = { deleteTravel = null }) { Text("Keep") } }) }
}

@Composable fun ProjectsScreen(vm: PlannerViewModel, state: AppState, open: (FormSpec) -> Unit, navigate: (String) -> Unit) {
    val data = state.data
    val today = vm.repository.today()
    val focus = Recurrence.focus(today, data.periods, state.preferences).active
    Page {
        if (data.projects.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SummaryMetric("Active", data.projects.count { it.active }.toString(), ActivityCategory.PROJECT, Modifier.weight(1f))
                SummaryMetric("Paused", data.projects.count { !it.active }.toString(), ActivityCategory.REST, Modifier.weight(1f))
            }
        }
        if (focus) QuietCard {
            Text("Exam focus", style = MaterialTheme.typography.titleMedium)
            Text("Project tasks are paused in Today while you study. Your milestones and deadlines remain visible here.", style = MaterialTheme.typography.bodyMedium)
        }
        SectionTitle("All projects", "Add project") { open(Forms.project(vm)) }
        if (data.projects.isEmpty()) EmptyState("Choose what gets your attention", "Add a project, break it into milestones and TODOs, then keep only the projects you want to work on active.")
        listOf(true, false).forEach { active ->
            val projects = data.projects.filter { it.active == active }.sortedBy { it.dueDate }
            if (projects.isNotEmpty()) Text(if (active) "ACTIVE" else "PAUSED", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            projects.forEach { project -> ProjectCard(vm, state, project, navigate) }
        }
    }
}

@Composable fun ProjectCard(vm: PlannerViewModel, state: AppState, project: Project, navigate: (String) -> Unit) {
    val data = state.data
    val today = vm.repository.today()
    val course = data.courses.find { it.id == project.courseId }
    val milestones = data.milestones.filter { it.project && it.ownerId == project.id }.sortedBy { it.dueDate }
    val ids = milestones.map { it.id }.toSet()
    val todos = data.todos.filter { it.milestoneId in ids }
    val completed = todos.count { it.completed }
    val next = milestones.firstOrNull { milestone -> data.todos.none { it.milestoneId == milestone.id } || data.todos.any { it.milestoneId == milestone.id && !it.completed } }
    QuietCard {
        CategoryBadge(ActivityCategory.PROJECT, if (course == null) "Personal project" else "Lab project")
        course?.let { Text(it.name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        ItemRow(project.title, "Finish ${dateLabel(project.dueDate)}", if (project.dueDate.date() < today && completed < todos.size) "Overdue" else null,
            onClick = { navigate("project:${project.id}") })
        if (todos.isNotEmpty()) LinearProgressIndicator(progress = { completed.toFloat() / todos.size }, modifier = Modifier.fillMaxWidth(), color = activityPalette(ActivityCategory.PROJECT, MaterialTheme.colorScheme).accent)
        Text("$completed/${todos.size} tasks complete · ${milestones.size} milestones", style = MaterialTheme.typography.bodyMedium)
        next?.let { Text("Next: ${it.title} · ${dateLabel(it.dueDate)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(project.active, { enabled -> vm.edit("Project updated") { s -> s.copy(projects = s.projects.map { if (it.id == project.id) it.copy(active = enabled) else it }) } })
            Text("  Include in daily activities", style = MaterialTheme.typography.bodyMedium)
        }
    }
}
