package dev.stillday.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.stillday.app.PlannerController
import dev.stillday.app.data.AppState
import dev.stillday.app.ops.OpsSyncPhase
import dev.stillday.app.ops.OpsSyncState
import dev.stillday.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.temporal.ChronoUnit

private const val DEADLINES = "Deadlines"
private const val MORE = "More"
/** Long tabs show this many rows until asked for the rest, so a big tracker opens quickly. */
private const val PAGE_ROWS = 60

@Composable private fun opsSyncState(vm: PlannerController): OpsSyncState? =
    vm.ops?.let { it.state.collectAsStateWithLifecycle().value }

/** The Ops home: sync status and decisions, then deadlines or one kind of tracker at a time. */
@OptIn(ExperimentalLayoutApi::class)
@Composable fun OpsScreen(vm: PlannerController, state: AppState, navigate: (String) -> Unit) {
    val ops = vm.ops
    val sync = opsSyncState(vm)
    val data = state.data
    val today = vm.repository.today()
    val items = remember(data.opsTables, data.opsRows, today) { OpsView.items(data, today) }
    val kinds = remember(data.opsTables) { OpsModel.kindsPresent(data.opsTables) }
    var savedFilter by rememberSaveable { mutableStateOf(DEADLINES) }
    val filter = savedFilter.takeIf { it == DEADLINES || it == MORE || kinds.any { kind -> kind.name == it } } ?: DEADLINES
    var adding by remember { mutableStateOf<OpsTable?>(null) }
    val linked = state.preferences.opsSpreadsheets
    Page {
        if (ops != null && sync != null) {
            OpsSyncStatus(sync, linked.isNotEmpty(), refresh = { ops.refresh() }) { navigate(OPS_SETTINGS) }
            sync.holds.forEach { (spreadsheetId, hold) ->
                QuietCard {
                    CategoryHeading(ActivityCategory.OPS, "Sync paused")
                    Text(hold.message, style = MaterialTheme.typography.bodyMedium)
                    Text("Choose which copy to keep. Nothing changes until you do.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FilledTonalButton(onClick = { vm.action { ops.resolve(spreadsheetId, OpsHoldChoice.ACCEPT_SHEET) } },
                        modifier = Modifier.fillMaxWidth()) { Text("Use the sheet as it is") }
                    OutlinedButton(onClick = { vm.action { ops.resolve(spreadsheetId, OpsHoldChoice.RESTORE_SHEET) } },
                        modifier = Modifier.fillMaxWidth()) { Text("Put the rows back") }
                }
            }
            if (sync.conflicts.isNotEmpty()) QuietCard {
                Text(OpsModel.conflictNote(sync.conflicts.size), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { ops.dismissConflicts() }, contentPadding = PaddingValues(0.dp)) { Text("Dismiss") }
            }
            if (linked.isEmpty() && data.opsTables.isEmpty()) EmptyState("Keep your trackers in one place",
                "Ops shows the PhD positions, jobs and competitions you track in Google Sheets. Shortlisted entries and the ones " +
                    "you are applying to reach Today and Calendar. Edit here or in the sheet; both stay the same.",
                "Set up Google Sheets") { navigate(OPS_SETTINGS) }
            else if (sync.phase == OpsSyncPhase.SIGNED_OUT) EmptyState("Connect Google Sheets",
                "Ops is paused until your Google account is connected." + if (data.opsRows.isNotEmpty()) " Entries below are from the last sync." else "",
                "Connect") { navigate(OPS_SETTINGS) }
        } else if (data.opsTables.isEmpty()) {
            EmptyState("Ops isn't available here", "Google Sheets trackers can be linked in the Android and Windows apps.")
        }
        if (data.opsTables.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val options = listOf(DEADLINES to DEADLINES) + kinds.map { it.name to it.label } + listOf(MORE to MORE)
                options.forEach { (key, label) ->
                    FilterChip(filter == key, { savedFilter = key }, label = { Text(label) },
                        modifier = Modifier.semantics { contentDescription = "Ops filter: $label" })
                }
            }
            when (filter) {
                DEADLINES -> {
                    val groups = remember(items, today) { OpsModel.deadlines(items, today) }
                    if (groups.isEmpty()) EmptyState("No deadlines to watch",
                        "Entries you shortlist or start applying to appear here with their deadlines. Open an entry and change its status to track it.")
                    groups.forEach { (window, rows) ->
                        SectionTitle(window.label)
                        OpsRows(rows, today, deadlines = true) { navigate("ops:$it") }
                    }
                }
                MORE -> {
                    val tables = OpsModel.moreTables(data.opsTables)
                    if (tables.isEmpty()) EmptyState("No other tabs", "Logs, reference lists and tabs Ops doesn't recognise appear here.")
                    else QuietCard {
                        tables.forEach { table ->
                            val count = data.opsRows.count { it.tableId == table.id }
                            ItemRow(table.title, "${table.spreadsheetTitle} · ${OpsView.kind(table).label} · ${if (count == 1) "1 row" else "$count rows"}",
                                category = ActivityCategory.OPS) { navigate("ops-tab:${table.id}") }
                        }
                    }
                }
                else -> OpsKindList(state, OpsKind.valueOf(filter), items, today, ops != null, navigate) { adding = it }
            }
        }
    }
    adding?.let { table -> OpsEntryEditor(vm, state, table, null) { adding = null } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun OpsSyncStatus(sync: OpsSyncState, hasLinks: Boolean, refresh: () -> Unit, settings: () -> Unit) {
    val now by produceState(System.currentTimeMillis()) { while (true) { delay(30_000); value = System.currentTimeMillis() } }
    val error = sync.phase == OpsSyncPhase.ERROR
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(OpsModel.syncLine(sync.phase, sync.account, sync.message, sync.lastSynced, now), style = MaterialTheme.typography.bodyMedium,
            color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (hasLinks && sync.phase != OpsSyncPhase.SIGNED_OUT && sync.phase != OpsSyncPhase.SYNCING) TextButton(onClick = refresh) { Text("Sync now") }
            TextButton(onClick = settings) { Text("Manage sheets") }
        }
    }
}

