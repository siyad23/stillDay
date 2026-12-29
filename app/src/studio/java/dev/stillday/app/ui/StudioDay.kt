package dev.stillday.app.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import dev.stillday.app.PlannerController
import dev.stillday.app.data.AppState
import dev.stillday.domain.*
import java.time.Duration
import java.time.LocalDateTime
import kotlinx.coroutines.launch

@Composable internal fun StudioDay(vm: PlannerController, state: AppState, open: (FormSpec) -> Unit, navigate: (String) -> Unit) {
    val now = currentPlannerTime(vm, state.preferences.timezone).withSecond(0).withNano(0)
    val today = now.toLocalDate()
    val beforeWake = now < DayPlanner.wake(today, state.preferences)
    val timeline = remember(today, beforeWake, state.data, state.preferences) { SceneTime.live(now,state.data,state.preferences) }
    val schedule = timeline.schedule
    var preview by rememberSaveable(schedule.date.toString()) { mutableStateOf<Int?>(null) }
    var picked by rememberSaveable(schedule.date.toString()) { mutableStateOf<String?>(null) }
    var scrubbing by remember { mutableStateOf(false) }
    val at = preview?.let(timeline::at) ?: now
    val active = timeline.active(at)
    val block = active.find { it.id == picked } ?: active.firstOrNull()
    val kind = block?.kind ?: DayBlockKind.REST
    val index = timeline.blocks.indexOf(block)
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val density = LocalDensity.current
    val largeText = density.fontScale > 1.3f || LocalWindowInfo.current.containerSize.height < with(density) { 640.dp.roundToPx() }
    var lastTouchId by remember { mutableStateOf<String?>(null) }
    fun select(offset: Int, chosen: DayBlock? = null) {
        val position = timeline.at(offset)
        val target = chosen ?: timeline.active(position).firstOrNull()
        val changedBlock = target?.id != (lastTouchId ?: block?.id)
        if (changedBlock) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        lastTouchId = target?.id
        picked = chosen?.id
        preview = timeline.offset(position)
        if (!largeText && changedBlock && target != null) scope.launch { list.scrollToItem(timeline.blocks.indexOf(target)) }
    }
    fun pick(target: DayBlock) = select(timeline.offset(target.start), target)
    fun action(target: DayBlock): (() -> Unit)? {
        if (target.kind == DayBlockKind.MEAL) return { open(Forms.mealOverride(vm,target.start.toLocalDate().toString(),target.title)) }
        return target.route?.let { { navigate(it) } }
    }
    val colors = MaterialTheme.colorScheme
    val accent = activityPalette(kind.category(),colors).accent
    val next = timeline.next(at)
    val title = when (kind) {
        DayBlockKind.MEAL -> block?.detail?.ifBlank { block.title }
        DayBlockKind.STUDY -> if (block?.manual == true) block.detail else block?.title
        else -> block?.title
    } ?: "Free time"
    val heading: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(dateLabel(schedule.date.toString()),Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            if (preview != null) TextButton(onClick = { preview=null; picked=null; lastTouchId=null
                val live = timeline.active(now).firstOrNull()
                if (!largeText && live != null) scope.launch { list.scrollToItem(timeline.blocks.indexOf(live)) }
            }) { Text("Back to now") }
            else Text("Sample day",style=MaterialTheme.typography.labelMedium,color=colors.onSurfaceVariant)
        }
        SceneArt(kind, Modifier.height(if (largeText) 84.dp else 104.dp), animate = !scrubbing)
        Text("Slide to preview", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        DayStrip(timeline, timeline.offset(at), title,
            timeline.blocks.getOrNull(index - 1)?.let { { pick(it) } },
            (if (index < 0) next else timeline.blocks.getOrNull(index + 1))?.let { { pick(it) } },
            onScrub = { scrubbing = it }) { select(it) }
        val headerDate = schedule.date
        val time = if (at.toLocalDate() == headerDate) timeLabel(at.toString()) else glanceStamp(at,headerDate.atStartOfDay())
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            Spacer(Modifier.size(8.dp).background(accent, CircleShape))
            Text(if (preview == null) "Now · $time" else "Preview · $time",color=accent,style=MaterialTheme.typography.labelLarge)
            Spacer(Modifier.weight(1f))
            block?.let { Text(blockTime(it),style=MaterialTheme.typography.labelMedium) }
        }
        val remaining = block?.let { Duration.between(at,it.end).toMinutes().coerceAtLeast(1) }
        val detail = when (kind) {
            DayBlockKind.CLASS, DayBlockKind.LAB -> block?.detail?.ifBlank { "Room not set" }
            DayBlockKind.REST -> next?.let { "Next · ${it.title} at ${timeLabel(it.start.toString())}" }
            DayBlockKind.MEAL -> block?.title
            DayBlockKind.STUDY -> if (block?.manual == true) "Study · Your selection" else block?.detail
            else -> block?.detail
        }
        val click = block?.let(::action)
        Column(Modifier.fillMaxWidth().then(if (click!=null) Modifier.clickable(onClickLabel=if(block.flexible) "Choose work" else "Open details",onClick=click) else Modifier)) {
            Text(title, fontFamily=FontFamily.SansSerif,fontWeight=FontWeight.Black,
                fontSize=25.sp, lineHeight=28.sp, letterSpacing=(-1.1).sp)
            Text(listOfNotNull(detail?.takeIf { it.isNotBlank() },remaining?.let { "${it}m left" }).joinToString("   ·   "),
                style=MaterialTheme.typography.titleMedium,color=accent)
        }
        for (other in active.filter { it != block }) {
            TextButton(onClick={ select(timeline.offset(at),other) }) { Text("Also scheduled · ${other.title}") }
        }
    }
    @Composable fun agendaRow(row: DayBlock) {
        val chosen = row == block
        Column(Modifier.fillMaxWidth().background(if(chosen) activityPalette(row.kind.category(),colors).badge else colors.background)
            .clickable { pick(row); if (largeText) scope.launch { list.scrollToItem(0) } }.semantics { selected = chosen }.padding(10.dp)) {
            Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Text(timeLabel(row.start.toString()),color=activityPalette(row.kind.category(),colors).accent,style=MaterialTheme.typography.labelLarge)
                Column { Text(row.title,fontWeight=FontWeight.SemiBold); if (chosen && row.detail.isNotBlank()) Text(row.detail,style=MaterialTheme.typography.bodySmall) }
            }
            if(chosen) action(row)?.let { go -> TextButton(onClick=go) { Text(if(row.flexible) "Choose work" else "Open details") } }
        }
        HorizontalDivider(color=colors.outlineVariant)
    }
    @Composable fun agendaFooter() {
        Text("Study left ${minutesLabel(schedule.copy(remainingFrom=now).studyMinutes)} · Project ${minutesLabel(schedule.copy(remainingFrom=now).projectMinutes)}",
            style=MaterialTheme.typography.bodyMedium)
        schedule.warnings.forEach { Text(it,style=MaterialTheme.typography.bodySmall) }
        Row { TextButton(onClick={navigate("Planning")}) { Text("Plan settings") }; TextButton(onClick={navigate("Calendar")}) { Text("Full calendar") } }
        SectionTitle("Meals", "Change one") { open(Forms.mealOverride(vm)) }
        LifeResolver.meals(schedule.date,state.data,state.preferences).forEach { meal ->
            ItemRow(meal.slot, if (meal.skipped) "Skipped" else meal.description, meal.time,
                onClick={ open(Forms.mealOverride(vm,schedule.date.toString(),meal.slot)) })
        }
    }
    if (!largeText) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            val maxSceneHeight = maxHeight * .65f
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Column(Modifier.heightIn(max = maxSceneHeight).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(5.dp)) { heading() }
                LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(bottom = 100.dp)) {
                    items(timeline.blocks, key = { it.id }) { agendaRow(it) }
                    item { agendaFooter() }
                }
                LaunchedEffect(schedule.date) {
                    if (index >= 0 && list.firstVisibleItemIndex == 0) list.scrollToItem(index)
                }
            }
        }
    } else {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal=20.dp),state=list, contentPadding = PaddingValues(bottom = 100.dp)) {
            item { Column(verticalArrangement=Arrangement.spacedBy(6.dp)) { heading() } }
            items(timeline.blocks,key={it.id}) { agendaRow(it) }
            item { agendaFooter() }
        }
    }
}

private fun glanceStamp(at: LocalDateTime,now: LocalDateTime) = if(at.toLocalDate()==now.toLocalDate()) timeLabel(at.toString())
    else "${dateLabel(at.toString())} · ${timeLabel(at.toString())}"

