package dev.stillday.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.stillday.app.PlannerViewModel
import dev.stillday.app.data.AppState
import dev.stillday.domain.*
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

private enum class CalendarView(val label: String) { MONTH("Month"), WEEK("Week"), DAY("Day") }
private val primaryGroups = setOf(CalendarGroup.CLASSES, CalendarGroup.EXAMS, CalendarGroup.TASKS)
private val allGroups = CalendarGroup.entries.toSet()
private const val OVERVIEW = "Overview"
private const val ALL_EVENTS = "All"

@Composable fun CalendarScreen(vm: PlannerViewModel, state: AppState, open: (FormSpec) -> Unit, navigate: (String) -> Unit) {
    val now = currentPlannerTime(vm, state.preferences.timezone)
    val today = now.toLocalDate()
    var selected by rememberSaveable { mutableStateOf(today.toString()) }
    var mode by rememberSaveable { mutableStateOf(CalendarView.MONTH) }
    var monthFilter by rememberSaveable { mutableStateOf(OVERVIEW) }
    var weekFilter by rememberSaveable { mutableStateOf(ALL_EVENTS) }
    var dayFilter by rememberSaveable { mutableStateOf(ALL_EVENTS) }
    var suggestions by rememberSaveable { mutableStateOf(false) }
    val date = runCatching { DisplayDates.parse(selected) }.getOrDefault(today)
    val currentFilter = when (mode) {
        CalendarView.MONTH -> monthFilter
        CalendarView.WEEK -> weekFilter
        CalendarView.DAY -> dayFilter
    }
    val groups = when (currentFilter) {
        OVERVIEW -> primaryGroups
        ALL_EVENTS -> allGroups
        else -> setOf(CalendarGroup.entries.first { it.label == currentFilter })
    }
    val stateHolder = rememberSaveableStateHolder()
    val model = remember(state.data, state.preferences) { CalendarEvents(state.data, state.preferences) }
    val openEvent: (CalendarEvent) -> Unit = { event ->
        val slot = event.mealSlot
        if (slot != null) open(Forms.mealOverride(vm, event.date.toString(), slot))
        else event.route?.let(navigate)
    }
    val setDate: (LocalDate) -> Unit = { selected = it.toString() }
    fun move(direction: Long) {
        setDate(when (mode) {
            CalendarView.MONTH -> date.plusMonths(direction)
            CalendarView.WEEK -> date.plusWeeks(direction)
            CalendarView.DAY -> date.plusDays(direction)
        })
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.medium)
            .padding(3.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            for (view in CalendarView.entries) {
                val active = mode == view
                val colors = MaterialTheme.colorScheme
                Box(Modifier.weight(1f).heightIn(min = 44.dp).clip(MaterialTheme.shapes.small)
                    .background(if (active) colors.primary else colors.surfaceContainer)
                    .selectable(active, role = Role.Tab, onClick = { mode = view }),
                    contentAlignment = Alignment.Center) {
                    Text(view.label, color = if (active) colors.onPrimary else colors.onSurface, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { move(-1) }) {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Previous ${mode.label.lowercase()}")
            }
            val heading = if (mode == CalendarView.MONTH) date.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH))
                else dateLabel(date.toString())
            Text(heading, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = { move(1) }) {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Next ${mode.label.lowercase()}")
            }
            TextButton(onClick = { setDate(today) }) { Text("Go to today") }
        }
        OutlinedCalendarFilters(mode, currentFilter, onFilter = { value ->
            when (mode) {
                CalendarView.MONTH -> monthFilter = value
                CalendarView.WEEK -> weekFilter = value
                CalendarView.DAY -> dayFilter = value
            }
        })
        stateHolder.SaveableStateProvider(mode.name) {
            when (mode) {
                CalendarView.DAY -> {
                    val events = remember(model, date, groups, suggestions) { model.on(date, groups, suggestions) }
                    HourlyCalendar(date, now, state.preferences.timezone, events, suggestions, CalendarGroup.OTHER in groups,
                        onSuggestions = { suggestions = it }, openEvent = openEvent,
                        editMeals = { open(Forms.mealOverride(vm, date.toString())) }, dateControl = {
                            CalendarDateField(selected) { selected = it }
                        })
                }
                CalendarView.MONTH -> {
                    val month = YearMonth.from(date)
                    val dates = remember(month) { monthGrid(month) }
                    val events = remember(model, dates, groups) { dates.associateWith { model.on(it, groups) } }
                    MonthCalendar(month, dates, events, today, date, groups, select = {
                        setDate(it)
                        mode = CalendarView.DAY
                    }, dateControl = { CalendarDateField(selected) { selected = it } })
                }
                CalendarView.WEEK -> {
                    val monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                    val days = remember(monday) { List(7) { monday.plusDays(it.toLong()) } }
                    val events = remember(model, days, groups) { days.associateWith { model.on(it, groups, showSuggestedWork = true) } }
                    WeekCalendar(days, events, currentFilter, openEvent) { CalendarDateField(selected) { selected = it } }
                }
            }
        }
    }
}

@Composable private fun CalendarDateField(value: String, change: (String) -> Unit) {
    DateTimeField("Date", value, true, isError = runCatching { DisplayDates.parse(value) }.isFailure, onChange = change)
}

@Composable private fun OutlinedCalendarFilters(mode: CalendarView, current: String, onFilter: (String) -> Unit) {
    val filters = (if (mode == CalendarView.MONTH) listOf(OVERVIEW, ALL_EVENTS) else listOf(ALL_EVENTS)) +
        CalendarGroup.entries.map { it.label }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (option in filters) {
            FilterChip(current == option, { onFilter(option) }, label = { Text(option) },
                modifier = Modifier.semantics { contentDescription = "Calendar filter: $option" })
        }
    }
}