/** One kind of tracker, such as PhD: stage filter, search, then each of its tabs with an Add entry action. */
@Composable private fun OpsKindList(state: AppState, kind: OpsKind, items: List<OpsItem>, today: LocalDate, editable: Boolean,
    navigate: (String) -> Unit, add: (OpsTable) -> Unit) {
    var stage by rememberSaveable(kind) { mutableStateOf(OpsModel.StageFilter.ALL) }
    var query by rememberSaveable(kind) { mutableStateOf("") }
    val tables = state.data.opsTables.filter { OpsView.kind(it) == kind }.sortedWith(compareBy({ it.spreadsheetTitle }, { it.position }))
    OpsFilters(stage, { stage = it }, query) { query = it }
    tables.forEach { table ->
        SectionTitle(table.title, if (editable && table.headers.any { it !in table.readOnly }) "Add entry" else null) { add(table) }
        if (tables.size > 1 || table.title != table.spreadsheetTitle) Text(table.spreadsheetTitle, style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        val tableItems = items.filter { it.table.id == table.id }
        val rows = remember(tableItems, stage, query, today) { OpsModel.filter(tableItems, stage, query, today) }
        if (rows.isEmpty()) Text(if (tableItems.isEmpty()) "No entries yet." else "No entries match.", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        else OpsRows(rows, today) { navigate("ops:$it") }
    }
}

@Composable private fun OpsFilters(stage: OpsModel.StageFilter, setStage: (OpsModel.StageFilter) -> Unit, query: String, setQuery: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OpsModel.StageFilter.entries.forEach { option ->
            FilterChip(stage == option, { setStage(option) }, label = { Text(option.label) },
                modifier = Modifier.semantics { contentDescription = "Stage: ${option.label}" })
        }
    }
    OutlinedTextField(query, setQuery, Modifier.fillMaxWidth(), label = { Text("Search") }, singleLine = true,
        shape = MaterialTheme.shapes.small, leadingIcon = { Icon(Icons.Outlined.Search, null) })
}

/** One linked tab in full: every row, with the same filters and Add entry. */
@Composable fun OpsTabScreen(vm: PlannerController, state: AppState, tableId: String, navigate: (String) -> Unit, back: () -> Unit) {
    val data = state.data
    val table = data.opsTables.find { it.id == tableId }
    var adding by remember { mutableStateOf(false) }
    var stage by rememberSaveable { mutableStateOf(OpsModel.StageFilter.ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    val today = vm.repository.today()
    Page {
        if (table == null) {
            EmptyState("This tab is no longer linked", "Its spreadsheet was unlinked, or the tab was removed from the sheet.", "Back") { back() }
            return@Page
        }
        val kind = OpsView.kind(table)
        val items = remember(table, data.opsRows, today) { data.opsRows.filter { it.tableId == table.id }.map { OpsView.item(table, it, today) } }
        CategoryBadge(ActivityCategory.OPS, kind.label)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(table.title, style = MaterialTheme.typography.headlineSmall)
            Text("${table.spreadsheetTitle} · ${if (items.size == 1) "1 entry" else "${items.size} entries"}", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val hasStatus = OpsView.columns(table).status != null
        if (hasStatus) OpsFilters(stage, { stage = it }, query) { query = it }
        else OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search") }, singleLine = true,
            shape = MaterialTheme.shapes.small, leadingIcon = { Icon(Icons.Outlined.Search, null) })
        SectionTitle("Entries", if (vm.ops != null && table.headers.any { it !in table.readOnly }) "Add entry" else null) { adding = true }
        val rows = remember(items, stage, query, today) { OpsModel.filter(items, if (hasStatus) stage else OpsModel.StageFilter.ALL, query, today) }
        if (rows.isEmpty()) Text(if (items.isEmpty()) "No entries yet." else "No entries match.", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        else OpsRows(rows, today) { navigate("ops:$it") }
    }
    if (adding && table != null) OpsEntryEditor(vm, state, table, null) { adding = false }
}

/** Entries as quiet rows: deadline first, then the title, organisation and small status badges. */
@Composable private fun OpsRows(items: List<OpsItem>, today: LocalDate, deadlines: Boolean = false, open: (String) -> Unit) {
    var limit by rememberSaveable(items.size) { mutableIntStateOf(PAGE_ROWS) }
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f))) {
        Column {
            items.take(limit).forEachIndexed { index, item ->
                if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = colors.outlineVariant)
                OpsRowItem(item, today, deadlines) { open(item.row.id) }
            }
            if (items.size > limit) TextButton(onClick = { limit = items.size }, Modifier.padding(horizontal = 8.dp)) {
                Text("Show all ${items.size}")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun OpsRowItem(item: OpsItem, today: LocalDate, deadlines: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val accent = activityPalette(ActivityCategory.OPS, colors).accent
    val label = if (deadlines) OpsModel.keyLabel(item, today)?.let { if (OpsModel.keyIsNextAction(item, today)) "$it · Next action" else it }
        else OpsModel.deadlineLabel(item, today)
    val soon = (if (deadlines) OpsModel.keyDate(item, today) else item.deadline)?.let { ChronoUnit.DAYS.between(today, it) in 0..6 } == true
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            label?.let { Text(it, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                color = if (soon) accent else colors.onSurfaceVariant) }
            Text(item.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (item.subtitle.isNotBlank()) Text(item.subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            val priorityHeader = OpsView.columns(item.table).priority
            val badges = listOfNotNull(item.status.ifBlank { null },
                item.priority.ifBlank { null }?.let { "${OpsModel.priorityName(priorityHeader)} · $it" },
                "Not in the sheet yet".takeIf { item.row.unsynced })
            if (deadlines || badges.isNotEmpty()) FlowRow(Modifier.padding(top = 3.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (deadlines) CategoryBadge(ActivityCategory.OPS, item.kind.label)
                badges.forEach { OpsBadge(it) }
            }
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = colors.onSurfaceVariant)
    }
}

@Composable private fun OpsBadge(text: String) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.extraSmall) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable private fun Fact(label: String, value: String) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

/** One entry: key facts, its link and status, notes, then every other column. */
@Composable fun OpsEntryScreen(vm: PlannerController, state: AppState, rowId: String, back: () -> Unit) {
    val data = state.data
    val row = data.opsRows.find { it.id == rowId }
    val table = row?.let { r -> data.opsTables.find { it.id == r.tableId } }
    val today = vm.repository.today()
    val editable = vm.ops != null
    var editing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    Page {
        if (row == null || table == null) {
            EmptyState("This entry is gone", "It was deleted here or in the Google Sheet, or its spreadsheet was unlinked.", "Back to Ops") { back() }
            return@Page
        }
        val item = OpsView.item(table, row, today)
        val c = OpsView.columns(table)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            CategoryBadge(ActivityCategory.OPS, item.kind.label)
            Text(table.title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.title, style = MaterialTheme.typography.headlineSmall)
            if (item.subtitle.isNotBlank()) Text(item.subtitle, style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (row.unsynced) Text("Not in the sheet yet · it is added at the next sync.", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (editable) TextButton(onClick = { editing = true }, contentPadding = PaddingValues(0.dp)) { Text("Edit entry") }
        QuietCard {
            c.deadline?.let { header ->
                val deadline = item.deadline
                val value = when {
                    deadline != null -> {
                        val days = ChronoUnit.DAYS.between(today, deadline)
                        "${DisplayDates.format(deadline)} · ${when { days < 0 -> "passed"; days == 0L -> "today"; days == 1L -> "tomorrow"; else -> "$days days left" }}"
                    }
                    else -> item.deadlineText.ifBlank { "Not set" }
                }
                Fact(header, value)
            }
            c.status?.let { header -> OpsStatusControl(vm, table, row, header, editable) }
            listOfNotNull(c.priority, c.funding, c.pay).forEach { header -> row[header].ifBlank { null }?.let { Fact(header, it) } }
            if (item.nextAction.isNotBlank() || item.nextActionDate != null) Fact(c.nextAction ?: c.nextActionDate ?: "Next action",
                listOfNotNull(item.nextAction.ifBlank { null }, item.nextActionDate?.let { DisplayDates.format(it) }).joinToString(" · "))
            item.link?.let { link ->
                OutlinedButton(onClick = { runCatching { uri.openUri(link) } }, Modifier.fillMaxWidth()) {
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Open link")
                }
            }
        }
        c.notes?.let { header ->
            SectionTitle(header)
            Text(row[header].ifBlank { "No notes yet." }, style = MaterialTheme.typography.bodyLarge,
                color = if (row[header].isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
        }
        val shown = setOfNotNull(c.title, c.organisation, c.country, c.deadline, c.status, c.priority, c.funding, c.pay,
            c.nextAction, c.nextActionDate, c.notes)
        val others = table.headers.filter { it !in shown }
        val filled = others.filter { row[it].isNotBlank() }
        val subtitleHeaders = listOfNotNull(c.organisation, c.country).filter { row[it].isNotBlank() }
        if (filled.isNotEmpty() || subtitleHeaders.isNotEmpty()) {
            SectionTitle("All details")
            QuietCard {
                (subtitleHeaders + filled).forEach { header ->
                    Fact(if (header in table.readOnly) "$header · calculated in the sheet" else header, row[header])
                }
                val empty = others.size - filled.size
                if (empty > 0) Text(if (empty == 1) "1 field is empty." else "$empty fields are empty.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (editable) TextButton(onClick = { deleting = true }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
            Text("Delete entry")
        }
    }
    if (editing && row != null && table != null) OpsEntryEditor(vm, state, table, row) { editing = false }
    if (deleting && row != null && table != null) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete this entry?") },
        text = { Text("It is also deleted from \"${table.title}\" in the Google Sheet \"${table.spreadsheetTitle}\", on every device.") },
        confirmButton = { TextButton(onClick = {
            deleting = false
            vm.edit("Entry deleted") { OpsEdits.deleteRow(it, row.id) }
            back()
        }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Keep") } })
}

/** The status cell: the sheet's dropdown values when it has them, else free text. */
@Composable private fun OpsStatusControl(vm: PlannerController, table: OpsTable, row: OpsRow, header: String, editable: Boolean) {
    val current = row[header]
    if (!editable || header in table.readOnly) { Fact(header, current.ifBlank { "Not set" }); return }
    val options = table.choices[header].orEmpty()
    if (options.isNotEmpty()) {
        val choices = listOf(Choice("", "Not set")) + listOf(current).filter { it.isNotBlank() && it !in options }.map { Choice(it) } +
            options.map { Choice(it) }
        ChoiceField(header, current, choices) { value ->
            if (value != current) vm.edit("$header updated") { OpsEdits.setCells(it, row.id, mapOf(header to value)) }
        }
    } else {
        var text by remember(row.id, current) { mutableStateOf(current) }
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(header) }, singleLine = true, shape = MaterialTheme.shapes.small,
            trailingIcon = if (text.trim() != current) { {
                TextButton(onClick = { vm.edit("$header updated") { OpsEdits.setCells(it, row.id, mapOf(header to text)) } }) { Text("Save") }
            } } else null)
    }
}

/** Edits every column of an entry, or fills in a new one when [row] is null. */
@Composable private fun OpsEntryEditor(vm: PlannerController, state: AppState, table: OpsTable, row: OpsRow?, onClose: () -> Unit) {
    val initial = remember(table, row?.id) { OpsModel.editorValues(table, row, state.data.opsRows) }
    val values = remember(table, row?.id) { mutableStateMapOf<String, String>().apply { putAll(initial) } }
    val dates = remember(table) { table.headers.filter { OpsView.isDateColumn(table, it, state.data.opsRows) }.toSet() }
    val notes = OpsView.columns(table).notes
    var error by remember { mutableStateOf<String?>(null) }
    EditorDialog(if (row == null) "Add to ${table.title}" else "Edit entry", onClose, onSave = {
        val changes = OpsModel.changes(initial, values.toMap(), table.readOnly)
        if (row == null) {
            if (changes.values.all { it.isBlank() }) { error = "Fill in at least one field."; return@EditorDialog }
            vm.edit("Entry added · it reaches the sheet in a moment") { OpsEdits.addRow(it, table.id, changes) }
        } else if (changes.isNotEmpty()) vm.edit("Entry saved") { OpsEdits.setCells(it, row.id, changes) }
        onClose()
    }) {
        Text(if (row == null) "Added to \"${table.title}\" in ${table.spreadsheetTitle}." else "Changes are written to the Google Sheet too.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        table.headers.forEach { header ->
            val value = values[header].orEmpty()
            val options = table.choices[header].orEmpty()
            when {
                header in table.readOnly -> if (row != null) Fact("$header · calculated in the sheet", value.ifBlank { "—" })
                options.isNotEmpty() -> ChoiceField(header, value, listOf(Choice("", "Not set")) +
                    listOf(value).filter { it.isNotBlank() && it !in options }.map { Choice(it) } + options.map { Choice(it) }) { values[header] = it }
                header in dates -> DateTimeField(header, value, true) { values[header] = it }
                else -> {
                    val long = header == notes || value.length > 60 || listOf("note", "description", "requirement").any { it in header.lowercase() }
                    OutlinedTextField(value, { values[header] = it }, label = { Text(header) }, modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.small, singleLine = !long, minLines = if (long) 3 else 1)
                }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

/** Settings: the Google account, the linked spreadsheets and linking another. Nothing where Sheets is unsupported. */
@Composable fun OpsSettingsSection(vm: PlannerController, state: AppState) {
    val ops = vm.ops ?: return
    val sync by ops.state.collectAsStateWithLifecycle()
    var link by rememberSaveable { mutableStateOf("") }
    var linking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var unlinking by remember { mutableStateOf<Pair<String, String>?>(null) }
    SectionTitle("Ops · Google Sheets")
    Text("Track PhD positions, jobs and competitions from your Google Sheets. Edits here reach the sheet within seconds, and changes in the sheet appear here.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    LocalPlatformServices.current.OpsConnection()
    val linked = state.preferences.opsSpreadsheets
    linked.forEach { id ->
        val tables = state.data.opsTables.filter { it.spreadsheetId == id }
        val title = tables.firstOrNull()?.spreadsheetTitle ?: "Spreadsheet"
        val ids = tables.map { it.id }.toSet()
        QuietCard {
            CategoryHeading(ActivityCategory.OPS, title)
            Text(if (tables.isEmpty()) "Not synced yet" else OpsModel.spreadsheetSummary(tables.size, state.data.opsRows.count { it.tableId in ids }),
                style = MaterialTheme.typography.bodyMedium)
            sync.errors[id]?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            TextButton(onClick = { unlinking = id to title }, contentPadding = PaddingValues(0.dp)) { Text("Unlink") }
        }
    }
    QuietCard {
        Text("Link a spreadsheet", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(link, { link = it; result = null }, Modifier.fillMaxWidth(), label = { Text("Google Sheets link") },
            singleLine = true, enabled = !linking, shape = MaterialTheme.shapes.small)
        Button(onClick = {
            val text = link
            linking = true; result = null
            vm.action {
                try {
                    val title = ops.link(text)
                    result = "Linked $title" to true
                    link = ""
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) { result = (e.message ?: "Couldn't link this spreadsheet.") to false
                } finally { linking = false }
            }
        }, enabled = link.isNotBlank() && !linking, modifier = Modifier.fillMaxWidth()) {
            if (linking) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
                Spacer(Modifier.width(10.dp))
                Text("Linking…")
            } else Text("Link spreadsheet")
        }
        result?.let { (message, ok) -> Text(message, style = MaterialTheme.typography.bodyMedium,
            color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
        Text("Stillday adds a \"Stillday ID\" column to each table tab to match rows. A tab syncs when its header row is frozen (View → Freeze → 1 row).",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    unlinking?.let { (id, title) -> AlertDialog(onDismissRequest = { unlinking = null }, title = { Text("Unlink $title?") },
        text = { Text("The spreadsheet itself stays as it is in Google Sheets. Its rows are removed from Stillday on all your devices.") },
        confirmButton = { TextButton(onClick = { unlinking = null; vm.action("Unlinked $title") { ops.unlink(id) } }) { Text("Unlink") } },
        dismissButton = { TextButton(onClick = { unlinking = null }) { Text("Cancel") } }) }
}

/** Today: up to three Ops deadlines or next actions in the coming week. Nothing when there are none. */
@Composable fun OpsTodayCard(data: Snapshot, today: LocalDate, navigate: (String) -> Unit) {
    val upcoming = remember(data.opsTables, data.opsRows, today) { OpsView.upcoming(data, today, 7) }
    if (upcoming.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val accent = activityPalette(ActivityCategory.OPS, colors).accent
    QuietCard {
        CategoryHeading(ActivityCategory.OPS, "Ops deadlines")
        Column {
            upcoming.take(3).forEachIndexed { index, item ->
                if (index > 0) HorizontalDivider(color = colors.outlineVariant)
                Row(Modifier.fillMaxWidth().clickable { navigate("ops:${item.row.id}") }.heightIn(min = 56.dp).padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        val label = OpsModel.keyLabel(item, today).orEmpty()
                        Text(if (OpsModel.keyIsNextAction(item, today)) "$label · Next action" else label,
                            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = accent)
                        Text(item.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    }
                    Icon(Icons.Outlined.ChevronRight, null, tint = colors.onSurfaceVariant)
                }
            }
        }
        if (upcoming.size > 3) TextButton(onClick = { navigate("Ops") }, contentPadding = PaddingValues(0.dp)) {
            Text("${upcoming.size - 3} more in Ops")
        }
    }
}
