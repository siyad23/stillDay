package dev.stillday.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import dev.stillday.app.PlannerController
import dev.stillday.app.data.AppState
import dev.stillday.domain.*

fun blockTime(block: DayBlock): String = "${timeLabel(block.start.toString())}–${if (block.start.toLocalDate() != block.end.toLocalDate()) "${dateLabel(block.end.toLocalDate().toString())} " else ""}${timeLabel(block.end.toString())}"

@Composable fun DayTimeline(schedule: DaySchedule, navigate: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    SectionTitle("Your time", "Plan settings") { navigate("Planning") }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SummaryMetric("Study left", minutesLabel(schedule.studyMinutes), ActivityCategory.STUDY, Modifier.weight(1f))
        SummaryMetric("Project time", minutesLabel(schedule.projectMinutes), ActivityCategory.PROJECT, Modifier.weight(1f))
    }
    Text("Wake ${timeLabel(schedule.wake.toString())} · sleep ${timeLabel(schedule.bedtime.toString())}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("Tap a study or project slot to choose its work.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val visible = schedule.blocks.filterNot { it.kind == DayBlockKind.PREPARATION }
    (if (expanded) visible else visible.take(4)).forEachIndexed { index, block ->
        val status = if (schedule.remainingFrom != null && block.start <= schedule.remainingFrom && block.end > schedule.remainingFrom) "Now" else if (index == 0) "Next" else null
        ActivityCard(block.title, if (block.kind == DayBlockKind.SLEEP) "${minutesLabel(block.minutes)} sleep target" else block.detail,
            block.kind.category(), timeLabel(block.start.toString()),
            timeLabel(block.end.toString()), badge = when (block.kind) { DayBlockKind.LAB -> "Lab"; DayBlockKind.CLASS -> "Class"; DayBlockKind.SLEEP -> "Rest"; else -> block.kind.category().label },
            status = if (block.manual) "Your choice" else status,
            modifier = if (block.flexible) Modifier.semantics { contentDescription = "Choose work for ${blockTime(block)}" } else Modifier,
            onClick = block.route?.let { route -> { navigate(route) } })
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide day plan" else "Show day plan") }
        TextButton(onClick = { navigate("Calendar") }) { Text("Full calendar") }
    }
    if (schedule.warnings.isNotEmpty()) {
        var showNotes by rememberSaveable { mutableStateOf(false) }
        TextButton(onClick = { showNotes = !showNotes }) { Text(if (showNotes) "Hide plan notes" else "${schedule.warnings.size} plan notes") }
        if (showNotes) schedule.warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable fun DayPlanningControls(vm: PlannerController, state: AppState, open: (FormSpec) -> Unit) {
    val p = state.preferences
    SectionTitle("Day planning", "Edit") { open(Forms.dayPlanning(vm)) }
    QuietCard {
        CategoryHeading(ActivityCategory.LIFE, "Make room for your day")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(p.autoFillDay, { enabled -> vm.preferences { it.copy(autoFillDay = enabled) } })
            Text("  Fill available time", style = MaterialTheme.typography.bodyLarge)
        }
        Text("${p.studyPercent}% study · ${100 - p.studyPercent}% active projects", style = MaterialTheme.typography.titleMedium)
        Text("Gaps under 30 minutes stay vacant for relaxation. Class and lab preparation keeps 10 minutes free on each side. Exam focus uses all available work time for study.", style = MaterialTheme.typography.bodyMedium)
        Text("Sleep target ${minutesLabel(p.sleepMinutes)} · wake ${p.wakeBeforeFajrMinutes}m before Fajr", style = MaterialTheme.typography.bodyMedium)
        if (!p.autoFillDay) Text("Study uses your fixed daily budget while automatic planning is off. Turn on Fill available time to choose work for generated slots.", style = MaterialTheme.typography.bodySmall)
    }
    SectionTitle("Meal times", "Edit") { open(Forms.mealTiming(vm)) }
    QuietCard {
        CategoryHeading(ActivityCategory.MEAL, "Your usual meals")
        listOf("Breakfast" to p.breakfastTime, "Lunch" to p.lunchTime, "Dinner" to p.dinnerTime).forEach { (slot, time) ->
            ItemRow(slot, time, "${p.mealMinutes} min")
        }
        Text("Choose weekday meal skips under Life → Meals. Dated changes take priority.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    SectionTitle("Prayers & wake-up", "Set times") { open(Forms.prayers(vm)) }
    QuietCard {
        CategoryHeading(ActivityCategory.PRAYER, "Five daily prayers")
        if (p.prayerTimes.isEmpty()) Text("Set your five local prayer times. They repeat daily until you change them.", style = MaterialTheme.typography.bodyMedium)
        else Prayer.entries.forEach { prayer -> Text("${prayer.label} · ${p.prayerTimes.getValue(prayer.name)}", style = MaterialTheme.typography.bodyMedium) }
        (p.jummahTime ?: p.prayerTimes[Prayer.DHUHR.name])?.let { Text("Jummah · $it · Friday only; replaces Dhuhr", style = MaterialTheme.typography.bodyMedium) }
        Text("5 minutes before prayer to reach the mosque · ends 20 minutes after", style = MaterialTheme.typography.bodySmall)
        val today = vm.repository.today()
        val schedule = remember(today, state.data, p) { DayPlanner.build(today, state.data, p) }
        Text("Wake ${timeLabel(schedule.wake.toString())} · bedtime ${timeLabel(schedule.bedtime.toString())}", style = MaterialTheme.typography.titleMedium)
        Text("Times are manual; update them as your local prayer timetable changes.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    LocalPlatformServices.current.wakeAlarmControls?.invoke(p)
}
