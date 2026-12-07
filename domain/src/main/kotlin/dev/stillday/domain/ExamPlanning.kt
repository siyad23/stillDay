package dev.stillday.domain

import java.time.LocalDate
import java.time.LocalDateTime

data class ExamTarget(val periods: List<ExamPeriod>, val exams: List<Assessment>, val courseIds: Set<String>,
    val topicIds: Set<String>, val missingSyllabus: Boolean)

data class ExamWindow(val period: ExamPeriod, val usesDetailedRoutine: Boolean = false)

object ExamPlanning {
    internal fun windows(data: Snapshot): Map<String, ExamWindow> {
        val theoryBySemester = data.courses.filter { it.type == CourseType.THEORY }.groupBy { it.semesterId }
        val papersByPeriod = data.assessments.filter { it.kind != AssessmentKind.QUIZ }.groupBy { it.periodId }
        return data.periods.associate { estimate ->
            val theoryIds = theoryBySemester[estimate.semesterId].orEmpty().map { it.id }.toSet()
            val papers = papersByPeriod[estimate.id].orEmpty().filter { it.kind == kind(estimate) && it.courseId in theoryIds }
            val scheduled = papers.mapNotNull { paper -> paper.at?.dateTime()?.let { paper to it } }
            val complete = scheduled.isNotEmpty() && scheduled.size == papers.size &&
                papers.map { it.courseId }.toSet() == theoryIds
            val window = if (complete) {
                val start = scheduled.minOf { (_, at) -> at }
                val end = scheduled.maxOf { (paper, at) -> at.plusMinutes(paper.durationMinutes.toLong()) }
                // A paper ending at midnight occupies the previous date only.
                ExamWindow(estimate.copy(start = start.toLocalDate().toString(),
                    end = end.minusNanos(1).toLocalDate().toString()), usesDetailedRoutine = true)
            } else ExamWindow(estimate)
            estimate.id to window
        }
    }

    fun canRecordMarks(assessment: Assessment, data: Snapshot, now: LocalDateTime): Boolean {
        if (assessment.kind != AssessmentKind.QUIZ && assessment.kind != AssessmentKind.MIDSEMESTER) return false
        assessment.at?.let { return it.dateTime().plusMinutes(assessment.durationMinutes.toLong()) <= now }
        val period = data.examWindows[assessment.periodId]?.period ?: return false
        return period.end.date() < now.toLocalDate()
    }

    fun validateMarks(obtained: Double?, maximum: Double?) {
        require(obtained == null || (obtained.isFinite() && obtained >= 0.0)) { "Enter obtained marks of zero or more." }
        require(maximum == null || (maximum.isFinite() && maximum > 0.0)) { "Enter a maximum greater than zero." }
        require(maximum == null || (obtained != null && obtained <= maximum)) { "Obtained marks must be entered and within the maximum." }
    }

    fun kind(period: ExamPeriod): AssessmentKind =
        if (period.name.contains("final", ignoreCase = true)) AssessmentKind.FINAL else AssessmentKind.MIDSEMESTER

    fun theoryCourses(period: ExamPeriod, data: Snapshot): List<Course> =
        data.courses.filter { it.semesterId == period.semesterId && it.type == CourseType.THEORY }

    fun validateAssessment(a: Assessment, data: Snapshot) {
        val course = data.courses.find { it.id == a.courseId } ?: error("Choose a course.")
        if (a.kind == AssessmentKind.QUIZ) { require(a.at != null) { "A quiz needs a date and time." }; return }
        require(course.type == CourseType.THEORY) { "Midsemester and final exams are only for theory courses." }
        val period = data.periods.find { it.id == a.periodId } ?: error("Choose the exam period.")
        require(a.kind == kind(period)) { "Choose the matching midsemester or final exam period." }
        require(period.semesterId == course.semesterId) { "The exam must use its course's semester." }
    }

    /** Passed papers and lab assessments never decide the next theory exam. */
    fun upcoming(periods: List<ExamPeriod>, data: Snapshot, now: LocalDateTime): List<Assessment> {
        val ids = periods.map { it.id }.toSet()
        val courses = data.courses.associateBy { it.id }
        return data.assessments.filter { a -> a.kind != AssessmentKind.QUIZ && a.periodId in ids &&
            courses[a.courseId]?.type == CourseType.THEORY && a.at?.dateTime()?.isAfter(now) == true }
            .sortedWith(compareBy<Assessment> { it.at!!.dateTime() }.thenBy { it.id })
    }

    fun target(date: LocalDate, data: Snapshot, preferences: Preferences, now: LocalDateTime = date.atStartOfDay()): ExamTarget {
        val periods = Recurrence.focus(date, data, preferences).periods
        val upcoming = upcoming(periods, data, now)
        val nextAt = upcoming.firstOrNull()?.at?.dateTime()
        val next = upcoming.takeWhile { it.at?.dateTime() == nextAt }
        val semesterIds = periods.map { it.semesterId }.toSet()
        val courseIds = if (next.isEmpty()) data.courses.filter { it.type == CourseType.THEORY && it.semesterId in semesterIds }.map { it.id }.toSet()
            else next.map { it.courseId }.toSet()
        val chapterCourses = data.chapters.associate { it.id to it.courseId }
        var missing = false
        val topics = if (next.isEmpty()) data.topics.filter { chapterCourses[it.chapterId] in courseIds }.map { it.id }.toSet()
        else next.flatMap { exam ->
            val coverage = data.coverage.filter { it.assessmentId == exam.id }.map { it.topicId }
            if (coverage.isNotEmpty()) coverage else {
                missing = true
                data.topics.filter { chapterCourses[it.chapterId] == exam.courseId }.map { it.id }
            }
        }.toSet()
        return ExamTarget(periods, next, courseIds, topics, missing)
    }
}
