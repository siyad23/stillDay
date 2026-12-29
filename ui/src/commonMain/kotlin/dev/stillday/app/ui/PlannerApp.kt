package dev.stillday.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.stillday.app.PlannerController
import dev.stillday.domain.*
import java.time.LocalDate
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private data class AssessmentRequest(val courseId: String? = null, val assessment: Assessment? = null, val periodId: String? = null)

typealias StudioDayContent = @Composable (PlannerController, dev.stillday.app.data.AppState, Boolean, (FormSpec) -> Unit, (String) -> Unit) -> Unit
typealias StudioNavigation = @Composable (String, (String) -> Unit, (String) -> Unit, () -> Unit, @Composable () -> Unit) -> Unit

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun PlannerApp(vm: PlannerController, openUpdates: Boolean = false, initialRoute: String? = null,
    studioDay: StudioDayContent? = null, studioNavigation: StudioNavigation? = null) {
    var playable by rememberSaveable { mutableStateOf(true) }
    val state by vm.state.collectAsStateWithLifecycle()
    val destination = initialRoute?.takeIf { it in listOf("Today", "Projects", "Calendar", "University", "Life", "Planning", "Settings") ||
        PlannerNavigation.isOpsRoute(it) ||
        it.startsWith("class:") || it.startsWith("assessment:") || it.startsWith("assignment:") || it.startsWith("project:") || it.startsWith("exam-period:") || it.startsWith("work-slot:") || it.startsWith("experiment:") }
    var navigation by rememberSaveable(stateSaver = Saver<PlannerNavigation, String>(
        save = { Json.encodeToString(it) }, restore = { runCatching { Json.decodeFromString<PlannerNavigation>(it) }.getOrNull() })) {
        mutableStateOf(PlannerNavigation.start(if (openUpdates) "Settings" else destination))
    }
    val route = navigation.route
    val glassNavigation = studioNavigation?.takeIf { playable }
    val pageStates = rememberSaveableStateHolder()
    val navigate: (String) -> Unit = { navigation = navigation.navigate(it) }
    var form by remember { mutableStateOf<FormSpec?>(null) }
    var locationCheck by remember { mutableStateOf(LocationCheck.IDLE) }
    var locationRefresh by remember { mutableIntStateOf(0) }
    var returnPrompt by rememberSaveable { mutableStateOf(false) }
    var assessment by remember { mutableStateOf<AssessmentRequest?>(null) }
    var study by remember { mutableStateOf<StudyItem?>(null) }
    var chapterStudy by remember { mutableStateOf<Chapter?>(null) }
    val snack = remember { SnackbarHostState() }
    val platform = LocalPlatformServices.current
    val permission = platform.rememberNotificationPermission { allowed ->
        vm.preferences { it.copy(notifications = allowed, reminderSetupDone = true) }
    }
    val enableNotifications = { permission?.invoke() ?: vm.preferences { it.copy(notifications = true) } }
    LaunchedEffect(vm) { vm.events.collect { snack.showSnackbar(it) } }
    LaunchedEffect(returnPrompt, form, assessment, study, chapterStudy) {
        if (returnPrompt && form == null && assessment == null && study == null && chapterStudy == null) {
            returnPrompt = false
            val visit = vm.state.value.preferences.locationVisit
            if (visit?.place == Place.OTHER && visit.plannedReturn == null) form = returnForm(vm, visit)
        }
    }
    if (state.ready && state.preferences.onboardingComplete && studioDay == null) {
        platform.travelLocationEffects?.invoke(state.preferences, locationRefresh, { locationCheck = it }) { returnPrompt = true }
    }
    LaunchedEffect(state.ready, state.preferences.onboardingComplete) {
        if (state.ready && !state.preferences.onboardingComplete) navigation = PlannerNavigation()
    }
    LaunchedEffect(state.ready, state.data) {
        if (state.ready) navigation = navigation.prune { routeExists(it, state.data) }
    }
    platform.BackHandler(navigation.canGoBack) { navigation = navigation.back() }
    StilldayTheme(state.preferences.theme) {
        if (state.ready && studioDay == null) DriveBackupLifecycle(vm)
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            if (!state.ready) {
                Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) { CircularProgressIndicator() }
            } else if (!state.preferences.onboardingComplete) {
                Onboarding(vm)
            } else {
                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    snackbarHost = { SnackbarHost(snack) },
                    topBar = {
                        if (route != "Today" || glassNavigation == null) TopAppBar(title = { Text(if (route.startsWith("work-slot:")) "Time slot" else if (route.startsWith("exam-period:")) "Exam routine"
                            else if (route.startsWith("ops-tab:")) state.data.opsTables.find { it.id == route.substringAfter(':') }?.title ?: "Ops"
                            else if (route.contains(':')) route.substringBefore(':').pretty() else if (route == "Today") "stillday" else route,
                            style = MaterialTheme.typography.headlineSmall) },
                            navigationIcon = { if (navigation.stack.size > 1) IconButton(onClick = { navigation = navigation.back() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
                            actions = {
                                val actionColors = IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                    contentColor = MaterialTheme.colorScheme.onSurface)
                                if (route == "Today") FilledTonalIconButton(onClick = { navigate("Calendar") }, colors = actionColors) {
                                    Icon(Icons.Outlined.CalendarMonth, "Open calendar")
                                }
                                if (route in listOf("Today", "Calendar")) FilledTonalIconButton(onClick = { assessment = AssessmentRequest() }, colors = actionColors) {
                                    Icon(Icons.Outlined.Add, "Quick add quiz")
                                }
                                FilledTonalIconButton(onClick = { navigate("Settings") }, colors = actionColors) {
                                    Icon(Icons.Outlined.Tune, "Settings")
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
                    },
                    bottomBar = {
                        if (glassNavigation == null) {
                            PlannerTabBar(navigation.selectedTab) { navigation = navigation.selectTab(it) }
                        }
                    },
                    floatingActionButton = {}
                ) { padding ->
                    Box(Modifier.padding(padding)) {
                        val open: (FormSpec) -> Unit = { form = it }
                        val page: @Composable () -> Unit = { pageStates.SaveableStateProvider("${navigation.selectedTab}:$route") { when {
                            studioDay != null && playable && route in listOf("Today", "Day plan") ->
                                studioDay(vm, state, route == "Day plan", open, navigate)
                            route == "Today" -> TodayScreen(vm, state, open, navigate)
                            route == "Day plan" -> TodayPlanScreen(vm, state, open, navigate)
                            route == "Study" -> TodayStudyScreen(vm, state, open, navigate) { study = it }
                            route == "Tasks" -> TodayTasksScreen(vm, state, open, navigate)
                            route == "Calendar" -> CalendarScreen(vm, state, open, navigate)
                            route == "University" -> UniversityScreen(vm, state, open, navigate)
                            route == "Life" -> LifeScreen(vm, state, open, locationCheck) { locationRefresh++ }
                            route == "Planning" -> Page { DayPlanningControls(vm, state, open) }
                            route == "Projects" -> ProjectsScreen(vm, state, open, navigate)
                            route == "Ops" -> OpsScreen(vm, state, navigate)
                            route == OPS_SETTINGS -> Page { OpsSettingsSection(vm, state) }
                            route.startsWith("ops-tab:") -> OpsTabScreen(vm, state, route.substringAfter(':'), navigate) { navigation = navigation.back() }
                            route.startsWith("ops:") -> OpsEntryScreen(vm, state, route.substringAfter(':')) { navigation = navigation.back() }
                            route == "Settings" && studioDay != null -> Page {
                                SectionTitle("Compare layouts")
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(playable, { playable = true }, { Text("Studio") })
                                    FilterChip(!playable, { playable = false }, { Text("Original") })
                                }
                                SectionTitle("Appearance")
                                ThemeChoice.entries.forEach { theme ->
                                    ThemeOption(theme, theme.name.pretty(), state.preferences.theme == theme) {
                                        vm.preferences { it.copy(theme = theme) }
                                    }
                                }
                            }
                            route == "Settings" -> SettingsScreen(vm, state, open, navigate = navigate, onEnableNotifications = enableNotifications)
                            route == "Notifications" -> platform.notificationSettings?.invoke(state, enableNotifications)
                            route.startsWith("work-slot:") -> WorkSlotScreen(vm, state, route.substringAfter(':'), navigate)
                            route.startsWith("semester:") -> SemesterScreen(vm, state, route.substringAfter(':'), open, navigate)
                            route.startsWith("exam-period:") -> ExamRoutineScreen(vm, state, route.substringAfter(':'), open, navigate,
                                onAssessment = { id, old -> assessment = AssessmentRequest(id, old, route.substringAfter(':')) })
                            route.startsWith("course:") -> CourseScreen(vm, state, route.substringAfter(':'), open, navigate,
                                onAssessment = { id, old -> assessment = AssessmentRequest(id, old) })
                            route.startsWith("chapter:") -> ChapterScreen(vm, state, route.substringAfter(':'), open, { chapterStudy = it })
                            route.startsWith("assessment:") -> AssessmentScreen(vm, state, route.substringAfter(':'), { assessment = AssessmentRequest(it.courseId, it) })
                            route.startsWith("experiment:") -> ExperimentScreen(vm, state, route.substringAfter(':'), open, navigate)
                            route.startsWith("class:") -> OccurrenceScreen(vm, state, route.substringAfter(':'), open, navigate)
                            route.startsWith("assignment:") -> WorkScreen(vm, state, route.substringAfter(':'), false, open, navigate)
                            route.startsWith("project:") -> WorkScreen(vm, state, route.substringAfter(':'), true, open, navigate)
                        } } }
                        if (glassNavigation == null) page()
                        else glassNavigation(navigation.selectedTab, { navigation = navigation.selectTab(it) }, navigate,
                            { assessment = AssessmentRequest() }, page)
                    }
                }
            }
            form?.let { FormEditor(it) { form = null } }
            assessment?.let { request -> AssessmentEditor(vm, request.courseId, request.assessment, request.periodId) { assessment = null } }
            study?.let { item -> StudyDialog(vm, item) { study = null } }
            chapterStudy?.let { ChapterStudyDialog(vm, state, it) { chapterStudy = null } }
            if (studioDay == null && state.ready && state.preferences.onboardingComplete) platform.UpdateHost(automatic = !state.preferences.demoData, openUpdates = openUpdates)
            if (state.ready && state.preferences.onboardingComplete && !state.preferences.demoData && !state.preferences.reminderSetupDone) {
                AlertDialog(onDismissRequest = { vm.preferences { it.copy(reminderSetupDone = true) } }, title = { Text("A quiet daily briefing") },
                    text = { Text("Get one morning plan, plus reminders before classes, assessments and deadlines. Change the timing in Settings.") },
                    confirmButton = { TextButton(onClick = {
                        permission?.invoke() ?: vm.preferences { it.copy(notifications = true, reminderSetupDone = true) }
                    }) { Text("Enable reminders") } },
                    dismissButton = { TextButton(onClick = { vm.preferences { it.copy(reminderSetupDone = true) } }) { Text("Later") } })
            }
        }
    }
}

@Composable private fun Onboarding(vm: PlannerController) {
    var form by remember { mutableStateOf<FormSpec?>(null) }
    var localSetup by rememberSaveable { mutableStateOf(false) }
    val drive by vm.driveBackup.state.collectAsStateWithLifecycle()
    Page {
        Spacer(Modifier.height(24.dp))
        Text("stillday", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text("A little less\nto decide.", style = MaterialTheme.typography.displaySmall)
        Text("Your classes, study plan, meals and everyday tasks. One quiet place to know what comes next.",
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(20.dp))
        LocalPlatformServices.current.DriveBackupSection(setup = true)
        if (localSetup || drive.link != null) QuietCard {
            Text("Start with your semester", style = MaterialTheme.typography.titleLarge)
            Text(if (drive.link != null) "Your semester and future changes will be backed up automatically." else "Your data stays on this device until you connect Google Drive or export a backup.", style = MaterialTheme.typography.bodyMedium)
            Button(onClick = { form = FormSpec("Add your current semester", listOf(
                FormField("title", "Semester name", helper = "For example, Semester 7 or Year 3 — Semester 1."),
                FormField("start", "Start date", vm.repository.today().toString()),
                FormField("end", "Expected end date")),
                "Start with whichever semester you are in. Only this semester is created; add later semesters when their dates are known.") { v ->
                val title = v.required("title"); val start = v.dateValue("start").date(); val end = v.dateValue("end").date()
                require(!end.isBefore(start)) { "Expected end date must follow the start date." }
                vm.action { vm.repository.setup(title, start, end) }
            } }, modifier = Modifier.fillMaxWidth()) { Text("Add my semester") }
        }
        if (!localSetup && drive.link == null) TextButton(onClick = { localSetup = true }) { Text("Continue on this device") }
        OutlinedButton(onClick = { vm.action { vm.driveBackup.disconnect(); vm.repository.loadDemo() } }, modifier = Modifier.fillMaxWidth()) { Text("Explore a sample semester") }
        Text("2h study on regular days · 6h during exam focus\nBoth are adjustable in Settings.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    form?.let { FormEditor(it) { form = null } }
}