@Composable private fun MonthCalendar(month: YearMonth, dates: List<LocalDate>, eventsByDate: Map<LocalDate, List<CalendarEvent>>,
    today: LocalDate, selected: LocalDate, groups: Set<CalendarGroup>, select: (LocalDate) -> Unit, dateControl: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val enlarged = LocalDensity.current.fontScale > 1.3f
    val previewCount = if (enlarged) 2 else 3
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        dateControl()
        Row(Modifier.fillMaxWidth()) {
            for (weekday in DayOfWeek.entries) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Text(weekday.getDisplayName(if (enlarged) TextStyle.NARROW else TextStyle.SHORT, Locale.ENGLISH),
                    style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
        }
        Column(Modifier.fillMaxWidth().border(1.dp, colors.outlineVariant, MaterialTheme.shapes.large)
            .clip(MaterialTheme.shapes.large).background(colors.surfaceContainerLow)) {
            for (week in dates.chunked(7)) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    for (day in week) {
                        val events = eventsByDate.getValue(day)
                        val inMonth = YearMonth.from(day) == month
                        val previews = events.sortedByDescending { it.group == CalendarGroup.EXAMS && it.occupiesTime }.take(previewCount)
                        val overflow = events.size - previews.size
                        val dateDescription = buildString {
                            append(dateLabel(day.toString()))
                            if (day == today) append(", today")
                            if (events.isNotEmpty()) {
                                append(", ")
                                append(events.groupingBy { it.group }.eachCount().entries.joinToString { "${it.value} ${it.key.label.lowercase()}" })
                                previews.forEach { append(", ${it.title}") }
                            }
                        }
                        Column(Modifier.weight(1f).fillMaxHeight().heightIn(min = if (enlarged) 100.dp else 88.dp)
                            .background(if (day == selected) colors.surfaceVariant else colors.surfaceContainerLow)
                            .border(.5.dp, colors.outlineVariant)
                            .testTag("calendar-date-$day")
                            .semantics { contentDescription = dateDescription }
                            .clickable(role = Role.Button) { select(day) }.padding(horizontal = 3.dp, vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            val style = MaterialTheme.typography.labelMedium
                            if (day == today) Surface(color = colors.primary, contentColor = colors.onPrimary, shape = CircleShape) {
                                Text(day.dayOfMonth.toString(), Modifier.padding(horizontal = 5.dp), style = style)
                            } else Text(day.dayOfMonth.toString(), style = style, color = if (inMonth) colors.onSurface else colors.onSurfaceVariant)
                            previews.forEach { MonthEventLabel(it, enlarged) }
                            if (overflow > 0) Text("+$overflow", style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant, maxLines = 1)
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (group in CalendarGroup.entries.filter { it in groups }) {
                CalendarLegend(group.label, calendarAccent(group))
                if (group == CalendarGroup.CLASSES) CalendarLegend("Labs", calendarAccent(group, lab = true))
            }
        }
    }
}

@Composable private fun MonthEventLabel(event: CalendarEvent, enlarged: Boolean) {
    val colors = MaterialTheme.colorScheme
    val accent = if (event.exception) colors.onSurfaceVariant else calendarAccent(event.group, event.lab)
    Text(event.monthLabel, Modifier.fillMaxWidth()
        .background(accent.copy(alpha = .14f).compositeOver(colors.surfaceContainerLow), MaterialTheme.shapes.extraSmall)
        .padding(horizontal = 1.dp), color = accent, maxLines = 1, softWrap = false, textAlign = TextAlign.Center,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = if (enlarged) 9.sp else 10.sp,
            lineHeight = 16.sp, fontWeight = FontWeight.SemiBold))
}

@Composable private fun CalendarLegend(label: String, accent: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(7.dp).background(accent, CircleShape))
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable internal fun calendarAccent(group: CalendarGroup, lab: Boolean = false) =
    activityPalette(if (lab) ActivityCategory.STUDY else group.category, MaterialTheme.colorScheme).accent

@Composable private fun WeekCalendar(days: List<LocalDate>, entries: Map<LocalDate, List<CalendarEvent>>, filter: String,
    openEvent: (CalendarEvent) -> Unit, dateControl: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        dateControl()
        for (day in days) {
            SectionTitle(dateLabel(day.toString()))
            val events = entries.getValue(day)
            if (events.isEmpty()) Text(when (filter) {
                "Exams" -> "No quizzes or exams scheduled"
                "Classes" -> "No classes or labs scheduled"
                "Tasks" -> "No dated tasks"
                "Other routines" -> "No other routines scheduled"
                else -> "No scheduled activities"
            }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            events.forEach { event -> CalendarAgendaRow(day, event, openEvent) }
        }
    }
}

@Composable internal fun CalendarAgendaRow(day: LocalDate, event: CalendarEvent, openEvent: (CalendarEvent) -> Unit) {
    val start = event.start?.let { if (it.toLocalDate() < day) "00:00" else timeLabel(it.toString()) }
    val end = event.end?.let { if (it.toLocalDate() > day) "24:00" else timeLabel(it.toString()) }
    ActivityCard(event.title, event.detail, if (event.exception) ActivityCategory.REST else event.category,
        time = start, endTime = end, modifier = Modifier.calendarEventSemantics(event, day),
        onClick = if (event.route != null || event.mealSlot != null) ({ openEvent(event) }) else null)
}

internal fun Modifier.calendarEventSemantics(event: CalendarEvent, day: LocalDate): Modifier =
    if (event.route?.startsWith("work-slot:") == true) semantics {
        contentDescription = "Choose work for ${dateLabel(day.toString())} ${timeLabel(event.start.toString())}–${timeLabel(event.end.toString())}"
    } else this
