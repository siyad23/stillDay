package dev.stillday.domain

/**
 * Deleting a record takes with it everything that cannot exist without it, so the result still passes
 * [Validation.snapshot]. A few links are loosened instead of deleted: experiments booked on a deleted class slot's
 * sessions become unscheduled, and a work slot keeps any chosen topics that remain.
 */
object Deletions {
    fun semester(s: Snapshot, id: String): Snapshot {
        var next = s
        s.courses.filter { it.semesterId == id }.forEach { next = course(next, it.id) }
        next = dropPeriods(next, next.periods.filter { it.semesterId == id }.ids())
        return next.copy(semesters = next.semesters.filterNot { it.id == id })
    }

    /** A course with its schedule, classes, chapters, assessments, assignments, lab projects and experiments. */
    fun course(s: Snapshot, id: String): Snapshot {
        var next = dropProjects(s, s.projects.filter { it.courseId == id }.ids())
        next = dropAssignments(next, next.assignments.filter { it.courseId == id }.ids())
        next = dropAssessments(next, next.assessments.filter { it.courseId == id }.ids())
        next = dropChapters(next, next.chapters.filter { it.courseId == id }.ids())
        val experiments = next.experiments.filter { it.courseId(next) == id }.ids()
        return next.copy(experiments = next.experiments.filterNot { it.id in experiments },
            rules = next.rules.filterNot { it.courseId == id }, occurrences = next.occurrences.filterNot { it.courseId == id },
            courses = next.courses.filterNot { it.id == id })
    }

    /** A recurring class slot with every class it generated, past ones and their attendance included. */
    fun rule(s: Snapshot, id: String): Snapshot {
        val classes = s.occurrences.filter { it.ruleId == id }.associateBy { it.id }
        return s.copy(rules = s.rules.filterNot { it.id == id }, occurrences = s.occurrences.filterNot { it.id in classes },
            experiments = s.experiments.map { e ->
                classes[e.occurrenceId]?.let { e.copy(occurrenceId = "", courseId = e.courseId ?: it.courseId) } ?: e
            })
    }

    fun chapter(s: Snapshot, id: String): Snapshot = dropChapters(s, setOf(id))
    fun topic(s: Snapshot, id: String): Snapshot = dropTopics(s, setOf(id))
    fun period(s: Snapshot, id: String): Snapshot = dropPeriods(s, setOf(id))
    fun assessment(s: Snapshot, id: String): Snapshot = dropAssessments(s, setOf(id))
    fun assignment(s: Snapshot, id: String): Snapshot = dropAssignments(s, setOf(id))
    fun project(s: Snapshot, id: String): Snapshot = dropProjects(s, setOf(id))
    fun milestone(s: Snapshot, id: String): Snapshot = dropMilestones(s, setOf(id))
    fun todo(s: Snapshot, id: String): Snapshot = dropTodos(s, setOf(id))
    fun experiment(s: Snapshot, id: String): Snapshot = s.copy(experiments = s.experiments.filterNot { it.id == id })
    fun meal(s: Snapshot, id: String): Snapshot = s.copy(meals = s.meals.filterNot { it.id == id })
    fun routine(s: Snapshot, id: String): Snapshot =
        s.copy(routines = s.routines.filterNot { it.id == id }, routineOccurrences = s.routineOccurrences.filterNot { it.routineId == id })

    /** What a deletion takes with it besides the record itself, worded for a confirmation. */
    data class Impact(val removed: List<String>, val notes: List<String>)

    private class Table(val key: String, val one: String, val many: String, val ids: (Snapshot) -> List<String>)
    private val tables = listOf(
        Table("courses", "course", "courses") { s -> s.courses.map { it.id } }, Table("periods", "exam period", "exam periods") { s -> s.periods.map { it.id } },
        Table("rules", "recurring class slot", "recurring class slots") { s -> s.rules.map { it.id } }, Table("occurrences", "class", "classes") { s -> s.occurrences.map { it.id } },
        Table("chapters", "chapter", "chapters") { s -> s.chapters.map { it.id } }, Table("topics", "topic or problem", "topics and problems") { s -> s.topics.map { it.id } },
        Table("assessments", "quiz or exam", "quizzes and exams") { s -> s.assessments.map { it.id } },
        Table("assignments", "assignment", "assignments") { s -> s.assignments.map { it.id } }, Table("projects", "project", "projects") { s -> s.projects.map { it.id } },
        Table("milestones", "milestone", "milestones") { s -> s.milestones.map { it.id } }, Table("todos", "TODO", "TODOs") { s -> s.todos.map { it.id } },
        Table("experiments", "experiment", "experiments") { s -> s.experiments.map { it.id } },
        Table("routineOccurrences", "scheduled occurrence", "scheduled occurrences") { s -> s.routineOccurrences.map { it.id } },
        Table("reviews", "recorded study session", "recorded study sessions") { s -> s.reviews.map { it.id } })

