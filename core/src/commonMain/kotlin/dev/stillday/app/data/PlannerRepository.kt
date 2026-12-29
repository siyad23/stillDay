package dev.stillday.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.stillday.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import dev.stillday.app.backup.BackupContent
import dev.stillday.app.backup.LocalBackupChangedException
import java.io.File

val plannerJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

/** Only missing legacy fields inherit a room once; a new, explicitly blank slot stays blank. */
fun decodePlannerBackup(text: String): Backup {
    val backup = plannerJson.decodeFromString<Backup>(text)
    val raw = plannerJson.parseToJsonElement(text).jsonObject["data"]?.jsonObject?.get("rules")?.jsonArray.orEmpty()
    val legacyIds = raw.filter { "location" !in it.jsonObject }.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.content }.toSet()
    if (legacyIds.isEmpty()) return backup
    val courses = backup.data.courses.associateBy { it.id }
    return backup.copy(data = backup.data.copy(rules = backup.data.rules.map { r ->
        if (r.id in legacyIds) r.copy(location = courses[r.courseId]?.location.orEmpty()) else r
    }))
}
data class AppState(val data: Snapshot = Snapshot(), val preferences: Preferences = Preferences(), val ready: Boolean = false)

fun initialPreferences(stored: String?, data: Snapshot): Preferences = when {
    stored != null -> plannerJson.decodeFromString(stored)
    data == Snapshot() -> Preferences(theme = ThemeChoice.AMOLED)
    else -> Preferences()
}

/** Where planner records are stored. Android uses Room; the desktop app uses a journalled file. */
interface SnapshotStore {
    suspend fun load(): Snapshot
    /** Replaces every record in one transaction. */
    suspend fun replace(s: Snapshot)
    /** Writes the difference between [previous] and [next] in one transaction. */
    suspend fun update(previous: Snapshot, next: Snapshot)
}

/** What a repository write changed, so a platform can refresh what depends on it (Android: home-screen widgets). */
enum class PlannerChange { RECORDS, SETTINGS, ALL }

/**
 * Records live in [store]; settings and the device edit time in [settingsStore]; [journal] holds an authorized import
 * until it has been fully applied. [onChanged] runs after each successful write.
 */
