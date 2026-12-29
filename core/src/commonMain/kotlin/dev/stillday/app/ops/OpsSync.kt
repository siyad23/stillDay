package dev.stillday.app.ops

import dev.stillday.app.data.AtomicTextFile
import dev.stillday.app.data.PlannerRepository
import dev.stillday.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

enum class OpsSyncPhase { SIGNED_OUT, IDLE, SYNCING, SYNCED, PAUSED, ERROR }

/**
 * What Ops sync shows. [holds] are spreadsheets paused for the user to decide (by spreadsheet ID). [conflicts] are the
 * cells of the last sync that both sides changed; the sheet's value was kept. [lastSynced] is epoch ms.
 */
data class OpsSyncState(val phase: OpsSyncPhase = OpsSyncPhase.SIGNED_OUT, val account: String? = null, val message: String? = null,
    val holds: Map<String, OpsHold> = emptyMap(), val conflicts: List<OpsConflict> = emptyList(), val lastSynced: Long? = null,
    val errors: Map<String, String> = emptyMap())

/** The last agreed copy of each spreadsheet's rows. Device-local and never backed up: each device keeps its own. */
class OpsBaseStore(private val folder: File) {
    private val serializer = MapSerializer(String.serializer(), OpsBaseRow.serializer())
    private val json = Json { ignoreUnknownKeys = true }
    private fun file(spreadsheetId: String) = AtomicTextFile(File(folder, "$spreadsheetId.json"))

    @Synchronized fun read(spreadsheetId: String): Map<String, OpsBaseRow> = runCatching {
        file(spreadsheetId).takeIf { it.exists() }?.let { json.decodeFromString(serializer, it.read()) }
    }.getOrNull().orEmpty()

    @Synchronized fun write(spreadsheetId: String, base: Map<String, OpsBaseRow>) {
        folder.mkdirs()
        file(spreadsheetId).write(json.encodeToString(serializer, base))
    }

    @Synchronized fun delete(spreadsheetId: String) = file(spreadsheetId).delete()
}

/**
 * Keeps the linked spreadsheets and the app's Ops records the same, in both directions. The sheet is checked every
 * [interval] (the platform makes it short while Stillday is visible and null while it should pause), and an edit in the
 * app is written to the sheet about [debounceMillis] after it is made.
 *
 * A sync reads the sheet, plans with [OpsSheetSync], writes the sheet's edits, then stores the app's records only if
 * nobody edited them meanwhile; otherwise it runs again at once. The agreed copy is saved last, so an interrupted sync
 * is simply repeated.
 */
