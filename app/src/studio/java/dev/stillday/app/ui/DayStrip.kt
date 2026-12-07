package dev.stillday.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable internal fun DayStrip(timeline: SceneTime, minute: Int, selectedTitle: String, previous: (() -> Unit)?,
    next: (() -> Unit)?, onScrub: (Boolean) -> Unit, select: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val selectTime by rememberUpdatedState(select)
    val setScrubbing by rememberUpdatedState(onScrub)
    val bands = remember(timeline, colors) {
        timeline.bands.map { (range, kind) ->
            Triple(range.first.toFloat() / timeline.minutes, (range.last + 1f) / timeline.minutes,
                activityPalette(kind.category(), colors).accent)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { previous?.invoke() }, enabled = previous != null) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Previous activity")
        }
        Column(Modifier.weight(1f)) {
            Canvas(Modifier.fillMaxWidth().height(48.dp).semantics {
                contentDescription = "Preview day timeline"
                stateDescription = "${timeLabel(timeline.at(minute).toString())}, $selectedTitle"
                progressBarRangeInfo = ProgressBarRangeInfo(minute.toFloat(), 0f..(timeline.minutes-1).toFloat())
                setProgress { selectTime(it.roundToInt().coerceIn(0,timeline.minutes-1)); true }
            }.pointerInput(timeline) {
                detectTapGestures { selectTime((it.x/size.width*(timeline.minutes-1)).roundToInt()) }
            }.pointerInput(timeline) {
                fun move(x: Float) = selectTime((x/size.width*(timeline.minutes-1)).roundToInt().coerceIn(0,timeline.minutes-1))
                detectHorizontalDragGestures(
                    onDragStart = { setScrubbing(true); move(it.x) },
                    onDragEnd = { setScrubbing(false) },
                    onDragCancel = { setScrubbing(false) }
                ) { change, _ -> change.consume(); move(change.position.x) }
            }) {
                val h = 12.dp.toPx()
                val y = center.y-h/2f
                drawRoundRect(colors.surfaceVariant, Offset(0f,y),Size(size.width,h),CornerRadius(2.dp.toPx()))
                for ((a,b,tint) in bands) {
                    val width = (b-a)*size.width
                    if (width>0f) drawRect(tint.copy(alpha=.77f), Offset(a*size.width,y),Size((width-1f).coerceAtLeast(1f),h))
                }
                for (i in 0..8) {
                    val x = size.width*i/8
                    drawLine(colors.outline, Offset(x,y+h+3.dp.toPx()),Offset(x,y+h+6.dp.toPx()))
                }
                val x = (size.width*minute/(timeline.minutes-1)).coerceIn(2.dp.toPx(),size.width-2.dp.toPx())
                drawLine(colors.background,Offset(x,y-4.dp.toPx()),Offset(x,y+h+3.dp.toPx()),5.dp.toPx())
                drawLine(colors.onSurface,Offset(x,y-4.dp.toPx()),Offset(x,y+h+3.dp.toPx()),2.dp.toPx())
                drawCircle(colors.onSurface,3.dp.toPx(),Offset(x,y-5.dp.toPx()))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf(timeline.schedule.wake, timeline.at(timeline.minutes/2), timeline.schedule.nextWake).forEach {
                    val suffix = if (it.toLocalDate() > timeline.schedule.date) " +1d" else ""
                    Text(timeLabel(it.toString()) + suffix,style=MaterialTheme.typography.labelMedium)
                }
            }
        }
        IconButton(onClick = { next?.invoke() }, enabled = next != null) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Next activity")
        }
    }
}
