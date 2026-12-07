package dev.stillday.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.stillday.domain.*
import java.time.LocalDateTime

private val timelineHiddenKinds = setOf(DayBlockKind.PREPARATION, DayBlockKind.REST, DayBlockKind.SLEEP)

internal fun dashboardActivities(now: LocalDateTime, blocks: List<DayBlock>): List<DayBlock> =
    blocks.asSequence()
        .filter { it.end > now && it.kind !in timelineHiddenKinds }
        .distinctBy { it.id }
        .sortedBy { it.start }
        .take(4)
        .toList()

@Composable internal fun TodayDashboard(now: LocalDateTime, data: Snapshot, glance: TodayGlance,
    blocks: List<DayBlock>, sample: Boolean, openMeal: (String, String) -> Unit, navigate: (String) -> Unit,
    notice: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val day = now.toLocalDate()
    val lesson = glance.lesson
    val course = data.courses.find { it.id == lesson?.courseId }
    val kind = if (course?.type == CourseType.LAB) "lab" else "class"
    val lessonLabel = when {
        lesson == null -> "Classes"
        lesson.start.dateTime() <= now -> "${kind.replaceFirstChar(Char::uppercase)} now"
        else -> "Next $kind"
    }
    val lessonTime = lesson?.let { row ->
        val start = row.start.dateTime()
        val end = row.end.dateTime()
        val date = if (start.toLocalDate() == day) null else dateLabel(row.start)
        val endDate = if (start.toLocalDate() == end.toLocalDate()) "" else "${dateLabel(row.end)} "
        listOfNotNull(date, "${timeLabel(row.start)}–$endDate${timeLabel(row.end)}").joinToString("\n")
    }
    val meal = glance.meal
    val mealTime = meal?.let {
        val date = if (it.start.toLocalDate() == day) null else dateLabel(it.start.toString())
        listOfNotNull(date, it.value.time).joinToString("\n")
    }
    val mealLabel = when {
        meal == null -> "Meals"
        meal.start <= now -> "${meal.value.slot} now"
        else -> "Next meal · ${meal.value.slot}"
    }
    val agenda = dashboardActivities(now, blocks)
    Page {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(dateLabel(day.toString()), style = MaterialTheme.typography.displaySmall, modifier = Modifier.semantics { heading() })
            if (sample) Text("Sample day", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
        BoxWithConstraints {
            val stacked = maxWidth < 340.dp || LocalDensity.current.fontScale > 1.25f
            val classTile: @Composable (Modifier) -> Unit = { modifier ->
                DashboardTile(lessonLabel, course?.name ?: if (lesson != null) kind.replaceFirstChar(Char::uppercase) else "No upcoming classes",
                    lesson?.location?.ifBlank { "Room not set" }, lessonTime, ActivityCategory.CLASS, TileClass,
                    modifier, lesson?.let { { navigate("class:${it.id}") } })
            }
            val mealTile: @Composable (Modifier) -> Unit = { modifier ->
                DashboardTile(mealLabel, meal?.value?.description ?: "No upcoming meals", null, mealTime,
                    ActivityCategory.MEAL, TileMeal, modifier, meal?.let {
                        { openMeal(it.start.toLocalDate().toString(), it.value.slot) }
                    })
            }
            if (stacked) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                classTile(Modifier.fillMaxWidth())
                mealTile(Modifier.fillMaxWidth())
            } else Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                classTile(Modifier.weight(1f).fillMaxHeight())
                mealTile(Modifier.weight(1f).fillMaxHeight())
            }
        }
        DashboardShortcuts(navigate)
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Today’s activity", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f).semantics { heading() })
            TextButton(onClick = { navigate("Day plan") }) { Text("Full schedule") }
        }
        if (agenda.isEmpty()) EmptyState("Nothing else on the schedule", "Open Day plan to see the full day.")
        else Column {
            agenda.forEachIndexed { index, block ->
                val action: (() -> Unit)? = when {
                    block.kind == DayBlockKind.MEAL -> { { openMeal(block.start.toLocalDate().toString(), block.title) } }
                    else -> block.route?.let { route -> { navigate(route) } }
                }
                val courseLabel = when (block.kind) {
                    DayBlockKind.ASSESSMENT -> data.assessments.find { "assessment:${it.id}" == block.route }
                        ?.let { assessment -> data.courses.find { it.id == assessment.courseId }?.assessmentLabel() }
                    else -> null
                }
                DashboardActivity(block, now, courseLabel, index > 0, index < agenda.lastIndex, action)
            }
        }
        notice()
    }
}

