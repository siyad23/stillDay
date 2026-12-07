package dev.stillday.app.ui

import dev.stillday.domain.*
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.*
import org.junit.Test

class CalendarLayoutTest {
    private val day = LocalDate.of(2026, 12, 31)
    private val groups = CalendarGroup.entries.toSet()
    private val course = Course("course", "semester", "Engineering Mathematics", "MAT 203")
    private val lab = Course("lab", "semester", "Circuits Lab", type = CourseType.LAB)
    private val occurrence = Occurrence("lesson", course.id, "rule", day.toString(),
        day.atTime(9, 0).toString(), day.atTime(10, 15).toString(), "Room 606", overridden = true)

    @Test fun mondayFirstGridCoversEachDayAndYearBoundaries() {
        val dates = monthGrid(YearMonth.of(2026, 12))
        assertEquals(LocalDate.of(2026, 11, 30), dates.first())
        assertEquals(LocalDate.of(2027, 1, 3), dates.last())
        assertEquals(35, dates.size)
        val february = monthGrid(YearMonth.of(2028, 2))
        assertTrue(LocalDate.of(2028, 2, 29) in february)
        assertEquals(42, monthGrid(YearMonth.of(2026, 8)).size)
    }

    @Test fun overlappingEventsGetLanesAndOvernightEventsRepeatOnlyWhereTheyOccupyTime() {
        val exam = Assessment("exam", course.id, "Quiz", at = day.atTime(9, 50).toString(), durationMinutes = 30)
        val travel = TravelLeg("trip", destination = Place.HOME,
            departure = day.atTime(23, 30).toString(), arrival = day.plusDays(1).atTime(1, 15).toString())
        val cancelled = occurrence.copy(id = "cancelled", courseId = lab.id, cancelled = true)
        val events = CalendarEvents(Snapshot(courses = listOf(course, lab), occurrences = listOf(occurrence, cancelled),
            assessments = listOf(exam), travel = listOf(travel)), Preferences())
        val selected = events.on(day, groups)
        val blocks = hourBlocks(day, selected)
        val lesson = blocks.single { it.event.id == "class:lesson" }
        val quiz = blocks.single { it.event.id == "assessment:exam" }
        assertEquals("Room 606 · Rescheduled", lesson.event.detail)
        assertEquals(75f, lesson.until - lesson.from)
        assertEquals(2, lesson.lanes)
        assertNotEquals(lesson.lane, quiz.lane)
        assertTrue(selected.single { it.id == "class:cancelled" }.exception)
        assertFalse(blocks.any { it.event.id == "class:cancelled" })
        assertEquals(1440f, blocks.single { it.event.id == "travel:trip" }.until)
        val continuation = hourBlocks(day.plusDays(1), events.on(day.plusDays(1), groups)).single { it.event.id == "travel:trip" }
        assertEquals(0f, continuation.from)
        assertEquals(75f, continuation.until)
        assertFalse(events.on(day.plusDays(2), groups).any { it.id == "travel:trip" })
    }

    @Test fun tasksRespectTheirDateAndDeadlinesDoNotBlockTime() {
        val project = Project("project", "Portfolio", day.toString())
        val milestone = Milestone("milestone", project.id, true, "Publish", day.toString())
        val assignment = Assignment("assignment", course.id, "Worksheet", day.atTime(15, 0).toString())
        val data = Snapshot(projects = listOf(project), milestones = listOf(milestone), assignments = listOf(assignment),
            todos = listOf(Todo("dated", milestone.id, "Proofread", day.toString()), Todo("undated", milestone.id, "Review")))
        val events = CalendarEvents(data, Preferences()).on(day, setOf(CalendarGroup.TASKS))
        assertEquals(setOf("Portfolio", "Publish", "Proofread", "Worksheet"), events.map { it.title }.toSet())
        assertEquals("Worksheet", events.single { it.deadline }.title)
        assertTrue(hourBlocks(day, events).isEmpty())
    }

    @Test fun completedExamRoutineReplacesRangeWithoutAddingEventsOnDaysBetweenPapers() {
        val period = ExamPeriod("mid", course.semesterId, "Midsemester", day.minusDays(2).toString(), day.plusDays(6).toString())
        val second = course.copy(id = "second")
        val firstPaper = Assessment("first", course.id, "Engineering Mathematics midterm", AssessmentKind.MIDSEMESTER,
            at = day.atTime(8, 0).toString(), periodId = period.id)
        val secondPaper = firstPaper.copy(id = "second", courseId = second.id, at = day.plusDays(3).atTime(8, 0).toString())
        val data = Snapshot(courses = listOf(course, second, lab), periods = listOf(period), assessments = listOf(firstPaper))
        val exams = setOf(CalendarGroup.EXAMS)
        fun events(model: CalendarEvents, offset: Long) = model.on(day.plusDays(offset), exams).map { it.id }.toSet()
        val provisional = CalendarEvents(data, Preferences())
        assertEquals(setOf("exam-period:mid"), events(provisional, -2))
        assertEquals(setOf("exam-period:mid", "assessment:first"), events(provisional, 0))
        val published = CalendarEvents(data.copy(assessments = listOf(firstPaper, secondPaper)), Preferences())
        assertTrue(events(published, -2).isEmpty())
        assertEquals(setOf("assessment:first"), events(published, 0))
        assertTrue(events(published, 1).isEmpty())
        assertEquals(setOf("assessment:second"), events(published, 3))
        assertTrue(events(published, 6).isEmpty())
    }

