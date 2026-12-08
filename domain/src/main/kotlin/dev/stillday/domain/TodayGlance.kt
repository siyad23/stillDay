package dev.stillday.domain

import java.time.LocalDateTime
import java.time.LocalTime

data class GlanceMeal(val value: ResolvedMeal, val start: LocalDateTime)

data class TodayGlance(val lesson: Occurrence?, val meal: GlanceMeal?,
    val followingLessons: List<Occurrence> = emptyList(), val nextExam: Assessment? = null) {
    companion object {
        fun build(now: LocalDateTime, data: Snapshot, preferences: Preferences): TodayGlance {
            val lessons = data.occurrences.asSequence().filter {
                it.end.dateTime() > now && !it.cancelled && !Recurrence.suppressed(it, data)
            }.sortedWith(compareBy<Occurrence> { it.start.dateTime() }.thenBy { it.id }).toList()
            val lesson = lessons.firstOrNull()
            val today = now.toLocalDate()
            val remaining = lessons.drop(1)
            val scheduleDate = remaining.firstOrNull()?.start?.dateTime()?.toLocalDate()
            val following = if (scheduleDate != null && scheduleDate <= today.plusDays(1)) {
                remaining.takeWhile { it.start.dateTime().toLocalDate() == scheduleDate }
            } else emptyList()
            val meals = (-1L..1L).flatMap { offset ->
                val day = today.plusDays(offset)
                LifeResolver.meals(day, data, preferences, now).filterNot { it.skipped }.map {
                    GlanceMeal(it, day.atTime(LocalTime.parse(it.time)))
                }
            }.sortedBy { it.start }
            val meal = meals.lastOrNull { it.start <= now && now < it.start.plusMinutes(it.value.durationMinutes.toLong()) }
                ?: meals.firstOrNull { it.start > now }
            val nextPaper = ExamPlanning.upcoming(data.periods, data, now).firstOrNull()
            val examOrder = compareBy<Assessment> { it.at!!.dateTime() }.thenBy { it.id }
            val nextQuiz = data.assessments.asSequence()
                .filter { it.kind == AssessmentKind.QUIZ && it.at?.dateTime()?.isAfter(now) == true }
                .minWithOrNull(examOrder)
            val nextExam = listOfNotNull(nextQuiz, nextPaper).minWithOrNull(examOrder)
            return TodayGlance(lesson, meal, following, nextExam)
        }
    }
}
