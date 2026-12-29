package dev.stillday.app.ui

import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.stillday.app.PlannerController
import dev.stillday.app.R
import dev.stillday.app.data.AppState
import dev.stillday.domain.*
import java.time.LocalDateTime
import java.time.LocalTime

private enum class LandingMode { NOW, UPCOMING, CAROUSEL }
private val activityTypeface = FontFamily(Font(R.font.barlow_condensed_black))
private val timeTypeface = FontFamily(Font(R.font.barlow_condensed_semibold))

@Composable internal fun StudioLanding(vm: PlannerController, state: AppState, open: (FormSpec) -> Unit, navigate: (String) -> Unit) {
    val now = currentPlannerTime(vm, state.preferences.timezone).withSecond(0).withNano(0)
    dailyStudyPlan(vm, state, now)
    val date = now.toLocalDate()
    val beforeWake = now < DayPlanner.wake(date, state.preferences)
    val timeline = remember(date, beforeWake, state.data, state.preferences) {
        SceneTime.live(now, state.data, state.preferences)
    }
    val current = timeline.active(now).firstOrNull()
    var mode by rememberSaveable(timeline.schedule.date.toString()) { mutableStateOf(LandingMode.NOW) }
    var selectedId by rememberSaveable(timeline.schedule.date.toString()) { mutableStateOf<String?>(null) }
    var details by rememberSaveable { mutableStateOf(false) }
    val blocks = timeline.blocks
    val selected = blocks.find { it.id == selectedId } ?: current ?: timeline.next(now) ?: blocks.firstOrNull()
    val active = if (mode == LandingMode.CAROUSEL) selected else current
    val kind = active?.kind ?: DayBlockKind.REST
    val colors = MaterialTheme.colorScheme
    val accent = activityPalette(kind.category(), colors).accent
    val view = LocalView.current
    val compact = mode != LandingMode.NOW
    val largeText = LocalDensity.current.fontScale > 1.3f

    fun home() {
        mode = LandingMode.NOW
        selectedId = null
        details = false
    }
    fun step(direction: Int) {
        if (blocks.isEmpty()) return
        val index = blocks.indexOf(selected)
        selectedId = blocks[Math.floorMod(index + direction, blocks.size)].id
        details = false
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }
    val blankTap: () -> Unit = {
        if (mode == LandingMode.CAROUSEL) step(1)
        else if (blocks.isNotEmpty()) {
            selectedId = (current ?: timeline.next(now) ?: blocks.first()).id
            details = false
            mode = LandingMode.CAROUSEL
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }
    val modelTap: () -> Unit = {
        when (mode) {
            LandingMode.NOW -> mode = LandingMode.UPCOMING
            LandingMode.UPCOMING -> home()
            LandingMode.CAROUSEL -> details = !details
        }
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }
    val blankAction by rememberUpdatedState(blankTap)
    BackHandler(compact) { home() }
    val dark = colors.background.luminance() < .5f
    val scroll = rememberScrollState()
    LaunchedEffect(mode) { scroll.scrollTo(0) }
    BoxWithConstraints(Modifier.fillMaxSize()
        .pointerInput(timeline.schedule.date) { detectTapGestures(onTap = { blankAction() }, onDoubleTap = { home() }) }
        .semantics {
            customActions = listOf(CustomAccessibilityAction(
                if (mode == LandingMode.CAROUSEL) "Next activity" else "Browse today's activities"
            ) { blankTap(); true }) + if (compact) listOf(CustomAccessibilityAction("Back to now") { home(); true }) else emptyList()
        }) {
        val short = maxHeight < 650.dp
        val airy = !largeText && !short
        val inset by animateDpAsState(if (compact) 12.dp else if (airy) maxHeight * .12f else 8.dp, spring(stiffness = 330f))
        val stageHeight by animateDpAsState(
            if (compact) { if (airy) 231.dp else 154.dp }
            else if (airy) maxHeight * .42f else maxHeight * .32f, spring(stiffness = 330f))
        Canvas(Modifier.matchParentSize()) {
            drawRect(Brush.verticalGradient(listOf(colors.background, colors.background,
                colors.primary.copy(alpha = if (dark) .12f else .08f))))
            drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = if (dark) .13f else .09f), Color.Transparent),
                center = Offset(center.x, size.height * .40f), radius = size.width * .65f),
                radius = size.width * .65f, center = Offset(center.x, size.height * .40f))
        }
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(start = 22.dp, end = 22.dp, bottom = 108.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(inset))
            if (mode == LandingMode.CAROUSEL) {
                val index = blocks.indexOf(selected) + 1
                Row(Modifier.fillMaxWidth().heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { step(-1) }, enabled = blocks.size > 1) {
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Previous activity")
                    }
                    Text("${dateLabel(timeline.schedule.date.toString())}  ·  $index of ${blocks.size}",
                        Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge)
                    IconButton(onClick = { step(1) }, enabled = blocks.size > 1) {
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Next activity")
                    }
                    IconButton(onClick = { home() }) { Icon(Icons.Outlined.Close,"Back to now") }
                }
            }
            val modelLabel = when (mode) {
                LandingMode.NOW -> "Show upcoming activities and meal"
                LandingMode.UPCOMING -> "Hide upcoming activities and meal"
                LandingMode.CAROUSEL -> if (details) "Hide activity details" else "Show activity details"
            }
            TouchableModel(kind, active?.id, modelLabel, modelTap, blankTap, { home() },
                Modifier.fillMaxWidth(if (largeText) .68f else .83f).widthIn(max = 420.dp).height(stageHeight))
            val title = active?.displayTitle() ?: "Free time"
            Text(title, modifier = Modifier.fillMaxWidth().semantics { heading() },
                fontFamily = activityTypeface, fontSize = if (airy && !compact) 65.sp else 43.sp,
                lineHeight = if (airy && !compact) 59.sp else 42.sp,
                letterSpacing = (-.5).sp, textAlign = TextAlign.Center, color = colors.onSurface)
            val time = active?.let(::blockTime) ?: timeline.next(now)?.let { "Until ${timeLabel(it.start.toString())}" }
            if (time != null) Text(time, fontFamily = timeTypeface,
                fontSize = if (airy && !compact) 31.sp else 24.sp,
                color = accent, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))

            AnimatedVisibility(mode == LandingMode.UPCOMING, enter = fadeIn(), exit = fadeOut()) {
                UpcomingActivities(vm, now, timeline, state, open, navigate)
            }
            AnimatedVisibility(mode == LandingMode.CAROUSEL && details && active != null, enter = fadeIn(), exit = fadeOut()) {
                active?.let {
                    StudioActivityDetails(vm, it, state, open, navigate)
                }
            }
        }
    }
}

