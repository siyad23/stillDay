package dev.stillday.domain

import org.junit.Assert.*
import org.junit.Test

class DeletionsTest {
    private val s1 = Semester("s1", "Semester 7", "2026-10-01", "2027-03-01")
    private val s2 = Semester("s2", "Semester 8", "2027-03-15", "2027-08-01")
    private val math = Course("math", "s1", "Math")
    private val elab = Course("elab", "s1", "Circuits lab", type = CourseType.LAB, labType = LabType.EXPERIMENT)
    private val plab = Course("plab", "s1", "Capstone lab", type = CourseType.LAB, labType = LabType.PROJECT)
    private val other = Course("other", "s2", "Physics")
    private val rules = listOf(ScheduleRule("r-math", "math", 1, "10:00", anchorDate = "2026-10-01"),
        ScheduleRule("r-elab", "elab", 2, "09:00", 120, anchorDate = "2026-10-01"),
        ScheduleRule("r-other", "other", 3, "11:00", anchorDate = "2027-03-15"))
    private val courses = listOf(math, elab, plab, other)
    private val occurrences = rules.flatMap { rule ->
        val course = courses.first { it.id == rule.courseId }
        Recurrence.generateOccurrences(if (course.semesterId == "s1") s1 else s2, course, rule)
    }
    private val firstLab = occurrences.first { it.ruleId == "r-elab" }
    private val laundry = Routine("laundry", "Laundry", "2026-11-01", "2026-12-31", "18:00", Frequency.WEEKLY)

    private fun data() = Snapshot(
        semesters = listOf(s1, s2), courses = courses, rules = rules, occurrences = occurrences,
        chapters = listOf(Chapter("ch1", "math", "Algebra"), Chapter("ch2", "other", "Mechanics")),
        topics = listOf(Topic("t1", "ch1", "Groups"), Topic("t2", "ch1", "Rings"), Topic("t3", "ch2", "Forces")),
        periods = listOf(ExamPeriod("mid", "s1", "Midsemester", "2026-12-01", "2026-12-10"), ExamPeriod("fin", "s2", "Final", "2027-07-01", "2027-07-10")),
        assessments = listOf(Assessment("quiz", "math", "Quiz 1", at = "2026-11-03T10:00"),
            Assessment("exam", "math", "Math midsemester", AssessmentKind.MIDSEMESTER, periodId = "mid"),
            Assessment("final", "other", "Physics final", AssessmentKind.FINAL, periodId = "fin")),
        coverage = listOf(AssessmentTopic("quiz", "t1"), AssessmentTopic("exam", "t2"), AssessmentTopic("final", "t3")),
        assignments = listOf(Assignment("as1", "math", "Problem set", "2026-12-01T23:59")),
        projects = listOf(Project("pr", "Build an app", "2027-02-01"), Project("lp", "Lab robot", "2027-02-10", courseId = "plab")),
        milestones = listOf(Milestone("am", "as1", false, "Draft", "2026-11-25"), Milestone("m1", "pr", true, "Prototype", "2027-01-01"),
            Milestone("m2", "pr", true, "Release", "2027-01-20"), Milestone("lm", "lp", true, "Chassis", "2027-01-05")),
        todos = listOf(Todo("at", "am", "Outline"), Todo("td1", "m1", "Screens"), Todo("td2", "m1", "Data"), Todo("td3", "m2", "Ship"),
            Todo("lt", "lm", "Motors")),
        experiments = listOf(Experiment("e1", firstLab.id, "Ohm's law"), Experiment("e2", "", "Diodes", courseId = "elab")),
        meals = listOf(MealTemplate("meal", 3, "Lunch", "13:00", "Rice")),
        routines = listOf(laundry), routineOccurrences = Recurrence.routineOccurrences(laundry),
        reviews = listOf(ReviewEvent("rv1", "t1", "2026-11-02", Rating.GOOD, 20, StudyKind.NEW),
            ReviewEvent("rv3", "t3", "2027-04-02", Rating.HARD, 20, StudyKind.NEW)),
        plans = listOf(StudyPlanEntry("p2", "t2", "2026-11-04", StudyKind.NEW, 20)),
        workSlots = listOf(
            WorkSlotAssignment("work:2026-11-12T15:00", "2026-11-12", "2026-11-12T15:00", "2026-11-12T16:00", WorkMode.STUDY, listOf("t1", "t2")),
            WorkSlotAssignment("work:2026-11-13T15:00", "2026-11-13", "2026-11-13T15:00", "2026-11-13T16:00", WorkMode.STUDY, listOf("t1")),
            WorkSlotAssignment("work:2026-11-14T15:00", "2026-11-14", "2026-11-14T15:00", "2026-11-14T16:00", WorkMode.PROJECT, todoId = "td2")))

