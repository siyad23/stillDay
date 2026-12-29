package dev.stillday.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

internal const val OPS_DEADLINES = "Deadlines"
internal const val OPS_MORE = "More"
/** Groups after the first three weeks show this many entries until asked for the rest, so long trackers stay scannable. */
private const val GROUP_ROWS = 5

@Composable private fun opsSyncState(vm: PlannerController): OpsSyncState? =
    vm.ops?.let { it.state.collectAsStateWithLifecycle().value }

/**
 * The Ops home: sync status and decisions, then one view at a time: Deadlines (every open entry by when its date falls)
 * or one kind of tracker. [startFilter] picks the first view (a kind's name, "Deadlines" or "More").
 */
@Composable fun OpsScreen(vm: PlannerController, state: AppState, navigate: (String) -> Unit, startFilter: String? = null) {
    val ops = vm.ops
    val sync = opsSyncState(vm)
    val data = state.data
    val today = vm.repository.today()
    val items = remember(data.opsTables, data.opsRows, today) { OpsView.items(data, today) }
    val kinds = remember(data.opsTables) { OpsModel.kindsPresent(data.opsTables) }
    var savedFilter by rememberSaveable { mutableStateOf(startFilter ?: OPS_DEADLINES) }
    val filter = savedFilter.takeIf { it == OPS_DEADLINES || it == OPS_MORE || kinds.any { kind -> kind.name == it } } ?: OPS_DEADLINES
    var adding by remember { mutableStateOf<OpsTable?>(null) }
    val linked = state.preferences.opsSpreadsheets
    Page {
        if (ops != null && sync != null) {
            if (linked.isNotEmpty() || data.opsTables.isNotEmpty())
                OpsSyncBar(sync, linked.isNotEmpty(), refresh = { ops.refresh() }) { navigate(OPS_SETTINGS) }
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
                "Ops shows the PhD positions, jobs and competitions you track in Google Sheets, sorted by their deadlines. " +
                    "Edit here or in the sheet; both stay the same.",
                "Set up Google Sheets") { navigate(OPS_SETTINGS) }
            else if (sync.phase == OpsSyncPhase.SIGNED_OUT) EmptyState("Connect Google Sheets",
                "Ops is paused until your Google account is connected." + if (data.opsRows.isNotEmpty()) " Entries below are from the last sync." else "",
                "Connect") { navigate(OPS_SETTINGS) }
        } else if (data.opsTables.isEmpty()) {
            EmptyState("Ops isn't available here", "Google Sheets trackers can be linked in the Android and Windows apps.")
        }
        if (data.opsTables.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val options = listOf(OPS_DEADLINES to OPS_DEADLINES) + kinds.map { it.name to it.label } + listOf(OPS_MORE to OPS_MORE)
                options.forEach { (key, label) ->
                    FilterChip(filter == key, { savedFilter = key }, label = { Text(label) },
                        modifier = Modifier.semantics { contentDescription = "Ops filter: $label" })
                }
            }
            when (filter) {
                OPS_DEADLINES -> {
                    val groups = remember(items, today) { OpsModel.deadlines(items, today) }
                    val overview = remember(items, today) { OpsModel.overview(items, today) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SummaryMetric("This week", overview.thisWeek.toString(), ActivityCategory.DEADLINE, Modifier.weight(1f))
                        SummaryMetric("Applying", overview.applying.toString(), ActivityCategory.OPS, Modifier.weight(1f))
                        SummaryMetric("Shortlisted", overview.shortlisted.toString(), ActivityCategory.OPS, Modifier.weight(1f))
                    }
                    if (groups.isEmpty()) EmptyState("Nothing due ahead",
                        "Open entries with a deadline, an opening date or a next action ahead appear here, soonest first.")
                    groups.forEach { group -> OpsGroupBlock(group, today, deadlines = true, showKind = kinds.size > 1) { navigate("ops:$it") } }
                }
                OPS_MORE -> {
                    val tables = OpsModel.moreTables(data.opsTables)
                    if (tables.isEmpty()) EmptyState("No other tabs", "Logs, reference lists and tabs Ops doesn't recognise appear here.")
                    else OpsCard {
                        tables.forEachIndexed { index, table ->
                            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                            val count = data.opsRows.count { it.tableId == table.id }
                            Box(Modifier.padding(horizontal = 14.dp)) {
                                ItemRow(table.title, "${table.spreadsheetTitle} · ${OpsView.kind(table).label} · ${OpsModel.entries(count)}",
                                    category = ActivityCategory.OPS) { navigate("ops-tab:${table.id}") }
                            }
                        }
                    }
                }
                else -> OpsKindList(state, OpsKind.valueOf(filter), items, today, ops != null, navigate) { adding = it }
            }
        }
    }
    adding?.let { table -> OpsEntryEditor(vm, state, table, null) { adding = null } }
}