class PlannerRepository(private val store: SnapshotStore,
    private val settingsStore: DataStore<androidx.datastore.preferences.core.Preferences>, journal: File,
    private val clock: Clock = Clock.systemUTC(), private val onChanged: (PlannerChange) -> Unit = {}) {
    private val mutex = Mutex()
    private val prefKey = stringPreferencesKey("preferences")
    /** When this device last changed records or settings (epoch ms). Device-local; exported so merges can pick the later edit. */
    private val editedKey = longPreferencesKey("edited_at")
    private val pendingImport = AtomicTextFile(journal)
    private val mutable = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = mutable.asStateFlow()
    fun today(): LocalDate = LocalDate.now(clock.withZone(ZoneId.of(mutable.value.preferences.timezone)))
    fun now(): LocalDateTime = LocalDateTime.now(clock.withZone(ZoneId.of(mutable.value.preferences.timezone)))

    suspend fun initialize() = mutex.withLock { if (!mutable.value.ready) loadStored() }

    /** Call with the mutex held. Afterwards the in-memory records match the database. */
    private suspend fun loadStored() {
        recoverPendingImport()
        if (mutable.value.ready) return
        val stored = settingsStore.data.first()[prefKey]
        val data = store.load()
        mutable.value = AppState(data, initialPreferences(stored, data), true)
    }

    suspend fun change(transform: (Snapshot) -> Snapshot) = mutex.withLock {
        loadStored()
        withContext(Dispatchers.IO) {
            val current = mutable.value.data
            val next = transform(current)
            if (next == current) return@withContext
            val previous = current.assessments.associateBy { it.id }
            next.assessments.filter { assessment ->
                previous[assessment.id]?.copy(obtainedMarks = assessment.obtainedMarks, maximumMarks = assessment.maximumMarks) != assessment
            }.forEach { ExamPlanning.validateAssessment(it, next) }
            Validation.snapshot(next)
            // A failed transaction rolls back. Cancellation must not separate a commit from the in-memory
            // records, because the next update compares against them.
            withContext(NonCancellable) {
                store.update(current, next)
                mutable.value = mutable.value.copy(data = next)
            }
            markEdited()
            onChanged(PlannerChange.RECORDS)
        }
    }

    suspend fun preferences(transform: (Preferences) -> Preferences) = mutex.withLock {
        loadStored()
        val prefs = transform(mutable.value.preferences)
        if (prefs == mutable.value.preferences) return@withLock
        Validation.preferences(prefs)
        settingsStore.edit { it[prefKey] = plannerJson.encodeToString(prefs); it[editedKey] = clock.millis() }
        mutable.value = mutable.value.copy(preferences = prefs)
        onChanged(PlannerChange.SETTINGS)
    }

    suspend fun setup(title: String, start: LocalDate, expectedEnd: LocalDate) {
        require(title.isNotBlank()) { "Enter your semester name, such as Semester 7." }
        require(!expectedEnd.isBefore(start)) { "Expected end date must follow the start date." }
        val semester = Semester(title = title.trim(), start = start.toString(), end = expectedEnd.toString())
        change { s -> s.copy(semesters = s.semesters + semester) }
        preferences { it.copy(onboardingComplete = true) }
    }

    suspend fun rememberPlan(plan: DailyPlan) = change { s ->
        val old = s.plans.associateBy { it.id }
        val currentIds = s.topics.map { it.id }.toSet()
        val selected = plan.items.filter { it.topic.id in currentIds && it.workSlotId == null }.map { item ->
            val id = "${plan.date}:${item.topic.id}"
            old[id]?.copy(kind = item.kind, minutes = item.minutes) ?: StudyPlanEntry(id, item.topic.id, plan.date.toString(), item.kind, item.minutes)
        }
        val deferred = plan.deferredTopicIds.filter { it in currentIds }.map { id ->
            val key = "${plan.date}:$id"
            old[key] ?: StudyPlanEntry(key, id, plan.date.toString(), StudyKind.REVIEW, 1)
        }
        // Rows for the plan's own date are always kept, so remembering the same plan again changes nothing.
        s.copy(plans = StudyPlanner.pruneHistory((s.plans + selected + deferred).associateBy { it.id }.values.toList(), s.topics, plan.date))
    }

    suspend fun review(item: StudyItem, rating: Rating, minutes: Int = item.minutes) = change { s ->
        val date = item.workSlotId?.let { manualStudyDate(it, item.topic.id, s) } ?: today()
        require(s.reviews.none { it.topicId == item.topic.id && if (item.workSlotId != null) it.workSlotId == item.workSlotId else it.date == date.toString() }) {
            "This topic is already recorded for this session. Use its chapter for extra practice."
        }
        val topic = s.topics.first { it.id == item.topic.id }
        val (updated, event) = StudyPlanner.recordReview(topic, date, rating, minutes,
            if (item.workSlotId != null) { if (topic.learned) StudyKind.REVIEW else StudyKind.NEW } else item.kind)
        s.copy(topics = s.topics.map { if (it.id == updated.id) updated else it }, reviews = s.reviews + event.copy(workSlotId = item.workSlotId),
            plans = s.plans.map { if (it.topicId == topic.id && it.date == date.toString()) it.copy(completed = true) else it })
    }

    suspend fun extraPractice(topic: Topic, rating: Rating, minutes: Int) = change { s ->
        val current = s.topics.first { it.id == topic.id }
        val (updated, event) = StudyPlanner.recordReview(current, today(), rating, minutes, if (current.learned) StudyKind.REVIEW else StudyKind.NEW)
        s.copy(topics = s.topics.map { if (it.id == topic.id) updated else it }, reviews = s.reviews + event)
    }

    suspend fun skip(item: StudyItem) = change { s ->
        val id = "${today()}:${item.topic.id}"
        s.copy(plans = s.plans.filterNot { it.id == id } + StudyPlanEntry(id, item.topic.id, today().toString(), item.kind, item.minutes, skipped = true),
            workSlots = s.workSlots.map { if (it.id == item.workSlotId) it.copy(topicIds = it.topicIds - item.topic.id) else it }
                .filterNot { it.mode == WorkMode.STUDY && it.topicIds.isEmpty() })
    }

    suspend fun solveProblem(topicId: String, rating: Rating, minutes: Int, difficulty: Int, nextMinutes: Int,
        solved: Boolean, planned: StudyItem? = null) = change { s ->
        val date = planned?.workSlotId?.let { manualStudyDate(it, topicId, s) } ?: today()
        if (planned != null) require(s.reviews.none { it.topicId == topicId &&
            if (planned.workSlotId != null) it.workSlotId == planned.workSlotId else it.date == date.toString() }) {
            "This problem is already recorded for this session. Use its chapter for another attempt."
        }
        val topic = s.topics.first { it.id == topicId }
        val (updated, event) = ProblemPractice.record(topic, date, rating, minutes, difficulty, nextMinutes, solved,
            planned?.kind ?: if (topic.learned) StudyKind.REVIEW else StudyKind.NEW)
        s.copy(topics = s.topics.map { if (it.id == topicId) updated else it }, reviews = s.reviews + event.copy(workSlotId = planned?.workSlotId),
            plans = s.plans.map { if (it.topicId == topicId && it.date == date.toString()) it.copy(completed = true, skipped = false) else it })
    }

    suspend fun saveWorkSlot(selection: WorkSlotAssignment) = change { data ->
        WorkSlots.validate(selection, data, state.value.preferences)
        data.copy(workSlots = data.workSlots.filterNot { it.id == selection.id } + selection,
            plans = data.plans.map { if (it.date == selection.date && it.topicId in selection.topicIds) it.copy(skipped = false) else it })
    }

    suspend fun clearWorkSlot(id: String) = change { it.copy(workSlots = it.workSlots.filterNot { row -> row.id == id }) }

    private fun manualStudyDate(id: String, topicId: String, data: Snapshot): LocalDate {
        val selection = data.workSlots.firstOrNull { it.id == id && it.mode == WorkMode.STUDY && topicId in it.topicIds }
            ?: error("This study selection has changed. Open its time slot again.")
        WorkSlots.validate(selection, data, state.value.preferences)
        val date = selection.start.dateTime().toLocalDate()
        require(date <= today()) { "Future sessions can be planned now and recorded on their study date." }
        return date
    }

    suspend fun chooseStudyTopics(topicIds: List<String>, keepDifficultCap: Boolean) {
        val date = today().toString()
        val s = state.value.data
        val courses = s.courses.associateBy { it.id }
        val chapters = s.chapters.associateBy { it.id }
        val focus = Recurrence.focus(today(), s, state.value.preferences).active
        val ids = topicIds.distinct()
        require(ids.all { id -> s.topics.any { it.id == id && !it.archived && (!focus || courses[chapters[it.chapterId]?.courseId]?.type == CourseType.THEORY) } }) { "Choose available theory topics while exam focus is active." }
        change { it.copy(plans = it.plans.map { row -> if (row.date == date && row.topicId in ids) row.copy(skipped = false) else row }) }
        preferences { it.copy(manualStudyDate = date, manualStudyTopicIds = ids, manualStudyHardCap = keepDifficultCap) }
    }

    suspend fun export(): String = mutex.withLock {
        recoverPendingImport()
        plannerJson.encodeToString(Backup(exportedAt = now().toString(), preferences = mutable.value.preferences, data = mutable.value.data,
            editedAt = settingsStore.data.first()[editedKey]))
    }

    private suspend fun markEdited() { settingsStore.edit { it[editedKey] = clock.millis() } }

    /**
     * Replaces all records and settings. With [keepDeviceSettings], as used by sync, this device's theme, notification
     * and alarm settings stay; a fresh install that has not finished setup takes them from the backup.
     */
    suspend fun import(text: String, expectedHash: String? = null, keepDeviceSettings: Boolean = false) = mutex.withLock {
        recoverPendingImport()
        val incoming = BackupContent.parse(text).backup
        val current = mutable.value.preferences
        val backup = if (keepDeviceSettings && mutable.value.ready && current.onboardingComplete)
            incoming.copy(preferences = SnapshotMerge.keepDeviceSettings(incoming.preferences, current)) else incoming
        val journal = if (backup === incoming) text else plannerJson.encodeToString(backup)
        if (expectedHash != null && BackupContent.parse(plannerJson.encodeToString(Backup(exportedAt = now().toString(),
            preferences = mutable.value.preferences, data = mutable.value.data))).hash != expectedHash) throw LocalBackupChangedException()
        withContext(Dispatchers.IO) { pendingImport.write(journal) }
        // Room replacement is a single transaction. Settings are written only after validation succeeds.
        store.replace(backup.data)
        settingsStore.edit { settings ->
            settings[prefKey] = plannerJson.encodeToString(backup.preferences)
            // The later of the two edits, so a merge after this import still sees the newest change.
            maxOf(settings[editedKey] ?: 0, backup.editedAt ?: 0).takeIf { it > 0 }?.let { settings[editedKey] = it }
        }
        mutable.value = AppState(backup.data, backup.preferences, true)
        pendingImport.delete()
        onChanged(PlannerChange.ALL)
    }

    /** Finish an authorized import before accepting later edits, even after a transient disk failure. */
    private suspend fun recoverPendingImport() {
        if (!pendingImport.exists()) return
        val backup = withContext(Dispatchers.IO) { BackupContent.parse(pendingImport.read()).backup }
        store.replace(backup.data)
        settingsStore.edit { it[prefKey] = plannerJson.encodeToString(backup.preferences) }
        mutable.value = AppState(backup.data, backup.preferences, true)
        pendingImport.delete()
        onChanged(PlannerChange.ALL)
    }

    suspend fun loadDemo() {
        change { DemoData.create(today()) }
        preferences { it.copy(onboardingComplete = true, demoData = true) }
    }
}
