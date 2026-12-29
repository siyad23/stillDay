package dev.stillday.app.ui

import dev.stillday.domain.*
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.util.Locale

enum class CalendarGroup(val label: String, val category: ActivityCategory) {
    CLASSES("Classes", ActivityCategory.CLASS), EXAMS("Exams", ActivityCategory.PRAYER),
    TASKS("Tasks", ActivityCategory.PROJECT), OTHER("Other routines", ActivityCategory.LIFE)
}

data class CalendarEvent(
    val id: String,
    val title: String,
    val detail: String,
    val date: LocalDate,
    val group: CalendarGroup,
    val category: ActivityCategory = group.category,
    val start: LocalDateTime? = null,
    val end: LocalDateTime? = null,
    val route: String? = null,
    val mealSlot: String? = null,
    val exception: Boolean = false,
    val lab: Boolean = false,
    val monthLabel: String = calendarAbbreviation(title)
) {
    val occupiesTime: Boolean get() = start != null && end != null && end > start && !exception
    val deadline: Boolean get() = group == CalendarGroup.TASKS && start != null
    fun occursOn(day: LocalDate): Boolean = if (occupiesTime) {
        start!! < day.plusDays(1).atStartOfDay() && end!! > day.atStartOfDay()
    } else date == day
}

/** [today] decides which Ops entries are still tracked (a competition stops counting once its deadline passes). */
class CalendarEvents(private val data: Snapshot, private val preferences: Preferences,
    private val today: LocalDate = runCatching { LocalDate.now(java.time.ZoneId.of(preferences.timezone)) }.getOrDefault(LocalDate.now())) {
    private val provisionalPeriods = data.examWindows.values.filterNot { it.usesDetailedRoutine }
        .associate { "exam-period:${it.period.id}" to it.period }

    private val fixed = buildList {
        val courses = data.courses.associateBy { it.id }
        for (row in data.occurrences) {
            val course = courses[row.courseId] ?: continue
            if (Recurrence.suppressed(row, data)) continue
            val start = row.start.dateTime()
            val detail = if (row.cancelled) "Cancelled" else
                listOfNotNull(row.location.ifBlank { null }, "Rescheduled".takeIf { row.overridden }).joinToString(" · ")
            add(CalendarEvent("class:${row.id}", course.name, detail, start.toLocalDate(), CalendarGroup.CLASSES,
                start = start, end = row.end.dateTime(), route = "class:${row.id}", exception = row.cancelled,
                lab = course.type == CourseType.LAB))
        }
        for (exam in data.assessments) {
            val day = Recurrence.assessmentDate(exam, data) ?: continue
            val start = exam.at?.dateTime()
            val course = courses[exam.courseId]
            val detail = listOfNotNull(course?.assessmentLabel(),
                if (start == null) "Provisional date · routine pending" else exam.location.ifBlank { null }).joinToString("\n")
            add(CalendarEvent("assessment:${exam.id}", exam.title, detail, day, CalendarGroup.EXAMS, ActivityCategory.DEADLINE,
                start = start, end = start?.plusMinutes(exam.durationMinutes.toLong()), route = "assessment:${exam.id}",
                monthLabel = calendarAbbreviation(course?.name ?: exam.title)))
        }
        for ((id, period) in provisionalPeriods) {
            val start = period.start.date()
            // A range is indexed against the displayed dates in on(), so long periods stay cheap.
            add(CalendarEvent(id, period.name, "Expected · ${dateLabel(period.start)} – ${dateLabel(period.end)}",
                start, CalendarGroup.EXAMS, ActivityCategory.DEADLINE, route = id,
                monthLabel = if (ExamPlanning.kind(period) == AssessmentKind.FINAL) "FINAL" else "MID"))
        }
        for (assignment in data.assignments.filterNot { it.completed }) {
            val due = assignment.dueAt.dateTime()
            add(CalendarEvent("assignment:${assignment.id}", assignment.title, "Assignment submission", due.toLocalDate(),
                CalendarGroup.TASKS, start = due, route = "assignment:${assignment.id}"))
        }
        val activeProjects = data.projects.filter { it.active }.associateBy { it.id }
        val activeAssignments = data.assignments.filterNot { it.completed }.associateBy { it.id }
        for (project in activeProjects.values) {
            add(CalendarEvent("project:${project.id}", project.title, "Project due", project.dueDate.date(),
                CalendarGroup.TASKS, route = "project:${project.id}"))
        }
        val taskParents = data.milestones.mapNotNull { milestone ->
            val parent = if (milestone.project) activeProjects[milestone.ownerId]?.title else activeAssignments[milestone.ownerId]?.title
            if (parent == null) null else milestone.id to (milestone to parent)
        }.toMap()
        for ((milestone, parent) in taskParents.values) {
            add(CalendarEvent("milestone:${milestone.id}", milestone.title, parent, milestone.dueDate.date(),
                CalendarGroup.TASKS, route = milestone.calendarRoute()))
        }
        for (todo in data.todos) {
            if (todo.completed) continue
            val day = todo.plannedDate?.date() ?: continue
            val (milestone, parent) = taskParents[todo.milestoneId] ?: continue
            add(CalendarEvent("todo:${todo.id}", todo.title, parent, day,
                CalendarGroup.TASKS, route = milestone.calendarRoute()))
        }
        for (item in LabSubmissions.pending(data)) {
            val due = item.dueAt ?: continue
            add(CalendarEvent(item.id, item.title, "Submission deadline", due.toLocalDate(),
                CalendarGroup.TASKS, start = due, route = item.route))
        }
        // Only open entries you shortlisted or are applying to; the rest of a tracker stays in Ops.
        for ((item, day, nextAction) in OpsModel.calendarDates(OpsView.items(data, today))) {
            val detail = if (nextAction) listOf("Next action", item.nextAction).filter { it.isNotBlank() }.joinToString(" · ")
                else listOf("Deadline", item.subtitle).filter { it.isNotBlank() }.joinToString(" · ")
            add(CalendarEvent("ops:${item.row.id}:${if (nextAction) "next" else "deadline"}", item.title, detail, day,
                CalendarGroup.TASKS, ActivityCategory.OPS, route = "ops:${item.row.id}"))
        }
        val routines = data.routines.associateBy { it.id }
        for (row in data.routineOccurrences.filterNot { it.skipped }) {
            val start = row.date.date().atTime(java.time.LocalTime.parse(row.time))
            add(CalendarEvent("routine:${row.id}", routines[row.routineId]?.title ?: "Routine",
                if (row.completed) "Completed" else "", start.toLocalDate(), CalendarGroup.OTHER,
                start = start, end = start.plusMinutes(row.durationMinutes.toLong()), route = "Life"))
        }
        for (trip in data.travel) {
            val start = trip.departure.dateTime()
            val name = if (trip.destination == Place.OTHER) trip.destinationName else trip.destination.name.pretty()
            add(CalendarEvent("travel:${trip.id}", "Travel to $name", "Arrive ${dateLabel(trip.arrival)} · ${timeLabel(trip.arrival)}",
                start.toLocalDate(), CalendarGroup.OTHER, ActivityCategory.TRAVEL, start, trip.arrival.dateTime(), "Life"))
        }
    }
    fun on(day: LocalDate, groups: Set<CalendarGroup>, showSuggestedWork: Boolean = false): List<CalendarEvent> {
        val entries = fixed.filter { event ->
            event.group in groups && (provisionalPeriods[event.id]?.let { day in it.start.date()..it.end.date() } ?: event.occursOn(day))
        }
        val generated = if (CalendarGroup.OTHER in groups) generated(day, showSuggestedWork) else emptyList()
        return (entries + generated).sortedWith(compareBy<CalendarEvent> { it.start }.thenBy { it.title }.thenBy { it.id })
    }

    private fun generated(day: LocalDate, showSuggestedWork: Boolean): List<CalendarEvent> {
        val prior = DayPlanner.build(day.minusDays(1), data, preferences)
        val current = DayPlanner.build(day, data, preferences)
        return (prior.blocks + current.blocks).asSequence()
            .filter { it.kind in generatedKinds && (!it.flexible || it.manual || showSuggestedWork) }
            .filter { it.start < day.plusDays(1).atStartOfDay() && it.end > day.atStartOfDay() }
            .distinctBy { it.id }
            .map { block ->
                CalendarEvent(block.id, block.title, block.detail, block.start.toLocalDate(), CalendarGroup.OTHER,
                    block.kind.category(), block.start, block.end, block.route, block.title.takeIf { block.kind == DayBlockKind.MEAL })
            }.toList()
    }
}