/** One line: how sync stands, with Sync now and the sheets settings as icons. */
@Composable private fun OpsSyncBar(sync: OpsSyncState, hasLinks: Boolean, refresh: () -> Unit, settings: () -> Unit) {
    val now by produceState(System.currentTimeMillis()) { while (true) { delay(30_000); value = System.currentTimeMillis() } }
    val colors = MaterialTheme.colorScheme
    val accent = activityPalette(ActivityCategory.OPS, colors).accent
    val (icon, tint) = when (sync.phase) {
        OpsSyncPhase.ERROR -> Icons.Outlined.ErrorOutline to colors.error
        OpsSyncPhase.PAUSED -> Icons.Outlined.PauseCircle to colors.error
        OpsSyncPhase.SIGNED_OUT -> Icons.Outlined.CloudOff to colors.onSurfaceVariant
        OpsSyncPhase.SYNCING -> Icons.Outlined.Sync to accent
        else -> Icons.Outlined.CloudDone to accent
    }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f))) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(18.dp), tint = tint)
            Spacer(Modifier.width(10.dp))
            Text(OpsModel.syncLine(sync.phase, sync.account, sync.message, sync.lastSynced, now), Modifier.weight(1f).padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium, color = if (sync.phase == OpsSyncPhase.ERROR) colors.error else colors.onSurfaceVariant,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (hasLinks && sync.phase != OpsSyncPhase.SIGNED_OUT && sync.phase != OpsSyncPhase.SYNCING)
                IconButton(onClick = refresh) { Icon(Icons.Outlined.Refresh, "Sync now", tint = colors.onSurfaceVariant) }
            IconButton(onClick = settings) { Icon(Icons.Outlined.Settings, "Manage sheets", tint = colors.onSurfaceVariant) }
        }
    }
}

/** The quiet bordered surface that holds a run of rows. */
@Composable private fun OpsCard(content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f))) { Column(content = content) }
}

@Composable private fun toneColor(tone: OpsModel.Tone): Color {
    val colors = MaterialTheme.colorScheme
    return when (tone) {
        OpsModel.Tone.URGENT -> activityPalette(ActivityCategory.DEADLINE, colors).accent
        OpsModel.Tone.SOON -> activityPalette(ActivityCategory.OPS, colors).accent
        OpsModel.Tone.LATER -> colors.onSurfaceVariant
        OpsModel.Tone.QUIET -> colors.outline
    }
}

/** How soon a row's date is, for its tile and trailing text. */
private fun rowTone(date: OpsDate?, today: LocalDate): OpsModel.Tone {
    if (date == null || date.passed(today)) return OpsModel.Tone.QUIET
    val days = ChronoUnit.DAYS.between(today, if (date.exact) date.start else date.end)
    return when { days < 7 -> OpsModel.Tone.URGENT; days < 21 -> OpsModel.Tone.SOON; else -> OpsModel.Tone.LATER }
}

/** A group: its heading with a count, then its rows in one card. Later groups start folded to [GROUP_ROWS]. */
@Composable private fun OpsGroupBlock(group: OpsModel.Group, today: LocalDate, deadlines: Boolean, showKind: Boolean, open: (String) -> Unit) {
    val folded = group.tone == OpsModel.Tone.LATER || group.tone == OpsModel.Tone.QUIET
    var limit by rememberSaveable(group.label, group.items.size) { mutableIntStateOf(if (folded) GROUP_ROWS else Int.MAX_VALUE) }
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp, start = 2.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(8.dp).background(toneColor(group.tone), CircleShape))
            Text(group.label, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(group.items.size.toString(), style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant,
                modifier = Modifier.semantics { contentDescription = OpsModel.entries(group.items.size) })
        }
        OpsCard {
            group.items.take(limit).forEachIndexed { index, item ->
                if (index > 0) HorizontalDivider(Modifier.padding(start = 78.dp), color = colors.outlineVariant.copy(alpha = 0.6f))
                OpsEntryRow(item, today, deadlines, showKind) { open(item.row.id) }
            }
            if (group.items.size > limit) {
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.6f))
                TextButton(onClick = { limit = Int.MAX_VALUE }, Modifier.fillMaxWidth()) { Text("Show all ${group.items.size}") }
            }
        }
    }
}