    @Test fun examWindowHidesClassesAndLabsIncludingGapsAndBoundaryDays() {
        val semester = Semester(course.semesterId, "Semester", day.minusWeeks(5).toString(), day.plusWeeks(5).toString())
        val period = ExamPeriod("final", semester.id, "Final", day.minusDays(2).toString(), day.plusDays(6).toString())
        val paper = Assessment("paper", course.id, "Final paper", AssessmentKind.FINAL, day.atTime(9, 0).toString(), periodId = period.id)
        val last = paper.copy(id = "last", at = day.plusDays(2).atTime(9, 0).toString())
        val classes = (-1L..3).flatMap { offset -> listOf(course, lab).map { item ->
            val date = day.plusDays(offset)
            occurrence.copy(id = "${item.id}:$offset", courseId = item.id, originalDate = date.toString(),
                start = date.atTime(10, 0).toString(), end = date.atTime(11, 0).toString(), cancelled = offset == 1L)
        } } + occurrence.copy(id = "overnight", start = day.minusDays(1).atTime(23, 0).toString(), end = day.atTime(1, 0).toString())
        val snapshot = Snapshot(semesters = listOf(semester), courses = listOf(course, lab), occurrences = classes,
            periods = listOf(period), assessments = listOf(paper, last))
        val calendar = CalendarEvents(snapshot, Preferences())
        for (offset in 0L..2) {
            assertTrue(calendar.on(day.plusDays(offset), groups).none { it.group == CalendarGroup.CLASSES })
        }
        assertEquals(listOf("assessment:paper"), calendar.on(day, setOf(CalendarGroup.EXAMS)).map { it.id })
        assertEquals(setOf("class:course:-1", "class:lab:-1"), calendar.on(day.minusDays(1), setOf(CalendarGroup.CLASSES)).map { it.id }.toSet())
        assertEquals(2, calendar.on(day.plusDays(3), setOf(CalendarGroup.CLASSES)).size)
        val provisional = CalendarEvents(snapshot.copy(assessments = emptyList()), Preferences())
        assertTrue(provisional.on(day.plusDays(3), setOf(CalendarGroup.CLASSES)).isEmpty())
    }

    @Test fun compactLabelsKeepMeaningfulInitialsAndRomanNumerals() {
        assertEquals("EM", calendarAbbreviation("Engineering Mathematics"))
        assertEquals("MDII", calendarAbbreviation("Machine Design II"))
        assertEquals("CEIA", calendarAbbreviation("Control Engineering and Industrial Automation"))
        assertEquals("AL", calendarAbbreviation("Automobile Lab"))
        assertEquals("READ", calendarAbbreviation("Reading"))
    }

    @Test fun suggestedWorkIsOptionalAndAChosenSlotStaysVisible() {
        val prefs = Preferences()
        val chapter = Chapter("chapter", course.id, "Chapter")
        val topic = Topic("topic", chapter.id, "Topic")
        val base = Snapshot(courses = listOf(course), chapters = listOf(chapter), topics = listOf(topic))
        val slot = DayPlanner.build(day, base, prefs).blocks.first { it.flexible }
        val model = CalendarEvents(base.copy(workSlots = listOf(WorkSlotAssignment(slot.id, day.toString(),
            slot.start.toString(), slot.end.toString(), WorkMode.STUDY, listOf(topic.id)))), prefs)
        val hidden = model.on(day, groups)
        val visible = model.on(day, groups, showSuggestedWork = true)
        assertEquals("Your study session", hidden.single { it.route?.startsWith("work-slot:") == true }.title)
        assertTrue(visible.count { it.route?.startsWith("work-slot:") == true } > 1)
    }

    @Test fun coursesSortByNameThenCodeThenStableId() {
        val courses = listOf(course.copy(id = "c", name = "zoology"),
            course.copy(id = "b", name = "Algebra", code = "02"),
            course.copy(id = "d", name = "algebra", code = "01"),
            course.copy(id = "a", name = "ALGEBRA", code = "01"))
        assertEquals(listOf("a", "d", "b", "c"), courses.alphabeticalCourses().map { it.id })
    }
}
