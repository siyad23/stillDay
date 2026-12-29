package dev.stillday.app.desktop

import dev.stillday.app.data.AppState
import dev.stillday.app.data.PlannerRepository
import dev.stillday.domain.DayPlanner
import dev.stillday.domain.PlannedReminder
import dev.stillday.domain.ReminderCategory
import dev.stillday.domain.ReminderPlanner
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import java.time.Duration
import java.time.LocalDateTime

/** A reminder ready to show. [route] is the planner screen to open when it is clicked (same routes as Android widgets). */
data class ReminderNotice(val key: String, val title: String, val body: String, val route: String)

/**
 * Decides which reminders to show, using the same [ReminderPlanner] as Android so a changed or cancelled item never
 * produces a stale alert. Reminders are shown only while the app runs; ones missed by more than [grace] (the PC was
 * asleep or Stillday was closed) are skipped instead of arriving in a burst.
 */
class ReminderSchedule(private val grace: Duration = Duration.ofMinutes(30)) {
    private var lastCheck: LocalDateTime? = null
    private val delivered = mutableMapOf<String, LocalDateTime>()

    /**
     * Returns the reminders due since the previous check up to [now] and when to check next. The first check only
     * starts the clock, so opening the app does not replay earlier reminders.
     */
    fun check(now: LocalDateTime, state: AppState): Pair<List<ReminderNotice>, LocalDateTime?> {
        val planned = if (state.ready) ReminderPlanner.build(now, state.data, state.preferences) else emptyList()
        val since = lastCheck ?: now
        lastCheck = now
        delivered.entries.removeIf { it.value < now.minusDays(2) }
        val due = due(planned, since, now).filter { delivered.put("${it.key}@${it.at}", it.at) == null }
        return due.map { notice(it, state, now) } to next(planned, now)
    }

    /** Reminders whose time falls after [since] and no later than [now], at most [grace] old, earliest first. */
    fun due(planned: List<PlannedReminder>, since: LocalDateTime, now: LocalDateTime): List<PlannedReminder> {
        val oldest = maxOf(since, now.minus(grace))
        return planned.filter { it.at > oldest && it.at <= now }.sortedBy { it.at }
    }

    /** The earliest planned reminder after [now]. */
    fun next(planned: List<PlannedReminder>, now: LocalDateTime): LocalDateTime? = planned.filter { it.at > now }.minOfOrNull { it.at }

    private fun notice(item: PlannedReminder, state: AppState, now: LocalDateTime): ReminderNotice {
        val body = if (item.category == ReminderCategory.BRIEFING) runCatching {
            val plan = DayPlanner.studyPlan(now.toLocalDate(), state.data, state.preferences, now.withSecond(0).withNano(0))
            "${plan.items.size} study sessions \u00b7 ${plan.items.sumOf { it.minutes }} min${if (plan.focus) " \u00b7 exam focus" else ""}"
        }.getOrDefault(item.body) else item.body
        return ReminderNotice(item.key, item.title, body, item.route)
    }
}

/**
 * Runs [ReminderSchedule] while the app is open: it wakes for the next reminder, at least once a minute (so sleep and
 * clock changes are noticed), and whenever planner data or settings change. [notify] shows the notification.
 */
class DesktopReminders(private val repository: PlannerRepository, private val scope: CoroutineScope,
    private val notify: (ReminderNotice) -> Unit, private val now: () -> LocalDateTime = repository::now) {
    private val schedule = ReminderSchedule()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null

    fun start() {
        if (job != null) return
        job = scope.launch {
            launch {
                repository.state.filter { it.ready }.map { it.data to it.preferences }.distinctUntilChanged().collect { wake.trySend(Unit) }
            }
            while (isActive) {
                val state = repository.state.value
                val at = now()
                val (due, next) = runCatching { schedule.check(at, state) }.getOrElse { emptyList<ReminderNotice>() to null }
                // ReminderPlanner already applies the on/off switch and each category's rule.
                due.takeLast(3).forEach { notice -> runCatching { notify(notice) } }
                val wait = next?.let { Duration.between(at, it).toMillis() }?.coerceIn(250, 60_000) ?: 60_000
                withTimeoutOrNull(wait) { wake.receive() }
            }
        }
    }

    /** Re-reads planner data now, for example after the computer wakes. */
    fun refresh() { wake.trySend(Unit) }
}
