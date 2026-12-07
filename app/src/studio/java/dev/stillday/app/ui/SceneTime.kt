package dev.stillday.app.ui

import dev.stillday.domain.*
import java.time.Duration
import java.time.LocalDateTime

internal class SceneTime(val schedule: DaySchedule) {
    val minutes = Duration.between(schedule.wake, schedule.nextWake).toMinutes().toInt()
    val blocks = schedule.blocks.sortedWith(compareBy<DayBlock> { it.start }.thenBy { priority(it) }.thenBy { it.id })
    fun offset(at: LocalDateTime) = Duration.between(schedule.wake, at).toMinutes().toInt().coerceIn(0, minutes - 1)
    fun at(offset: Int): LocalDateTime = schedule.wake.plusMinutes(offset.coerceIn(0, minutes - 1).toLong())
    fun active(at: LocalDateTime): List<DayBlock> = blocks.filter { it.start <= at && at < it.end }
        .sortedWith(compareBy<DayBlock> { priority(it) }.thenBy { it.start }.thenBy { it.id })
    fun next(at: LocalDateTime) = blocks.firstOrNull { it.start > at }

    // The strip and the stage resolve overlaps in the same order.
    val bands: List<Pair<IntRange, DayBlockKind>> = blocks.flatMap { listOf(it.start, it.end) }
        .plus(listOf(schedule.wake, schedule.nextWake))
        .map { Duration.between(schedule.wake, it).toMinutes().toInt().coerceIn(0, minutes) }
        .distinct().sorted().zipWithNext().mapNotNull { (start, end) ->
            active(at(start)).firstOrNull()?.let { (start until end) to it.kind }
        }

    companion object {
        fun live(now: LocalDateTime, data: Snapshot, prefs: Preferences): SceneTime {
            val date = now.toLocalDate()
            val day = if (now < DayPlanner.wake(date, prefs)) date.minusDays(1) else date
            return SceneTime(DayPlanner.build(day, data, prefs))
        }

        private fun priority(block: DayBlock) = when (block.kind) {
            DayBlockKind.ASSESSMENT -> 0
            DayBlockKind.LAB, DayBlockKind.CLASS -> 1
            DayBlockKind.SLEEP -> 5
            DayBlockKind.PREPARATION, DayBlockKind.REST -> 4
            DayBlockKind.PROJECT, DayBlockKind.STUDY -> 3
            else -> 2
        }
    }
}