@Composable private fun DashboardTile(label: String, title: String, detail: String?, time: String?,
    category: ActivityCategory, fill: Color, modifier: Modifier, action: (() -> Unit)?) {
    val content: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Icon(category.icon, null, Modifier.size(17.dp))
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            }
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (detail != null) Text(detail, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.weight(1f))
            if (time != null || action != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                    if (time != null) Text(time, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                    if (action != null) Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(16.dp))
                }
            }
        }
    }
    val shape = MaterialTheme.shapes.large
    val height = modifier.heightIn(min = 146.dp).testTag(if (category == ActivityCategory.CLASS) "class-glance" else "meal-glance")
    if (action == null) Surface(height, shape, fill, TileInk, content = content)
    else Surface(action, height, shape = shape, color = fill, contentColor = TileInk, content = content)
}

@Composable private fun DashboardShortcuts(navigate: (String) -> Unit) {
    val shortcuts = listOf("Day plan" to Icons.Outlined.Schedule, "Study" to Icons.Outlined.AutoStories, "Tasks" to Icons.Outlined.Checklist)
    BoxWithConstraints {
        val stacked = maxWidth < 300.dp || LocalDensity.current.fontScale > 1.4f
        if (stacked) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            shortcuts.forEach { (name, icon) -> DashboardShortcut(name, icon, Modifier.fillMaxWidth()) { navigate(name) } }
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            shortcuts.forEach { (name, icon) -> DashboardShortcut(name, icon, Modifier.weight(1f)) { navigate(name) } }
        }
    }
}

@Composable private fun DashboardShortcut(name: String, icon: ImageVector, modifier: Modifier, action: () -> Unit) {
    Surface(onClick = action, modifier = modifier, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            Icon(icon, null, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(6.dp))
            Text(name, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable private fun DashboardActivity(block: DayBlock, now: LocalDateTime, courseLabel: String?,
    hasPrevious: Boolean, hasNext: Boolean, action: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val category = block.kind.category()
    val palette = activityPalette(category, colors)
    val active = block.start <= now && block.end > now
    val details = listOfNotNull(courseLabel, block.detail.takeIf {
        it.isNotBlank() && (block.kind in listOf(DayBlockKind.CLASS, DayBlockKind.LAB, DayBlockKind.MEAL, DayBlockKind.ASSESSMENT) || block.manual)
    }).joinToString(" · ")
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)
        .then(if (action != null) Modifier.clickable(onClick = action) else Modifier),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(38.dp).fillMaxHeight()) {
            Canvas(Modifier.matchParentSize()) {
                if (hasPrevious || hasNext) drawLine(colors.outline,
                    Offset(center.x, if (hasPrevious) 0f else center.y),
                    Offset(center.x, if (hasNext) size.height else center.y),
                    strokeWidth = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())))
            }
            Box(Modifier.align(Alignment.Center).size(32.dp).background(palette.badge, CircleShape), contentAlignment = Alignment.Center) {
                Icon(category.icon, null, Modifier.size(16.dp), tint = palette.accent)
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(block.title, style = MaterialTheme.typography.titleMedium)
            if (details.isNotBlank()) Text(details, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (active) Surface(color = ActiveLime, contentColor = TileInk, shape = CircleShape) {
                Text("Now", Modifier.padding(horizontal = 9.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
            }
            if (block.start.toLocalDate() != now.toLocalDate()) {
                Text(dateLabel(block.start.toString()), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
            Text(timeLabel(block.start.toString()), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
    }
}