private val labelWords = Regex("[\\p{L}\\p{N}]+")
private val romanNumerals = Regex("[IVX]{2,3}")
private val connectingWords = setOf("and", "for", "of", "the", "to", "in", "a", "an")

fun calendarAbbreviation(title: String): String {
    val words = labelWords.findAll(title).map { it.value }.toList()
    val significant = words.filterNot { it.lowercase(Locale.ROOT) in connectingWords }.ifEmpty { words }
    return when (significant.size) {
        0 -> "•"
        1 -> significant.single().take(4).uppercase(Locale.ROOT).take(4)
        else -> significant.take(4).joinToString("") { word ->
            if (word.matches(romanNumerals)) word else word.take(1)
        }.uppercase(Locale.ROOT).take(4)
    }
}

private val generatedKinds = setOf(DayBlockKind.PRAYER, DayBlockKind.MEAL, DayBlockKind.STUDY, DayBlockKind.PROJECT, DayBlockKind.SLEEP)

private fun Milestone.calendarRoute() = "${if (project) "project" else "assignment"}:$ownerId"

fun monthGrid(month: YearMonth): List<LocalDate> {
    val first = month.atDay(1)
    val start = first.minusDays((first.dayOfWeek.value - 1).toLong())
    val cellCount = ((first.dayOfWeek.value - 1 + month.lengthOfMonth() + 6) / 7) * 7
    return List(cellCount) { start.plusDays(it.toLong()) }
}

data class HourBlock(val event: CalendarEvent, val from: Float, val until: Float, val lane: Int, val lanes: Int)

fun minuteInDay(day: LocalDate, time: LocalDateTime): Float =
    (Duration.between(day.atStartOfDay(), time).seconds / 60f).coerceIn(0f, 1440f)

fun hourBlocks(day: LocalDate, events: List<CalendarEvent>): List<HourBlock> {
    val blocks = events.filter { it.occupiesTime && it.occursOn(day) }.sortedBy { it.start }
    val laneEnds = mutableListOf<Float>()
    val group = mutableListOf<HourBlock>()
    val result = mutableListOf<HourBlock>()
    fun flush() {
        result.addAll(group.map { it.copy(lanes = laneEnds.size) })
        group.clear()
        laneEnds.clear()
    }
    for (event in blocks) {
        val from = minuteInDay(day, requireNotNull(event.start))
        val until = minuteInDay(day, requireNotNull(event.end))
        if (laneEnds.all { it <= from }) flush()
        val freeLane = laneEnds.indexOfFirst { it <= from }
        val lane = if (freeLane >= 0) freeLane else laneEnds.size
        if (freeLane >= 0) laneEnds[lane] = until else laneEnds.add(until)
        group.add(HourBlock(event, from, until, lane, 1))
    }
    flush()
    return result
}
