package dev.stillday.app.ui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import dev.stillday.app.PlannerController
import dev.stillday.domain.*

/**
 * A delete offered in a record's edit form and on its page. [text] is worked out when the confirmation opens, so it
 * lists what goes with the record at that moment; [run] makes the change only after the user confirms.
 */
class DeleteAction(val label: String, val title: String, val text: () -> String, val run: () -> Unit)

object Deletes {
    private fun action(vm: PlannerController, what: String, name: String, root: String, transform: (Snapshot) -> Snapshot) =
        DeleteAction("Delete $what", "Delete this $what?", {
            val before = vm.state.value.data
            deleteText(name, Deletions.impact(before, transform(before), root))
        }) { vm.edit("${what.replaceFirstChar { it.uppercase() }} deleted", transform) }

    fun semester(vm: PlannerController, row: Semester) = action(vm, "semester", row.title, "semesters") { Deletions.semester(it, row.id) }
    fun course(vm: PlannerController, row: Course) = action(vm, "course", row.name, "courses") { Deletions.course(it, row.id) }
    fun rule(vm: PlannerController, row: ScheduleRule) = action(vm, "recurring slot",
        "${java.time.DayOfWeek.of(row.weekday).name.pretty()} · ${row.time}", "rules") { Deletions.rule(it, row.id) }
    fun chapter(vm: PlannerController, row: Chapter) = action(vm, "chapter", row.title, "chapters") { Deletions.chapter(it, row.id) }
    fun topic(vm: PlannerController, row: Topic) = action(vm, if (row.isProblem) "problem" else "topic", row.title, "topics") { Deletions.topic(it, row.id) }
    fun period(vm: PlannerController, row: ExamPeriod) = action(vm, "exam period", row.name, "periods") { Deletions.period(it, row.id) }
    fun assessment(vm: PlannerController, row: Assessment) =
        action(vm, if (row.kind == AssessmentKind.QUIZ) "quiz" else "exam", row.title, "assessments") { Deletions.assessment(it, row.id) }
    fun assignment(vm: PlannerController, row: Assignment) = action(vm, "assignment", row.title, "assignments") { Deletions.assignment(it, row.id) }
    fun project(vm: PlannerController, row: Project) = action(vm, "project", row.title, "projects") { Deletions.project(it, row.id) }
    fun milestone(vm: PlannerController, row: Milestone) = action(vm, "milestone", row.title, "milestones") { Deletions.milestone(it, row.id) }
    fun todo(vm: PlannerController, row: Todo) = action(vm, "TODO", row.title, "todos") { Deletions.todo(it, row.id) }
    fun experiment(vm: PlannerController, row: Experiment) = action(vm, "experiment", row.title, "experiments") { Deletions.experiment(it, row.id) }
    fun meal(vm: PlannerController, row: MealTemplate) = DeleteAction("Delete weekly meal", "Delete this weekly meal?", {
        "${java.time.DayOfWeek.of(row.weekday).name.pretty()} ${row.slot.lowercase()} goes back to your default meal time with no menu, on every device."
    }) { vm.edit("Weekly meal deleted") { Deletions.meal(it, row.id) } }
    fun routine(vm: PlannerController, row: Routine) = action(vm, "routine", row.title, "routines") { Deletions.routine(it, row.id) }
    fun trip(vm: PlannerController, tripId: String) = DeleteAction("Remove trip", "Remove this trip?",
        { "Both the outgoing and return travel will be removed. Meals will be recalculated." }) {
        vm.edit("Trip removed") { it.copy(travel = it.travel.filterNot { row -> row.tripId == tripId }) }
    }
}

/** "\"Build an app\" and its 2 milestones and 5 TODOs are deleted on every device. 1 chosen work slot goes back to automatic planning." */
internal fun deleteText(name: String, impact: Deletions.Impact): String {
    val list = impact.removed.let { if (it.size <= 1) it.joinToString() else it.dropLast(1).joinToString(", ") + " and " + it.last() }
    val what = if (list.isEmpty()) "\"$name\" is" else "\"$name\" and its $list are"
    return (listOf("$what deleted on every device.") + impact.notes + "This can't be undone.").joinToString(" ")
}

/** Asks before deleting; [onDeleted] runs after the change is sent, for example to close an editor. */
@Composable fun ConfirmDelete(action: DeleteAction, onDismiss: () -> Unit, onDeleted: () -> Unit = {}) {
    val text = remember(action) { runCatching(action.text).getOrElse { it.message ?: "This can't be undone." } }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(action.title) }, text = { Text(text) },
        confirmButton = { TextButton(onClick = { onDismiss(); action.run(); onDeleted() },
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Delete") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Keep") } })
}

/** The quiet red button at the end of a record's page. */
@Composable fun DeleteButton(action: DeleteAction, label: String = action.label) {
    var asking by remember { mutableStateOf(false) }
    TextButton(onClick = { asking = true }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text(label) }
    if (asking) ConfirmDelete(action, { asking = false })
}
