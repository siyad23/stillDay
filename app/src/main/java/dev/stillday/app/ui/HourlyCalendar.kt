package dev.stillday.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

@Composable internal fun HourlyCalendar(day: LocalDate, now: LocalDateTime, zone: String, events: List<CalendarEvent>,
    showSuggestedWork: Boolean, canShowSuggestedWork: Boolean, onSuggestions: (Boolean) -> Unit,
    openEvent: (CalendarEvent) -> Unit, editMeals: () -> Unit, dateControl: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale
    val hourHeight = if (fontScale > 1.3f) 144.dp else 112.dp
    val blocks = remember(day, events) { hourBlocks(day, events) }
    val allDay = remember(events) { events.filter { !it.occupiesTime && !it.deadline } }
    val deadlines = remember(events) { events.filter { it.deadline } }
    val nowLine = if (day == now.toLocalDate()) minuteInDay(day, now) else null
    val jumpMinute = (nowLine ?: listOfNotNull(blocks.firstOrNull { it.event.category != ActivityCategory.SLEEP }?.from,
        deadlines.firstOrNull()?.start?.let { minuteInDay(day, it) }).minOrNull() ?: 480f)
    val initialOffset = with(LocalDensity.current) { (hourHeight * ((jumpMinute - 28f).coerceAtLeast(0f) / 60f)).roundToPx() }
    val scroll = key(day) { rememberScrollState(initialOffset) }
    var showAllDay by rememberSaveable(day.toString()) { mutableStateOf(false) }
    var deadlineMinute by rememberSaveable(day.toString()) { mutableStateOf<Int?>(null) }
    val shownDeadlines = deadlineMinute?.let { selected -> deadlines.filter { minuteInDay(day, requireNotNull(it.start)).toInt() == selected } }
    Column(Modifier.fillMaxSize()) {
        dateControl()
        if (canShowSuggestedWork) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Show suggested work", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Switch(showSuggestedWork, onSuggestions, modifier = Modifier.semantics { contentDescription = "Show suggested work" })
                TextButton(onClick = editMeals) { Text("Meals") }
            }
        }
        if (allDay.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val first = allDay.first()
                Text(if (allDay.size == 1) "All day · ${first.title}" else "All day · ${allDay.size} items",
                    Modifier.weight(1f).padding(start = 2.dp), style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = { showAllDay = !showAllDay }) { Text(if (showAllDay) "Hide" else "Show all day") }
            }
            if (showAllDay) {
                Column(Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    allDay.forEach { CalendarAgendaRow(day, it, openEvent) }
                }
            }
        }
        val offset = ZoneId.of(zone).rules.getOffset(day.atTime(12, 0)).id
        HorizontalDivider()
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(bottom = 12.dp)) {
            val labelWidth = if (fontScale > 1.3f) 72.dp else 50.dp
            val deadlineWidth = if (deadlines.isNotEmpty()) 40.dp else 0.dp
            val scheduleWidth = (maxWidth - labelWidth - deadlineWidth).coerceAtLeast(1.dp)
            Box(Modifier.fillMaxWidth().height(hourHeight * 24 + 23.dp)) {
                for (hour in 0..23) {
                    Text("${hour.toString().padStart(2, '0')}:00", Modifier.offset(y = hourHeight * hour + 1.dp),
                        style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
                Text(if (offset == "Z") "UTC" else "UTC$offset", Modifier.offset(y = hourHeight * 24),
                    style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                Canvas(Modifier.fillMaxWidth().height(hourHeight * 24)) {
                    val gutter = labelWidth.toPx()
                    for (hour in 0..24) {
                        val y = hourHeight.toPx() * hour
                        drawLine(colors.outlineVariant, Offset(gutter, y), Offset(size.width, y))
                    }
                    drawLine(colors.outlineVariant, Offset(gutter, 0f), Offset(gutter, size.height))
                }
                for (block in blocks) {
                    val laneWidth = scheduleWidth / block.lanes
                    val height = hourHeight * ((block.until - block.from) / 60f)
                    HourEvent(day, block.event, height,
                        Modifier.offset(x = labelWidth + laneWidth * block.lane + 1.dp, y = hourHeight * (block.from / 60f))
                            .width((laneWidth - 2.dp).coerceAtLeast(1.dp)).height(height),
                        openEvent)
                }
                if (nowLine != null) {
                    val nowColor = colors.primary
                    Canvas(Modifier.fillMaxWidth().height(hourHeight * 24).semantics { contentDescription = "Current time" }) {
                        val y = hourHeight.toPx() * nowLine / 60f
                        drawLine(nowColor, Offset(labelWidth.toPx(), y), Offset(size.width, y), 1.5.dp.toPx())
                        drawCircle(nowColor, 3.dp.toPx(), Offset(labelWidth.toPx(), y))
                    }
                }
                for ((minute, items) in deadlines.groupBy { minuteInDay(day, requireNotNull(it.start)).toInt() }) {
                    val description = items.joinToString { it.title } + " · " + timeLabel(items.first().start.toString())
                    Box(Modifier.offset(x = labelWidth + scheduleWidth, y = hourHeight * (minute / 60f) - 12.dp)
                        .size(width = 40.dp, height = 27.dp).clip(CircleShape)
                        .background(colors.tertiaryContainer)
                        .clickable { if (items.size == 1) openEvent(items.single()) else deadlineMinute = minute }
                        .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
                        if (items.size == 1) Icon(Icons.Outlined.Flag, null, Modifier.size(15.dp))
                        else Text(items.size.toString(), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
    if (!shownDeadlines.isNullOrEmpty()) AlertDialog(onDismissRequest = { deadlineMinute = null },
        title = { Text("Deadlines at " + timeLabel(shownDeadlines.first().start.toString())) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                shownDeadlines.forEach { CalendarAgendaRow(day, it) { event -> deadlineMinute = null; openEvent(event) } }
            }
        }, confirmButton = { TextButton(onClick = { deadlineMinute = null }) { Text("Close") } })
}

@Composable private fun HourEvent(day: LocalDate, event: CalendarEvent, height: Dp, modifier: Modifier, openEvent: (CalendarEvent) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val accent = if (event.group == CalendarGroup.EXAMS || event.lab) calendarAccent(event.group, event.lab)
        else activityPalette(event.category, colors).accent
    val fill = accent.copy(alpha = .28f).compositeOver(colors.surfaceContainer)
    val style = MaterialTheme.typography.labelLarge
    val detailStyle = MaterialTheme.typography.labelSmall
    val density = LocalDensity.current
    val titleLine = with(density) { style.lineHeight.toDp() }
    val detailLine = with(density) { detailStyle.lineHeight.toDp() }
    val showRange = height >= titleLine + detailLine + 4.dp
    val verticalPadding = if (showRange) 4.dp else 0.dp
    val showDetail = event.detail.isNotBlank() && height >= titleLine * 2 + detailLine * 2 + verticalPadding
    val titleSpace = height - verticalPadding - detailLine * ((if (showRange) 1 else 0) + (if (showDetail) 1 else 0))
    val info = dayEventTime(day, event)
    val shape = MaterialTheme.shapes.extraSmall
    val clickable = event.route != null || event.mealSlot != null
    Box(modifier.clip(shape).background(fill)
        .then(if (clickable) Modifier.clickable { openEvent(event) } else Modifier)
        .calendarEventSemantics(event, day)
        .semantics(mergeDescendants = true) {
            if (!showRange) contentDescription = "${event.title}, $info"
        }) {
        Box(Modifier.fillMaxHeight().width(3.dp).background(accent))
        if (height >= titleLine) {
            Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 3.dp, top = verticalPadding / 2)) {
                Text(event.title, style = style, color = colors.onSurface,
                    maxLines = (titleSpace / titleLine).toInt().coerceAtLeast(1))
                if (showRange) Text(info, style = detailStyle, color = colors.onSurfaceVariant, maxLines = 1)
                if (showDetail) Text(event.detail, style = detailStyle,
                    color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private fun dayEventTime(day: LocalDate, event: CalendarEvent): String {
    val start = requireNotNull(event.start)
    val end = requireNotNull(event.end)
    val from = if (start.toLocalDate() < day) "00:00" else timeLabel(start.toString())
    val until = if (end.toLocalDate() > day) "24:00" else timeLabel(end.toString())
    return "$from–$until"
}