    @Test fun deletingAnyRecordLeavesAValidSnapshotWithoutIt() {
        val s = data()
        Validation.snapshot(s)
        assertTrue(s.occurrences.size > 20 && s.routineOccurrences.isNotEmpty())
        val cases: List<Triple<String, (Snapshot) -> List<String>, (Snapshot, String) -> Snapshot>> = listOf(
            Triple("semester", { d -> d.semesters.map { it.id } }, Deletions::semester),
            Triple("course", { d -> d.courses.map { it.id } }, Deletions::course),
            Triple("rule", { d -> d.rules.map { it.id } }, Deletions::rule),
            Triple("chapter", { d -> d.chapters.map { it.id } }, Deletions::chapter),
            Triple("topic", { d -> d.topics.map { it.id } }, Deletions::topic),
            Triple("period", { d -> d.periods.map { it.id } }, Deletions::period),
            Triple("assessment", { d -> d.assessments.map { it.id } }, Deletions::assessment),
            Triple("assignment", { d -> d.assignments.map { it.id } }, Deletions::assignment),
            Triple("project", { d -> d.projects.map { it.id } }, Deletions::project),
            Triple("milestone", { d -> d.milestones.map { it.id } }, Deletions::milestone),
            Triple("todo", { d -> d.todos.map { it.id } }, Deletions::todo),
            Triple("experiment", { d -> d.experiments.map { it.id } }, Deletions::experiment),
            Triple("meal", { d -> d.meals.map { it.id } }, Deletions::meal),
            Triple("routine", { d -> d.routines.map { it.id } }, Deletions::routine))
        for ((name, ids, delete) in cases) for (id in ids(s)) {
            val after = delete(s, id)
            try { Validation.snapshot(after) } catch (e: IllegalArgumentException) { fail("Deleting $name $id: ${e.message}") }
            assertFalse("$name $id is still there", id in ids(after))
            assertEquals("Deleting $name $id twice", after, delete(after, id))
        }
        assertEquals(s, Deletions.project(s, "missing"))
    }

    @Test fun aProjectTakesItsMilestonesTodosAndChosenSlots() {
        val s = data(); val after = Deletions.project(s, "pr")
        assertEquals(listOf("lp"), after.projects.map { it.id })
        assertEquals(listOf("am", "lm"), after.milestones.map { it.id })
        assertEquals(listOf("at", "lt"), after.todos.map { it.id })
        assertEquals(2, after.workSlots.size)
        assertTrue(after.workSlots.none { it.mode == WorkMode.PROJECT })
        assertEquals(Deletions.Impact(listOf("2 milestones", "3 TODOs"), listOf("1 chosen work slot goes back to automatic planning.")),
            Deletions.impact(s, after, "projects"))
    }

    @Test fun anAssignmentMilestoneWithTheSameOwnerIdBelongsToTheAssignment() {
        val s = data().let { it.copy(assignments = it.assignments + Assignment("pr", "math", "Same id", "2026-12-02T23:59"),
            milestones = it.milestones + Milestone("asm", "pr", false, "Assignment step", "2026-11-30")) }
        assertTrue(Deletions.project(s, "pr").milestones.any { it.id == "asm" })
        assertTrue(Deletions.assignment(s, "pr").milestones.any { it.id == "m1" })
    }

    @Test fun milestonesAndTodosGoOneByOne() {
        val s = data()
        val noM1 = Deletions.milestone(s, "m1")
        assertEquals(listOf("am", "m2", "lm"), noM1.milestones.map { it.id })
        assertEquals(listOf("at", "td3", "lt"), noM1.todos.map { it.id })
        assertTrue(noM1.workSlots.none { it.todoId == "td2" })
        val noTd1 = Deletions.todo(s, "td1")
        assertEquals(s.todos.size - 1, noTd1.todos.size)
        assertEquals(s.workSlots, noTd1.workSlots)
        assertEquals(Deletions.Impact(emptyList(), listOf("1 chosen work slot goes back to automatic planning.")), Deletions.impact(s, Deletions.todo(s, "td2"), "todos"))
    }