/** A row's date: the day over the month, or a span's name over its year, tinted by how soon it is. */
@Composable private fun OpsDateTile(date: OpsDate?, tone: OpsModel.Tone) {
    val colors = MaterialTheme.colorScheme
    val (top, bottom) = OpsModel.tile(date)
    val accent = toneColor(tone)
    val fill = when (tone) {
        OpsModel.Tone.URGENT -> activityPalette(ActivityCategory.DEADLINE, colors).badge
        OpsModel.Tone.SOON -> activityPalette(ActivityCategory.OPS, colors).badge
        else -> colors.surfaceVariant.copy(alpha = 0.55f)
    }
    val text = if (tone == OpsModel.Tone.URGENT || tone == OpsModel.Tone.SOON) accent else if (tone == OpsModel.Tone.QUIET) colors.onSurfaceVariant else colors.onSurface
    Surface(Modifier.width(52.dp).heightIn(min = 52.dp), shape = RoundedCornerShape(14.dp), color = fill) {
        Column(Modifier.padding(horizontal = 4.dp, vertical = 7.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            val exact = date?.exact == true
            Text(top, style = if (exact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold, color = text, textAlign = TextAlign.Center, maxLines = 2,
                lineHeight = if (exact) 24.sp else 15.sp)
            if (bottom.isNotEmpty()) Text(bottom, style = MaterialTheme.typography.labelSmall, color = if (exact) text else colors.onSurfaceVariant,
                letterSpacing = 0.6.sp, maxLines = 1)
        }
    }
}

/** One entry: date tile, then title, organisation and a quiet status line; how far off the date is on the right. */
@Composable private fun OpsEntryRow(item: OpsItem, today: LocalDate, deadlines: Boolean, showKind: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val key = OpsModel.rowDate(item, today, deadlines)
    val tone = rowTone(key?.date, today)
    val meta = listOfNotNull(
        item.nextAction.trim().ifBlank { null }?.takeIf { key?.role == OpsDateRole.NEXT_ACTION }?.let { "Next: $it" },
        OpsModel.meta(item, showKind).ifBlank { null },
        "Not in the sheet yet".takeIf { item.row.unsynced }).joinToString(" · ")
    Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Open entry", onClick = onClick).heightIn(min = 72.dp)
        .padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OpsDateTile(key?.date, tone)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(item.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (item.subtitle.isNotBlank()) Text(item.subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (meta.isNotBlank()) Text(meta, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val relative = key?.date?.let { OpsModel.relative(it, today) } ?: item.deadlineText.trim().takeIf { it.isNotEmpty() && it.length <= 12 }
            relative?.let { Text(it, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                color = if (tone == OpsModel.Tone.QUIET || tone == OpsModel.Tone.LATER) colors.onSurfaceVariant else toneColor(tone)) }
            key?.role?.takeIf { it != OpsDateRole.DEADLINE }?.let { Text(it.label, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant) }
        }
    }
}

/** One kind of tracker, such as PhD: stage filter and search, then each of its tabs month by month. */
@Composable private fun OpsKindList(state: AppState, kind: OpsKind, items: List<OpsItem>, today: LocalDate, editable: Boolean,
    navigate: (String) -> Unit, add: (OpsTable) -> Unit) {
    var stage by rememberSaveable(kind) { mutableStateOf(OpsModel.StageFilter.ALL) }
    var query by rememberSaveable(kind) { mutableStateOf("") }
    val tables = state.data.opsTables.filter { OpsView.kind(it) == kind }.sortedWith(compareBy({ it.spreadsheetTitle }, { it.position }))
    val kindItems = items.filter { it.kind == kind }
    OpsFilters(OpsModel.stageFilters(kindItems), stage, { stage = it }, query) { query = it }
    tables.forEach { table ->
        val tableItems = kindItems.filter { it.table.id == table.id }
        OpsTableHeading(table, tableItems.size, editable && table.headers.any { it !in table.readOnly }) { add(table) }
        OpsTableRows(tableItems, stage, query, today, navigate)
    }
}

@Composable private fun OpsTableHeading(table: OpsTable, count: Int, canAdd: Boolean, add: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(table.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            Text("${table.spreadsheetTitle} · ${OpsModel.entries(count)}", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (canAdd) FilledTonalButton(onClick = add, contentPadding = PaddingValues(start = 12.dp, end = 16.dp)) {
            Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Add")
        }
    }
}

/** A tab's entries after the filters, in month groups; a quiet line when there are none. */
@Composable private fun OpsTableRows(items: List<OpsItem>, stage: OpsModel.StageFilter, query: String, today: LocalDate, navigate: (String) -> Unit) {
    val groups = remember(items, stage, query, today) {
        OpsModel.listGroups(items.filter { it.stage in stage.stages && OpsModel.matches(it, query) }, today)
    }
    if (groups.isEmpty()) Text(if (items.isEmpty()) "No entries yet." else "No entries match.", style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    groups.forEach { group -> OpsGroupBlock(group, today, deadlines = false, showKind = false) { navigate("ops:$it") } }
}

@Composable private fun OpsFilters(stages: List<Pair<OpsModel.StageFilter, Int>>, stage: OpsModel.StageFilter,
    setStage: (OpsModel.StageFilter) -> Unit, query: String, setQuery: (String) -> Unit) {
    // A stage that no longer has entries can't stay selected, or the list would look empty for no visible reason.
    LaunchedEffect(stages, stage) { if (stage != OpsModel.StageFilter.ALL && stages.none { it.first == stage }) setStage(OpsModel.StageFilter.ALL) }
    if (stages.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        stages.forEach { (option, count) ->
            FilterChip(stage == option, { setStage(option) }, label = { Text("${option.label} $count") },
                modifier = Modifier.semantics { contentDescription = "Stage: ${option.label}, ${OpsModel.entries(count)}" })
        }
    }
    OutlinedTextField(query, setQuery, Modifier.fillMaxWidth(), placeholder = { Text("Search title, place or notes") }, singleLine = true,
        shape = MaterialTheme.shapes.small, leadingIcon = { Icon(Icons.Outlined.Search, null) })
}

/** One linked tab in full: every row, with the same filters and Add. */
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
        OpsFilters(OpsModel.stageFilters(items), stage, { stage = it }, query) { query = it }
        OpsTableHeading(table, items.size, vm.ops != null && table.headers.any { it !in table.readOnly }) { adding = true }
        OpsTableRows(items, stage, query, today, navigate)
    }
    if (adding && table != null) OpsEntryEditor(vm, state, table, null) { adding = false }
}

/** Label over value, for the entry page's cards. */
@Composable private fun Fact(label: String, value: String, trailing: String? = null, trailingColor: Color = Color.Unspecified) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyLarge)
        }
        trailing?.let { Text(it, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
            color = if (trailingColor == Color.Unspecified) MaterialTheme.colorScheme.onSurfaceVariant else trailingColor) }
    }
}

