package dev.stillday.app.ui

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