private fun DayBlock.displayTitle(): String =
    if (kind == DayBlockKind.STUDY && manual && detail.isNotBlank()) detail else title

@Composable private fun UpcomingActivities(vm: PlannerController, now: LocalDateTime, timeline: SceneTime, state: AppState,
    open: (FormSpec) -> Unit, navigate: (String) -> Unit) {
    val activities = timeline.blocks.filter {
        it.start > now && it.kind !in listOf(DayBlockKind.PREPARATION, DayBlockKind.MEAL, DayBlockKind.REST)
    }.take(3)
    val meal = remember(now, state.data, state.preferences) {
        (0L..1L).flatMap { offset ->
            val date = now.toLocalDate().plusDays(offset)
            LifeResolver.meals(date, state.data, state.preferences).filterNot { it.skipped }.map {
                GlanceMeal(it, date.atTime(LocalTime.parse(it.time)))
            }
        }.filter { it.start > now }.minByOrNull { it.start }
    }
    Column(Modifier.fillMaxWidth().padding(top = 23.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Up next", style = MaterialTheme.typography.titleMedium)
        if (activities.isEmpty()) Text("No more activities in this day plan", style = MaterialTheme.typography.bodyMedium)
        for (block in activities) {
            ItemRow(block.displayTitle(), if (block.kind in listOf(DayBlockKind.CLASS, DayBlockKind.LAB)) block.detail else "",
                timeLabel(block.start.toString()), block.kind.category(), block.route?.let { { navigate(it) } })
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        Text("Upcoming meal", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
        if (meal == null) Text("No upcoming meal", style = MaterialTheme.typography.bodyMedium)
        else ItemRow(meal.value.slot, meal.value.description,
            if (meal.start.toLocalDate() == now.toLocalDate()) meal.value.time else "Tomorrow · ${meal.value.time}",
            ActivityCategory.MEAL, onClick = { open(Forms.mealOverride(vm, meal.start.toLocalDate().toString(), meal.value.slot)) })
    }
}

@Composable private fun StudioActivityDetails(vm: PlannerController, block: DayBlock, state: AppState, open: (FormSpec) -> Unit, navigate: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val classCode = if (block.kind in listOf(DayBlockKind.LAB,DayBlockKind.CLASS))
            state.data.occurrences.find { "class:${it.id}" == block.route }?.let { row ->
                state.data.courses.find { it.id == row.courseId }?.code
            } else null
        val info = listOfNotNull(classCode?.takeIf { it.isNotBlank() }, block.detail.takeIf { it.isNotBlank() && it != block.displayTitle() })
        if (info.isNotEmpty()) Text(info.joinToString(" · "), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Text(minutesLabel(block.minutes), style = MaterialTheme.typography.bodyMedium)
        block.route?.let { route ->
            val isMeal = block.kind == DayBlockKind.MEAL
            TextButton(onClick = {
                if (isMeal) open(Forms.mealOverride(vm, block.start.toLocalDate().toString(), block.title))
                else navigate(route)
            }) {
                Text(if (block.flexible) "Choose work" else if (isMeal) "Change meal" else "Open details")
            }
        }
    }
}

@Composable private fun TouchableModel(kind: DayBlockKind, itemId: String?, label: String, tap: () -> Unit, outside: () -> Unit,
    reset: () -> Unit, modifier: Modifier = Modifier) {
    var yaw by remember(itemId) { mutableFloatStateOf(-18f) }
    var pitch by remember(itemId) { mutableFloatStateOf(0f) }
    var pressed by remember { mutableStateOf(false) }
    var fallback by remember { mutableStateOf(false) }
    var renderer by remember { mutableStateOf<StudioModelView?>(null) }
    val press by animateFloatAsState(if (pressed) 1f else 0f, spring(dampingRatio = .54f, stiffness = 430f))
    val arrive = remember { Animatable(0f) }
    LaunchedEffect(itemId) {
        arrive.snapTo(-24f)
        arrive.animateTo(0f, spring(dampingRatio = .66f, stiffness = 185f))
    }
    val onTap by rememberUpdatedState(tap)
    val onOutside by rememberUpdatedState(outside)
    val onReset by rememberUpdatedState(reset)
    Box(modifier
        .semantics {
            contentDescription = "Activity 3D model"
            role = Role.Button
            onClick(label) { onTap(); true }
            customActions = listOf(CustomAccessibilityAction("Turn model") { yaw += 45f; true })
        }
        .pointerInput(Unit) {
            fun hitsModel(point: Offset) = renderer?.containsModel(point.x/size.width,point.y/size.height) ?: true
            var onObject = true
            detectTapGestures(onPress = {
                onObject = hitsModel(it)
                pressed = onObject
                try { tryAwaitRelease() } finally { pressed = false }
            }, onTap = { if (onObject) onTap() else onOutside() }, onDoubleTap = { onReset() })
        }
        .pointerInput(itemId) {
            detectDragGestures { change, amount ->
                change.consume()
                yaw = (yaw + amount.x * .50f) % 360f
                pitch = (pitch + amount.y * .18f).coerceIn(-30f,25f)
            }
        }, contentAlignment = Alignment.Center) {
        if (fallback) SceneArt(kind, Modifier.fillMaxSize())
        else {
            Canvas(Modifier.matchParentSize()) {
                val w = size.width * .76f
                val h = size.height * .13f
                val at = Offset(center.x, center.y + size.width * .21f)
                drawOval(Brush.radialGradient(listOf(Color.Black.copy(alpha = .25f), Color.Transparent),
                    at, w / 2f), Offset(at.x - w/2f, at.y - h/2f), Size(w,h))
            }
            AndroidView(factory = { StudioModelView(it) { fallback = true }.also { view -> renderer = view } }, modifier = Modifier.fillMaxSize(),
                update = { it.show(ModelPose(kind, yaw + arrive.value, pitch, press)) }, onRelease = { it.dispose() })
        }
    }
}