/** A titled card of facts separated by hairlines. */
@Composable private fun FactCard(title: String?, facts: List<@Composable () -> Unit>) {
    if (facts.isEmpty()) return
    QuietCard {
        title?.let { Text(it, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant) }
        facts.forEachIndexed { index, fact ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            fact()
        }
    }
}

/** One entry: title, its dates, where it stands, notes, then every other column. */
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
        val rows = data.opsRows
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            CategoryBadge(ActivityCategory.OPS, item.kind.label)
            Text(table.title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.title, style = MaterialTheme.typography.headlineSmall)
            if (item.subtitle.isNotBlank()) Text(item.subtitle, style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (row.unsynced) Text("Not in the sheet yet · it is added at the next sync.", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (editable || item.link != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (editable) FilledTonalButton(onClick = { editing = true }, Modifier.weight(1f)) {
                Icon(Icons.Outlined.Edit, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Edit")
            }
            item.link?.let { link ->
                OutlinedButton(onClick = { runCatching { uri.openUri(link) } }, Modifier.weight(1f)) {
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Open link")
                }
            }
        }
        val dateFacts = buildList<@Composable () -> Unit> {
            fun add(header: String?, date: OpsDate?, raw: String) {
                if (header == null || raw.isBlank()) return
                add {
                    if (date == null) Fact(header, raw)
                    else {
                        val tone = rowTone(date, today)
                        Fact(header, if (date.exact) DisplayDates.format(date.start) else date.label ?: raw, OpsModel.relative(date, today),
                            if (tone == OpsModel.Tone.URGENT || tone == OpsModel.Tone.SOON) toneColor(tone) else Color.Unspecified)
                    }
                }
            }
            c.deadline?.let { header -> if (row[header].isBlank()) add { Fact(header, "Not set") } else add(header, item.due, row[header]) }
            add(c.opens, item.opens, row[c.opens])
            add(c.start, item.starts, row[c.start])
            if (item.nextAction.isNotBlank() || item.nextActionDate != null) add {
                val date = item.nextActionDate
                Fact(c.nextAction ?: c.nextActionDate ?: "Next action",
                    listOfNotNull(item.nextAction.ifBlank { null }, date?.let { DisplayDates.format(it) }).joinToString(" · "),
                    date?.let { OpsModel.daysText(ChronoUnit.DAYS.between(today, it)) })
            }
        }
        FactCard("Dates", dateFacts)
        val standing = buildList<@Composable () -> Unit> {
            c.status?.let { header -> add { OpsStatusControl(vm, table, row, header, editable) } }
            c.external?.let { header -> row[header].ifBlank { null }?.let { add { Fact(header, it) } } }
            listOfNotNull(c.priority, c.funding, c.pay).forEach { header -> row[header].ifBlank { null }?.let { add { Fact(header, it) } } }
        }
        FactCard("Status", standing)
        c.notes?.let { header ->
            QuietCard {
                Text(header, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(row[header].ifBlank { "No notes yet." }, style = MaterialTheme.typography.bodyLarge,
                    color = if (row[header].isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            }
        }
        val shown = setOfNotNull(c.title, c.deadline, c.opens, c.start, c.status, c.external, c.priority, c.funding, c.pay,
            c.nextAction, c.nextActionDate, c.notes)
        val others = table.headers.filter { it !in shown }
        val filled = others.filter { row[it].isNotBlank() }
        if (filled.isNotEmpty()) {
            val facts = filled.map { header -> @Composable {
                Fact(if (header in table.readOnly) "$header · calculated in the sheet" else header, OpsModel.displayValue(table, header, row[header], rows))
            } }
            FactCard("All details", facts)
        }
        val empty = others.size - filled.size
        if (empty > 0) Text(if (empty == 1) "1 more field is empty." else "$empty more fields are empty.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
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


/** Today: up to three Ops dates in the coming week, soonest first, with the ones you track first on a shared day. */
@Composable fun OpsTodayCard(data: Snapshot, today: LocalDate, navigate: (String) -> Unit) {
    val upcoming = remember(data.opsTables, data.opsRows, today) { OpsView.dueSoon(data, today, 7) }
    if (upcoming.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    QuietCard {
        CategoryHeading(ActivityCategory.OPS, "Ops deadlines")
        Column {
            upcoming.take(3).forEachIndexed { index, (item, key) ->
                if (index > 0) HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.6f))
                val tone = rowTone(key.date, today)
                Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Open entry") { navigate("ops:${item.row.id}") }.heightIn(min = 64.dp)
                    .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OpsDateTile(key.date, tone)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(item.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(key.role.label.takeIf { key.role != OpsDateRole.DEADLINE } ?: item.kind.label, item.subtitle.ifBlank { null })
                            .joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(OpsModel.relative(key.date, today), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = toneColor(tone))
                }
            }
        }
        if (upcoming.size > 3) TextButton(onClick = { navigate("Ops") }, contentPadding = PaddingValues(0.dp)) {
            Text("${upcoming.size - 3} more in Ops")
        }
    }
}
