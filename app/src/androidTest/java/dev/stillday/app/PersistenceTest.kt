package dev.stillday.app

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.stillday.app.data.*
import dev.stillday.domain.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class PersistenceTest {
    /** One or more rows for every table; the guard below fails if a new Snapshot table is left out. */
    private val everyTable = Snapshot(
        semesters = listOf(Semester("s", "Semester", "2026-07-01", "2026-12-31")),
        courses = listOf(Course("c", "s", "Course"), Course("lab", "s", "Lab", type = CourseType.LAB)),
        rules = listOf(ScheduleRule("r", "lab", 1, "10:00", anchorDate = "2026-07-06")),
        occurrences = listOf(Occurrence("o", "lab", "r", "2026-11-09", "2026-11-09T10:00", "2026-11-09T11:00")),
        chapters = listOf(Chapter("ch", "c", "Chapter")),
        topics = listOf(Topic("t", "ch", "Topic", lastRating = Rating.HARD)),
        periods = listOf(ExamPeriod("p", "s", "Finals", "2026-12-01", "2026-12-10")),
        assessments = listOf(Assessment("a", "c", "Quiz", obtainedMarks = 7.5, maximumMarks = 10.0)),
        coverage = listOf(AssessmentTopic("a", "t", checked = true)),
        assignments = listOf(Assignment("as", "c", "Assignment", "2026-11-20T10:00")),
        projects = listOf(Project("pr", "Project", "2026-12-01")),
        milestones = listOf(Milestone("m", "pr", true, "Milestone", "2026-11-20")),
        todos = listOf(Todo("td", "m", "Todo")),
        experiments = listOf(Experiment("e", "o", "Experiment")),
        meals = listOf(MealTemplate("m1", 1, "Lunch", "13:00", "Rice"), MealTemplate("m2", 1, "Dinner", "20:00", "Soup")),
        mealOverrides = listOf(MealOverride("mo1", "2026-11-09", "Lunch", MealAction.SKIP), MealOverride("mo2", "2026-11-09", "Dinner", MealAction.OUTSIDE)),
        travel = listOf(TravelLeg("tr", destination = Place.HOME, departure = "2026-11-13T17:00", arrival = "2026-11-13T20:00")),
        routines = listOf(Routine("ro", "Laundry", "2026-11-09", "2026-11-09")),
        routineOccurrences = listOf(RoutineOccurrence("roo", "ro", "2026-11-09", "18:00")),
        reviews = listOf(ReviewEvent("re", "t", "2026-11-09", Rating.HARD, 10, StudyKind.REVIEW)),
        plans = listOf(StudyPlanEntry("pl", "t", "2026-11-09", StudyKind.REVIEW, 10)),
        workSlots = listOf(WorkSlotAssignment("work:2026-11-09T15:00", "2026-11-09", "2026-11-09T15:00", "2026-11-09T16:00", WorkMode.STUDY, listOf("t"))))

    private fun tables(data: Snapshot) = plannerJson.encodeToJsonElement(data).jsonObject
    private fun rows(data: Snapshot) = tables(data).mapValues { (_, rows) -> rows.jsonArray.toSet() }
    private suspend fun withPlanner(test: suspend (PlannerDao) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<StilldayApplication>()
        val database = Room.inMemoryDatabaseBuilder(context, PlannerDatabase::class.java).build()
        try { test(database.planner()) } finally { database.close() }
    }

    @Test fun updateWritesAndClearsEverySnapshotTable() = runBlocking<Unit> {
        val full = tables(everyTable)
        assertEquals(22, full.size)
        full.forEach { (name, rows) -> assertTrue("Add $name rows to this test and to PlannerDao.update", rows.jsonArray.isNotEmpty()) }
        withPlanner { dao ->
            dao.update(Snapshot(), everyTable)
            assertEquals(rows(everyTable), rows(dao.load()))
            full.keys.forEach { name ->
                val without = plannerJson.decodeFromJsonElement<Snapshot>(JsonObject(full + (name to JsonArray(emptyList()))))
                dao.update(everyTable, without)
                assertEquals("Only $name is cleared", rows(without), rows(dao.load()))
                dao.update(without, everyTable)
                assertEquals("$name is restored", rows(everyTable), rows(dao.load()))
            }
        }
    }

    @Test fun updateLeavesUnchangedTablesAlone() = runBlocking<Unit> {
        withPlanner { dao ->
            dao.replace(everyTable)
            // This row is unknown to the snapshots, so it survives only if its table is not rewritten.
            val marker = Course("marker", "s", "Marker")
            dao.courses(listOf(marker))
            val next = everyTable.copy(todos = everyTable.todos.map { it.copy(completed = true) })
            dao.update(everyTable, next)
            val loaded = dao.load()
            assertEquals(next.todos, loaded.todos)
            assertTrue(marker in loaded.courses)
            assertEquals(rows(next) - "courses", rows(loaded) - "courses")
        }
    }

    @Test fun updateSwapsUniqueMealSlots() = runBlocking<Unit> {
        withPlanner { dao ->
            dao.replace(everyTable)
            val slots = mapOf("Lunch" to "Dinner", "Dinner" to "Lunch")
            val next = everyTable.copy(meals = everyTable.meals.map { it.copy(slot = slots.getValue(it.slot)) },
                mealOverrides = everyTable.mealOverrides.map { it.copy(slot = slots.getValue(it.slot)) })
            dao.update(everyTable, next)
            assertEquals(rows(next), rows(dao.load()))
        }
    }

    @Test fun rememberingTheSamePlanSettlesAndPrunesOldRows() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<StilldayApplication>()
        val repository = app.repository
        repository.initialize()
        val today = repository.today()
        repository.change { DemoData.create(today) }
        val topic = repository.state.value.data.topics.first { it.lastStudied == null }
        repository.change { s -> s.copy(plans = (1..75).map { i ->
            val date = today.minusDays(i.toLong()).toString()
            StudyPlanEntry("$date:${topic.id}", topic.id, date, StudyKind.NEW, 10)
        }) }
        val plan = StudyPlanner.buildDailyPlan(today, repository.state.value.data, repository.state.value.preferences)
        repository.rememberPlan(plan)
        val once = repository.state.value.data
        assertEquals(60, once.plans.count { it.topicId == topic.id && it.date < today.toString() })
        repository.rememberPlan(plan)
        assertSame(once, repository.state.value.data)
        val database = PlannerDatabase.create(app)
        try { assertEquals(rows(once), rows(database.planner().load())) } finally { database.close() }
    }

    @Test fun experimentSubmissionDeadlinesSurviveBackupAndDatabaseRoundTrips() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<StilldayApplication>()
        val repository = app.repository
        repository.initialize()
        val demo = DemoData.create(repository.today())
        val occurrence = demo.occurrences.first { it.courseId == "demo-lab" }
        val experiment = Experiment("deadline-exp", occurrence.id, "Experiment", WorkStatus.WRITTEN, WorkStatus.NOT_DONE,
            "2026-11-10T08:00", "2026-11-17T17:30")
        repository.change { demo.copy(experiments = listOf(experiment)) }
        val backup = repository.export()
        repository.change { Snapshot() }; repository.import(backup)
        val database = PlannerDatabase.create(app)
        try { assertEquals(experiment, database.planner().experiments().single()) }
        finally { database.close() }
    }

    @Test fun labProjectLinksAndWorkSurviveDatabaseAndBackupRoundTrips() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<StilldayApplication>()
        val repository = app.repository
        repository.initialize()
        val demo = DemoData.create(repository.today())
        val lab = demo.courses.single { it.id == "demo-lab" }.copy(labType = LabType.PROJECT)
        val project = Project("lab-project", "Lab prototype", repository.today().plusMonths(1).toString(), courseId = lab.id)
        val milestone = Milestone("lab-milestone", project.id, true, "Prototype", project.dueDate)
        val todo = Todo("lab-todo", milestone.id, "Build", completed = true)
        val data = demo.copy(courses = demo.courses.map { if (it.id == lab.id) lab else it }, projects = demo.projects + project,
            milestones = demo.milestones + milestone, todos = demo.todos + todo)
        repository.change { data }
        val backup = repository.export()
        repository.change { Snapshot() }
        repository.import(backup)
        val reopened = PlannerDatabase.create(app)
        try {
            val loaded = reopened.planner().load()
            assertTrue(loaded.courses.single { it.id == lab.id }.isProjectLab)
            assertEquals(lab.id, loaded.projects.single { it.id == project.id }.courseId)
            assertNull(loaded.projects.single { it.id == "demo-project" }.courseId)
            assertEquals(milestone, loaded.milestones.single { it.id == milestone.id })
            assertEquals(todo, loaded.todos.single { it.id == todo.id })
        } finally { reopened.close() }
    }

    @Test fun roomRoundTripPreservesAllTablesAndEnums() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<StilldayApplication>()
        val database = Room.inMemoryDatabaseBuilder(context, PlannerDatabase::class.java).build()
        try {
            val data = DemoData.create(LocalDate.of(2026, 11, 9)).let { s -> s.copy(
                experiments = listOf(Experiment("e1", s.occurrences.first().id, "Experiment", WorkStatus.RECEIVED, WorkStatus.SUBMITTED)),
                travel = listOf(TravelLeg("trip", destination = Place.HOME, departure = "2026-11-13T17:00", arrival = "2026-11-13T20:00")),
                periods = listOf(ExamPeriod("period", s.semesters.first().id, "Midsemester", "2026-12-01", "2026-12-10"))) }
            Validation.snapshot(data)
            database.planner().replace(data)
            val loaded = database.planner().load()
            assertEquals(data.semesters, loaded.semesters)
            assertEquals(data.occurrences.sortedBy { it.start }, loaded.occurrences)
            assertEquals(data.topics.toSet(), loaded.topics.toSet())
            assertEquals(data.experiments, loaded.experiments)
            assertEquals(data.travel, loaded.travel)
            assertEquals(data.todos.toSet(), loaded.todos.toSet())
            assertEquals(data.routineOccurrences.toSet(), loaded.routineOccurrences.toSet())
        } finally { database.close() }
    }

    @Test fun backupRestoresHistoryAndInvalidImportLeavesRecordsUntouched() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<StilldayApplication>()
        val repository = application.repository
        repository.initialize()
        repository.change { DemoData.create(repository.today()) }
        repository.preferences { it.copy(onboardingComplete = true, notifications = false) }
        val item = StudyPlanner.buildDailyPlan(repository.today(), repository.state.value.data, repository.state.value.preferences).items.first()
        repository.review(item, Rating.GOOD)
        val before = repository.state.value.data
        val backup = repository.export()
        repository.change { Snapshot() }
        repository.import(backup)
        assertEquals(before, repository.state.value.data)
        val bad = plannerJson.encodeToString(Backup(version = 99, exportedAt = "2026-11-09", preferences = Preferences(), data = Snapshot()))
        try { repository.import(bad); fail("Unsupported backup should be rejected") } catch (_: IllegalArgumentException) { }
        assertEquals(before, repository.state.value.data)
    }

    @Test fun malformedBackupAndMissingParentsAreRejected() = runBlocking {
        val repository = ApplicationProvider.getApplicationContext<StilldayApplication>().repository
        repository.initialize()
        val before = repository.state.value.data
        try { repository.import("{invalid"); fail("Malformed backup accepted") } catch (_: Exception) { }
        assertEquals(before, repository.state.value.data)
        val missing = Snapshot(topics = listOf(Topic(chapterId = "missing", title = "Orphan")))
        val backup = plannerJson.encodeToString(Backup(exportedAt = "2026-11-09", preferences = Preferences(), data = missing))
        try { repository.import(backup); fail("Missing parent accepted") } catch (_: IllegalArgumentException) { }
        assertEquals(before, repository.state.value.data)
    }

    @Test fun setupAddsOnlyTheChosenSemesterAndPreservesExistingRecords() = runBlocking {
        val repository = ApplicationProvider.getApplicationContext<StilldayApplication>().repository
        repository.initialize()
        repository.change { DemoData.create(repository.today()) }
        val before = repository.state.value.data
        repository.setup("Semester 7", LocalDate.of(2027, 3, 8), LocalDate.of(2027, 7, 19))
        val after = repository.state.value.data
        assertEquals(before.semesters.size + 1, after.semesters.size)
        assertEquals(before.courses, after.courses)
        assertEquals(before.topics, after.topics)
        val added = after.semesters.single { it.title == "Semester 7" }
        assertEquals("2027-03-08", added.start)
        assertEquals("2027-07-19", added.end)
        try { repository.setup("Semester 8", LocalDate.of(2028, 9, 1), LocalDate.of(2028, 2, 1)); fail("Invalid dates accepted") }
        catch (_: IllegalArgumentException) { }
        assertEquals(after, repository.state.value.data)
    }
}
