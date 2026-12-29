package dev.stillday.app.ui

import dev.stillday.domain.Snapshot
import kotlinx.serialization.Serializable

/** The Ops settings page: the Google account and the linked spreadsheets. Also a section of Settings. */
const val OPS_SETTINGS = "Ops settings"

/** Each main tab owns its page history; opening a detail never replaces its parent. */
@Serializable
data class PlannerNavigation(
    val selectedTab: String = "Today",
    val histories: Map<String, List<String>> = tabs.associateWith { listOf(it) }
) {
    /** A history saved before a tab existed has no entry for it; that tab starts at its root. */
    val stack: List<String> get() = histories[selectedTab] ?: listOf(selectedTab)
    val route: String get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1 || selectedTab != "Today"

    fun navigate(destination: String): PlannerNavigation = if (destination == route) this
        else copy(histories = histories + (selectedTab to (stack + destination)))

    fun selectTab(tab: String): PlannerNavigation {
        require(tab in tabs)
        return copy(selectedTab = tab, histories = if (tab == selectedTab) histories + (tab to listOf(tab)) else histories)
    }

    fun back(): PlannerNavigation = when {
        stack.size > 1 -> copy(histories = histories + (selectedTab to stack.dropLast(1)))
        selectedTab != "Today" -> copy(selectedTab = "Today", histories = histories + ("Today" to listOf("Today")))
        else -> this
    }

    /**
     * Closes pages whose record no longer exists (deleted here or on another device), with every page opened from
     * them, so each tab lands on the nearest page that is still there. A tab's root is never closed.
     */
    fun prune(exists: (String) -> Boolean): PlannerNavigation {
        val next = histories.mapValues { (_, stack) ->
            val gone = stack.indexOfFirst { !exists(it) }
            if (gone <= 0) stack else stack.take(gone)
        }
        return if (next == histories) this else copy(histories = next)
    }

    companion object {
        val tabs = listOf("Today", "Projects", "University", "Life", "Ops")

        /** Ops pages a link may open: the home, its settings, one entry ("ops:<rowId>") and one tab ("ops-tab:<tableId>"). */
        fun isOpsRoute(route: String): Boolean = route == "Ops" || route == OPS_SETTINGS ||
            route.startsWith("ops:") || route.startsWith("ops-tab:")
        fun start(destination: String?): PlannerNavigation {
            val root = when {
                destination in tabs -> destination!!
                destination?.startsWith("project:") == true -> "Projects"
                destination != null && isOpsRoute(destination) -> "Ops"
                else -> "Today"
            }
            val initial = PlannerNavigation(selectedTab = root)
            return if (destination.isNullOrEmpty() || destination == root) initial else initial.navigate(destination)
        }
    }
}

/** Whether a detail page's record is still there. Pages that are not about one record always exist. */
fun routeExists(route: String, data: Snapshot): Boolean {
    val id = route.substringAfter(':')
    return when (route.substringBefore(':', "")) {
        "semester" -> data.semesters.any { it.id == id }
        "course" -> data.courses.any { it.id == id }
        "chapter" -> data.chapters.any { it.id == id }
        "assessment" -> data.assessments.any { it.id == id }
        "experiment" -> data.experiments.any { it.id == id }
        "class" -> data.occurrences.any { it.id == id }
        "assignment" -> data.assignments.any { it.id == id }
        "project" -> data.projects.any { it.id == id }
        "exam-period" -> data.periods.any { it.id == id }
        else -> true
    }
}