class OpsSync(private val repository: PlannerRepository, private val tokens: OpsTokens, private val api: SheetsApi,
    private val bases: OpsBaseStore, private val scope: CoroutineScope, private val interval: () -> Long?,
    private val debounceMillis: Long = 1_500, private val structureMillis: Long = 30 * 60_000L,
    private val now: () -> Long = System::currentTimeMillis) {
    private val mutable = MutableStateFlow(OpsSyncState(account = tokens.account, phase = if (tokens.account == null) OpsSyncPhase.SIGNED_OUT else OpsSyncPhase.IDLE))
    val state: StateFlow<OpsSyncState> = mutable.asStateFlow()
    private val mutex = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null
    private val infos = mutableMapOf<String, Pair<Long, SpreadsheetInfo>>()
    private val structures = mutableMapOf<String, Pair<Long, Map<Int, TabStructure>>>()
    /** The Ops records as this sync last stored them, so its own writes don't trigger another sync. */
    @Volatile private var stored: Pair<List<OpsTable>, List<OpsRow>>? = null

    private fun ops(s: Snapshot) = s.opsTables to s.opsRows

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            launch {
                // An edit in the app: write it to the sheet shortly after the last change.
                repository.state.filter { it.ready }.map { ops(it.data) }.distinctUntilChanged().drop(1)
                    .filter { it != stored }.collectLatest { delay(debounceMillis); wake.trySend(Unit) }
            }
            while (isActive) {
                syncAll()
                val wait = interval()
                if (wait == null) wake.receive() else withTimeoutOrNull(wait) { wake.receive() }
            }
        }
    }

    fun stop() { job?.cancel(); job = null }

    /** Checks now, for example when Stillday becomes visible or after the user links a sheet. */
    fun refresh() { wake.trySend(Unit) }

    /** The account changed (connected or disconnected). */
    fun accountChanged() {
        mutable.update { it.copy(account = tokens.account, phase = if (tokens.account == null) OpsSyncPhase.SIGNED_OUT else OpsSyncPhase.IDLE,
            message = null, errors = emptyMap()) }
        infos.clear(); structures.clear()
        refresh()
    }

    /** Links a spreadsheet after checking that this account can open it. Returns its title. */
    suspend fun link(text: String): String {
        val id = spreadsheetIdFrom(text) ?: throw IllegalArgumentException("Paste the link of a Google spreadsheet.")
        if (tokens.account == null) throw OpsAuthException("Connect Google Sheets first.")
        val info = api.info(id)
        require(info.tabs.any { it.synced }) {
            "\"${info.title}\" has no tab with a frozen header row. Freeze row 1 of each table tab (View → Freeze → 1 row), then link it again."
        }
        infos[id] = now() to info
        repository.preferences { p -> if (id in p.opsSpreadsheets) p else p.copy(opsSpreadsheets = p.opsSpreadsheets + id) }
        sync(id)
        return info.title
    }

    /** Stops syncing a spreadsheet and removes its rows from the app. The spreadsheet keeps everything. */
    suspend fun unlink(spreadsheetId: String) = mutex.withLock {
        repository.preferences { it.copy(opsSpreadsheets = it.opsSpreadsheets - spreadsheetId) }
        repository.change { OpsEdits.unlink(it, spreadsheetId) }
        bases.delete(spreadsheetId)
        infos.remove(spreadsheetId); structures.remove(spreadsheetId)
        mutable.update { it.copy(holds = it.holds - spreadsheetId, errors = it.errors - spreadsheetId) }
    }

    fun dismissConflicts() = mutable.update { it.copy(conflicts = emptyList()) }

    /** Answers a pause: take the sheet as it is, or write the app's rows back into it. */
    suspend fun resolve(spreadsheetId: String, choice: OpsHoldChoice) = sync(spreadsheetId, choice)

    suspend fun syncAll() {
        val ids = repository.state.value.preferences.opsSpreadsheets
        if (tokens.account == null || ids.isEmpty()) return
        for (id in ids) runCatching { sync(id) }
    }

    /** One spreadsheet, up to three passes when the app's records change while syncing. */
    suspend fun sync(spreadsheetId: String, choice: OpsHoldChoice? = null): Unit = mutex.withLock {
        if (tokens.account == null) { mutable.update { it.copy(phase = OpsSyncPhase.SIGNED_OUT) }; return@withLock }
        mutable.update { it.copy(phase = OpsSyncPhase.SYNCING) }
        try {
            repeat(3) { if (pass(spreadsheetId, choice)) { finish(spreadsheetId, null); return@withLock } }
            finish(spreadsheetId, null)
        } catch (e: CancellationException) { throw e
        } catch (e: OpsAuthException) {
            mutable.update { it.copy(phase = OpsSyncPhase.ERROR, message = e.message) }
            throw e
        } catch (e: Exception) {
            if (e is OpsAccessException || (e is IOException && "parse range" in e.message.orEmpty())) infos.remove(spreadsheetId)
            finish(spreadsheetId, e.message ?: "Ops couldn't reach Google Sheets. It will try again.")
            if (e !is IOException) throw e
        }
    }

    private fun finish(spreadsheetId: String, error: String?) = mutable.update { state ->
        val errors = if (error == null) state.errors - spreadsheetId else state.errors + (spreadsheetId to error)
        val phase = when {
            state.holds.isNotEmpty() -> OpsSyncPhase.PAUSED
            errors.isNotEmpty() -> OpsSyncPhase.ERROR
            else -> OpsSyncPhase.SYNCED
        }
        state.copy(phase = phase, errors = errors, message = errors.values.firstOrNull() ?: state.holds.values.firstOrNull()?.message,
            lastSynced = if (error == null) now() else state.lastSynced)
    }

    /** Returns false when the app's records changed during the pass, so it must run again. */
    private suspend fun pass(spreadsheetId: String, choice: OpsHoldChoice?): Boolean {
        val info = infos[spreadsheetId]?.takeIf { now() - it.first < 5 * 60_000L }?.second ?: api.info(spreadsheetId).also { infos[spreadsheetId] = now() to it }
        val cachedStructure = structures[spreadsheetId]?.takeIf { now() - it.first < structureMillis }?.second
        var read = api.values(info, cachedStructure.orEmpty())
        // Headers changed since the structure was read (or it never was): read choices and formulas again.
        if (cachedStructure == null || read.tabs.any { tab -> cachedStructure[tab.sheetId]?.headers != tab.headers }) {
            val fresh = api.structure(info)
            structures[spreadsheetId] = now() to fresh
            read = read.copy(tabs = read.tabs.map { tab -> fresh[tab.sheetId]?.let { tab.copy(choices = it.choices, readOnly = it.readOnly) } ?: tab })
        }
        val before = repository.state.value.data
        val plan = OpsSheetSync.plan(read, before.opsTables, before.opsRows, bases.read(spreadsheetId), choice)
        if (plan.hold != null) {
            mutable.update { it.copy(holds = it.holds + (spreadsheetId to plan.hold!!)) }
            return true
        }
        mutable.update { it.copy(holds = it.holds - spreadsheetId) }
        api.apply(spreadsheetId, plan.edits)

        var applied = false
        repository.change { current ->
            // Someone edited Ops records since the read: keep their edit and sync again rather than overwrite it.
            if (ops(current) != ops(before)) return@change current
            applied = true
            val others = current.opsTables.filter { it.spreadsheetId != spreadsheetId }
            val otherIds = others.map { it.id }.toSet()
            current.copy(opsTables = others + plan.tables, opsRows = current.opsRows.filter { it.tableId in otherIds } + plan.rows)
                .also { stored = ops(it) }
        }
        if (!applied) return false
        bases.write(spreadsheetId, plan.base)
        if (plan.conflicts.isNotEmpty() || choice != null) mutable.update { it.copy(conflicts = plan.conflicts) }
        return true
    }
}