    /** Compares the snapshot before and after a deletion. [root] names the deleted record's own table (a [Snapshot] field), left out. */
    fun impact(before: Snapshot, after: Snapshot, root: String): Impact {
        val removed = tables.filter { it.key != root }.mapNotNull { table ->
            val kept = table.ids(after).toSet()
            val n = table.ids(before).count { it !in kept }
            if (n == 0) null else count(n, table.one, table.many)
        }
        val notes = buildList {
            val afterExperiments = after.experiments.associateBy { it.id }
            val unscheduled = before.experiments.count { e -> afterExperiments[e.id]?.let { it.occurrenceId != e.occurrenceId } == true }
            if (unscheduled == 1) add("1 experiment loses its session and becomes unscheduled.")
            else if (unscheduled > 1) add("$unscheduled experiments lose their session and become unscheduled.")
            val keptSlots = after.workSlots.map { it.id }.toSet()
            val freed = before.workSlots.count { it.id !in keptSlots }
            if (freed == 1) add("1 chosen work slot goes back to automatic planning.")
            else if (freed > 1) add("$freed chosen work slots go back to automatic planning.")
        }
        return Impact(removed, notes)
    }

    private fun count(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"

    private fun dropPeriods(s: Snapshot, ids: Set<String>): Snapshot =
        dropAssessments(s, s.assessments.filter { it.periodId in ids }.ids()).let { it.copy(periods = it.periods.filterNot { p -> p.id in ids }) }

    private fun dropAssessments(s: Snapshot, ids: Set<String>): Snapshot =
        s.copy(assessments = s.assessments.filterNot { it.id in ids }, coverage = s.coverage.filterNot { it.assessmentId in ids })

    private fun dropAssignments(s: Snapshot, ids: Set<String>): Snapshot =
        dropMilestones(s, s.milestones.filter { !it.project && it.ownerId in ids }.ids()).let { it.copy(assignments = it.assignments.filterNot { a -> a.id in ids }) }

    private fun dropProjects(s: Snapshot, ids: Set<String>): Snapshot =
        dropMilestones(s, s.milestones.filter { it.project && it.ownerId in ids }.ids()).let { it.copy(projects = it.projects.filterNot { p -> p.id in ids }) }

    private fun dropMilestones(s: Snapshot, ids: Set<String>): Snapshot =
        dropTodos(s, s.todos.filter { it.milestoneId in ids }.ids()).let { it.copy(milestones = it.milestones.filterNot { m -> m.id in ids }) }

    private fun dropTodos(s: Snapshot, ids: Set<String>): Snapshot =
        s.copy(todos = s.todos.filterNot { it.id in ids }, workSlots = s.workSlots.filterNot { it.todoId != null && it.todoId in ids })

    private fun dropChapters(s: Snapshot, ids: Set<String>): Snapshot =
        dropTopics(s, s.topics.filter { it.chapterId in ids }.ids()).let { it.copy(chapters = it.chapters.filterNot { c -> c.id in ids }) }

    /** Study history and plans go with a topic; a study slot keeps its other topics and is freed only when none remain. */
    private fun dropTopics(s: Snapshot, ids: Set<String>): Snapshot {
        if (ids.isEmpty()) return s
        return s.copy(topics = s.topics.filterNot { it.id in ids }, coverage = s.coverage.filterNot { it.topicId in ids },
            reviews = s.reviews.filterNot { it.topicId in ids }, plans = s.plans.filterNot { it.topicId in ids },
            workSlots = s.workSlots.mapNotNull { slot ->
                if (slot.topicIds.none { it in ids }) slot
                else slot.copy(topicIds = slot.topicIds.filterNot { it in ids }).takeIf { it.topicIds.isNotEmpty() }
            })
    }

    @JvmName("experimentIds") private fun List<Experiment>.ids() = map { it.id }.toSet()
    @JvmName("courseIds") private fun List<Course>.ids() = map { it.id }.toSet()
    @JvmName("periodIds") private fun List<ExamPeriod>.ids() = map { it.id }.toSet()
    @JvmName("assessmentIds") private fun List<Assessment>.ids() = map { it.id }.toSet()
    @JvmName("assignmentIds") private fun List<Assignment>.ids() = map { it.id }.toSet()
    @JvmName("projectIds") private fun List<Project>.ids() = map { it.id }.toSet()
    @JvmName("milestoneIds") private fun List<Milestone>.ids() = map { it.id }.toSet()
    @JvmName("todoIds") private fun List<Todo>.ids() = map { it.id }.toSet()
    @JvmName("chapterIds") private fun List<Chapter>.ids() = map { it.id }.toSet()
    @JvmName("topicIds") private fun List<Topic>.ids() = map { it.id }.toSet()
}
