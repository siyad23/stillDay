package dev.stillday.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.stillday.app.PlannerController
import dev.stillday.app.backup.DriveBackupState
import dev.stillday.app.backup.DriveSync
import dev.stillday.app.data.PlannerRepository
import dev.stillday.app.data.SnapshotStore
import dev.stillday.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okio.Path.Companion.toPath
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** Taps through the real delete controls: a record's page button, and the delete at the end of its edit form. */
@OptIn(ExperimentalTestApi::class)
class DeleteFlowTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun close() { scope.cancel() }

    private class MemoryStore(@Volatile var data: Snapshot) : SnapshotStore {
        override suspend fun load() = data
        override suspend fun replace(s: Snapshot) { data = s }
        override suspend fun update(previous: Snapshot, next: Snapshot) { data = next }
    }

    private object NoDrive : DriveSync {
        override val state: StateFlow<DriveBackupState> = MutableStateFlow(DriveBackupState())
        override suspend fun disconnect() {}
        override fun onForeground() {}
    }

    private object Platform : PlatformServices {
        override val appVersion = "test"
        @Composable override fun BackHandler(enabled: Boolean, onBack: () -> Unit) {}
        @Composable override fun rememberNotificationPermission(onResult: (Boolean) -> Unit): (() -> Unit)? = null
        @Composable override fun rememberSystemNotificationSettings(): (() -> Unit)? = null
        @Composable override fun rememberPinWidget(): (() -> Unit)? = null
        @Composable override fun rememberCreateDocument(mimeType: String, onResult: (DocumentWriter?) -> Unit): (String) -> Unit = {}
        @Composable override fun rememberOpenDocument(onResult: (DocumentReader?) -> Unit): (Array<String>) -> Unit = {}
        @Composable override fun rememberDateTimePicker(): ((Boolean, String, (String) -> Unit) -> Unit)? = null
        @Composable override fun DriveBackupSection(setup: Boolean) {}
        @Composable override fun UpdateSettings() {}
        @Composable override fun UpdateHost(automatic: Boolean, openUpdates: Boolean) {}
        override val notificationSettings: (@Composable (dev.stillday.app.data.AppState, () -> Unit) -> Unit)? = null
        override val wakeAlarmControls: (@Composable (Preferences) -> Unit)? = null
        override val travelLocationEffects: (@Composable (Preferences, Int, (LocationCheck) -> Unit, () -> Unit) -> Unit)? = null
        override val travelPlaces: (@Composable (dev.stillday.app.data.AppState, LocationCheck, () -> Unit, (FormSpec) -> Unit) -> Unit)? = null
    }

    private object Resumed : LifecycleOwner {
        override val lifecycle: Lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }

    private val start = Snapshot(
        semesters = listOf(Semester("s", "Semester 7", "2026-10-01", "2027-03-01")),
        courses = listOf(Course("lab", "s", "Circuits lab", type = CourseType.LAB, labType = LabType.EXPERIMENT)),
        experiments = listOf(Experiment("e1", "", "Ohm's law", courseId = "lab"), Experiment("e2", "", "Diodes", courseId = "lab")),
        projects = listOf(Project("pr", "Build an app", "2027-02-01"), Project("other", "Keep me", "2027-02-20")),
        milestones = listOf(Milestone("m1", "pr", true, "Prototype", "2027-01-01"), Milestone("om", "other", true, "Plan", "2027-01-10")),
        todos = listOf(Todo("t1", "m1", "Screens"), Todo("t2", "m1", "Data"), Todo("ot", "om", "Write it down")),
        workSlots = listOf(WorkSlotAssignment("work:2027-01-04T15:00", "2027-01-04", "2027-01-04T15:00", "2027-01-04T16:00", WorkMode.PROJECT, todoId = "t2")))

    private val store = MemoryStore(start)

    private fun controller(): PlannerController {
        val clock = Clock.fixed(Instant.parse("2026-12-29T06:00:00Z"), ZoneOffset.UTC)
        val repository = PlannerRepository(store, PreferenceDataStoreFactory.createWithPath(scope = scope,
            produceFile = { folder.root.resolve("settings.preferences_pb").absolutePath.toPath() }), folder.root.resolve("journal.json"), clock)
        runBlocking { repository.initialize() }
        return PlannerController(repository, NoDrive, scope) {}
    }

    private fun ComposeUiTest.show(content: @Composable () -> Unit) = setContent {
        CompositionLocalProvider(LocalPlatformServices provides Platform, LocalLifecycleOwner provides Resumed) {
            StilldayTheme(ThemeChoice.PAPER) { Surface(color = MaterialTheme.colorScheme.background) { content() } }
        }
    }

    @Test fun confirmationTextListsWhatGoesWithTheRecord() {
        assertEquals("\"Build an app\" and its 2 milestones and 5 TODOs are deleted on every device. 1 chosen work slot goes back to automatic planning. This can't be undone.",
            deleteText("Build an app", Deletions.Impact(listOf("2 milestones", "5 TODOs"), listOf("1 chosen work slot goes back to automatic planning."))))
        assertEquals("\"Math\" and its 3 chapters, 40 classes and 1 assignment are deleted on every device. This can't be undone.",
            deleteText("Math", Deletions.Impact(listOf("3 chapters", "40 classes", "1 assignment"), emptyList())))
        assertEquals("\"Idea\" is deleted on every device. This can't be undone.", deleteText("Idea", Deletions.Impact(emptyList(), emptyList())))
    }

    @Test fun theProjectPageAsksFirstAndKeepChangesNothing() = runComposeUiTest {
        val vm = controller()
        show { val state by vm.state.collectAsState(); WorkScreen(vm, state, "pr", true, {}, {}) }
        onNodeWithText("Delete project").performScrollTo().performClick()
        onNodeWithText("Delete this project?").assertIsDisplayed()
        onNodeWithText("\"Build an app\" and its 1 milestone and 2 TODOs are deleted on every device. 1 chosen work slot goes back to automatic planning. This can't be undone.")
            .assertIsDisplayed()
        onNodeWithText("Keep").performClick()
        onNodeWithText("Delete this project?").assertDoesNotExist()
        assertEquals(start, store.data)

        onNodeWithText("Delete project").performScrollTo().performClick()
        onNodeWithText("Delete").performClick()
        waitUntil(timeoutMillis = 5_000) { store.data.projects.none { it.id == "pr" } }
        assertEquals(listOf("other"), store.data.projects.map { it.id })
        assertEquals(listOf("om"), store.data.milestones.map { it.id })
        assertEquals(listOf("ot"), store.data.todos.map { it.id })
        assertTrue(store.data.workSlots.isEmpty())
    }

    private fun ComposeUiTest.deleteThroughForm(spec: FormSpec, button: String, title: String, deleted: (Snapshot) -> Boolean) {
        var closed = false
        show { FormEditor(spec) { closed = true } }
        onNodeWithText(button).performScrollTo().performClick()
        onNodeWithText(title).assertIsDisplayed()
        onNodeWithText("Delete").performClick()
        waitUntil(timeoutMillis = 5_000) { deleted(store.data) }
        waitForIdle()
        assertTrue("the editor stays open after deleting", closed)
    }

    @Test fun aMilestoneIsDeletedFromItsEditFormWithItsTodos() = runComposeUiTest {
        val vm = controller()
        deleteThroughForm(Forms.milestone(vm, "pr", true, "2027-02-01", start.milestones.first { it.id == "m1" }), "Delete milestone",
            "Delete this milestone?") { s -> s.milestones.none { it.id == "m1" } }
        assertEquals(listOf("pr", "other"), store.data.projects.map { it.id })
        assertEquals(listOf("ot"), store.data.todos.map { it.id })
        assertTrue(store.data.workSlots.isEmpty())
    }

    @Test fun aTodoIsDeletedFromItsEditForm() = runComposeUiTest {
        val vm = controller()
        deleteThroughForm(Forms.todo(vm, start.milestones.first { it.id == "m1" }, start.todos.first { it.id == "t1" }), "Delete TODO",
            "Delete this TODO?") { s -> s.todos.none { it.id == "t1" } }
        assertEquals(listOf("t2", "ot"), store.data.todos.map { it.id })
        assertEquals(start.workSlots, store.data.workSlots)
    }

    @Test fun anExperimentIsDeletedFromItsEditForm() = runComposeUiTest {
        val vm = controller()
        deleteThroughForm(Forms.experiment(vm, "", start.experiments.first { it.id == "e1" }), "Delete experiment",
            "Delete this experiment?") { s -> s.experiments.none { it.id == "e1" } }
        assertEquals(listOf("e2"), store.data.experiments.map { it.id })
        assertEquals(start.courses, store.data.courses)
    }

    @Test fun aNewRecordsFormOffersNoDelete() {
        val vm = controller()
        val m = start.milestones.first()
        listOf(Forms.milestone(vm, "pr", true, "2027-02-01"), Forms.todo(vm, m), Forms.experiment(vm, courseId = "lab"), Forms.project(vm),
            Forms.semester(vm), Forms.routine(vm), Forms.travel(vm), Forms.meal(vm)).forEach { assertNull(it.title, it.delete) }
        listOf(Forms.milestone(vm, "pr", true, "2027-02-01", m), Forms.todo(vm, m, start.todos.first()),
            Forms.experiment(vm, "", start.experiments.first()), Forms.project(vm, start.projects.first()),
            Forms.semester(vm, start.semesters.first()), Forms.course(vm, "s", start.courses.first())).forEach { assertNotNull(it.title, it.delete) }
    }
}