    @Test fun experimentsGoAloneAndOnlyLoseTheirSessionWithTheirClassSlot() {
        val s = data()
        assertEquals(listOf("e2"), Deletions.experiment(s, "e1").experiments.map { it.id })
        assertEquals(s.occurrences, Deletions.experiment(s, "e1").occurrences)
        val noSlot = Deletions.rule(s, "r-elab")
        assertTrue(noSlot.occurrences.none { it.ruleId == "r-elab" })
        assertEquals(Experiment("e1", "", "Ohm's law", courseId = "elab"), noSlot.experiments.first { it.id == "e1" })
        val impact = Deletions.impact(s, noSlot, "rules")
        assertEquals(1, impact.removed.size)
        assertTrue(impact.removed.single().endsWith(" classes"))
        assertEquals(listOf("1 experiment loses its session and becomes unscheduled."), impact.notes)
    }

    @Test fun aTopicTakesItsHistoryAndOnlyFreesASlotWithNothingLeft() {
        val s = data(); val after = Deletions.topic(s, "t1")
        assertTrue(after.reviews.none { it.topicId == "t1" } && after.coverage.none { it.topicId == "t1" })
        assertEquals(listOf(listOf("t2")), after.workSlots.filter { it.mode == WorkMode.STUDY }.map { it.topicIds })
        assertEquals(Deletions.Impact(listOf("1 recorded study session"), listOf("1 chosen work slot goes back to automatic planning.")),
            Deletions.impact(s, after, "topics"))
    }

    @Test fun aCourseTakesEverythingFiledUnderItAndNothingElse() {
        val s = data()
        val noMath = Deletions.course(s, "math")
        assertTrue(noMath.chapters.none { it.courseId == "math" } && noMath.topics.none { it.chapterId == "ch1" })
        assertEquals(listOf("final"), noMath.assessments.map { it.id })
        assertTrue(noMath.assignments.isEmpty() && noMath.milestones.none { it.id == "am" } && noMath.todos.none { it.id == "at" })
        assertTrue(noMath.rules.none { it.courseId == "math" } && noMath.occurrences.none { it.courseId == "math" })
        assertEquals(s.projects, noMath.projects)
        assertTrue(noMath.workSlots.none { it.mode == WorkMode.STUDY })
        val noLab = Deletions.course(s, "elab")
        assertTrue(noLab.experiments.isEmpty())
        val noProjectLab = Deletions.course(s, "plab")
        assertEquals(listOf("pr"), noProjectLab.projects.map { it.id })
        assertTrue(noProjectLab.milestones.none { it.id == "lm" } && noProjectLab.todos.none { it.id == "lt" })
        assertEquals(listOf("1 project", "1 milestone", "1 TODO"), Deletions.impact(s, noProjectLab, "courses").removed)
    }

    @Test fun aSemesterTakesItsCoursesAndExamPeriodsButNotTheOtherSemester() {
        val s = data(); val after = Deletions.semester(s, "s1")
        assertEquals(listOf("s2"), after.semesters.map { it.id })
        assertEquals(listOf("other"), after.courses.map { it.id })
        assertEquals(listOf("fin"), after.periods.map { it.id })
        assertEquals(listOf("final"), after.assessments.map { it.id })
        assertEquals(listOf("pr"), after.projects.map { it.id })
        assertEquals(listOf("t3"), after.topics.map { it.id })
        assertEquals(s.routines, after.routines)
        assertEquals(s.meals, after.meals)
    }

    @Test fun anExamPeriodTakesItsExamsButKeepsQuizzes() {
        val s = data(); val after = Deletions.period(s, "mid")
        assertEquals(listOf("quiz", "final"), after.assessments.map { it.id })
        assertEquals(listOf(AssessmentTopic("quiz", "t1"), AssessmentTopic("final", "t3")), after.coverage)
        assertEquals(listOf("1 quiz or exam"), Deletions.impact(s, after, "periods").removed)
    }

    @Test fun aRoutineTakesItsOccurrences() {
        val s = data(); val after = Deletions.routine(s, "laundry")
        assertTrue(after.routines.isEmpty() && after.routineOccurrences.isEmpty())
        assertEquals("${s.routineOccurrences.size} scheduled occurrences", Deletions.impact(s, after, "routines").removed.single())
    }
}
