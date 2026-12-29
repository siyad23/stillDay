package dev.stillday.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.stillday.app.PlannerController
import dev.stillday.app.data.AppState
import dev.stillday.app.data.plannerJson
import dev.stillday.app.data.decodePlannerBackup
import dev.stillday.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.ZoneId

@Composable fun SettingsScreen(vm: PlannerController, state: AppState, open: (FormSpec) -> Unit, onEnableNotifications: () -> Unit, navigate: (String) -> Unit) {
    val platform = LocalPlatformServices.current
    var importText by remember { mutableStateOf<String?>(null) }
    var importSummary by remember { mutableStateOf("") }
    var reset by remember { mutableStateOf(false) }
    val export = platform.rememberCreateDocument("application/json") { uri ->
        if (uri != null) vm.action("Backup exported") {
            val text = vm.repository.export()
            withContext(Dispatchers.IO) { uri.open()?.use { it.write(text.toByteArray(Charsets.UTF_8)) } ?: error("Couldn't open backup destination.") }
        }
    }
    val importer = platform.rememberOpenDocument { uri ->
        if (uri != null) vm.action {
            val text = withContext(Dispatchers.IO) {
                uri.open()?.use { stream ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        require(output.size() + count <= 20_000_000) { "Backup exceeds the 20 MB limit." }
                        output.write(buffer, 0, count)
                    }
                    output.toString("UTF-8")
                } ?: error("Couldn't open backup.")
            }
            val backup = decodePlannerBackup(text)
            Validation.backup(backup)
            importSummary = "${backup.data.semesters.size} semesters, ${backup.data.courses.size} courses and ${backup.data.topics.size} topics. Exported ${dateLabel(backup.exportedAt)}."
            importText = text
        }
    }
    val p = state.preferences
    Page {
        SectionTitle("Appearance")
        ThemeChoice.entries.forEach { theme ->
            val label = when (theme) {
                ThemeChoice.SYSTEM -> "Follow system"
                ThemeChoice.PAPER -> "Paper · soft light"
                ThemeChoice.SAND -> "Warm Sand · light"
                ThemeChoice.CHARCOAL -> "Charcoal · dark"
                ThemeChoice.MIDNIGHT -> "Midnight · dark blue"
                ThemeChoice.AMOLED -> "AMOLED · true black"
            }
            ThemeOption(theme, label, p.theme == theme) { vm.preferences { it.copy(theme = theme) } }
        }
        SectionTitle("Study & exam focus", "Edit") { open(FormSpec("Study preferences", listOf(
            FormField("normal", "Normal study minutes", p.normalMinutes.toString()),
            FormField("focus", "Focus study minutes", p.focusMinutes.toString()),
            FormField("lead", "Days before exams to start focus", p.focusLeadDays.toString()),
            FormField("hard", "Maximum difficult work %", p.difficultPercent.toString()))) { v ->
            val normal = v.number("normal", 10..960); val focus = v.number("focus", 10..960); val lead = v.number("lead", 0..60); val hard = v.number("hard", 10..100)
            vm.preferences { it.copy(normalMinutes = normal, focusMinutes = focus, focusLeadDays = lead, difficultPercent = hard) }
        }) }
        QuietCard {
            CategoryHeading(ActivityCategory.STUDY, if (p.autoFillDay) "Study follows your free time" else "Fixed daily budgets")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CategoryBadge(ActivityCategory.STUDY, "${p.difficultPercent}% difficult-work cap")
                CategoryBadge(ActivityCategory.DEADLINE, "${p.focusLeadDays}d exam lead")
            }
            Text(if (p.autoFillDay) "Regular and focus limits below apply when automatic planning is off." else "${minutesLabel(p.normalMinutes)} regular · ${minutesLabel(p.focusMinutes)} focus", style = MaterialTheme.typography.bodyMedium)
            if (p.autoFillDay) Text("${minutesLabel(p.normalMinutes)} regular · ${minutesLabel(p.focusMinutes)} focus limits", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ItemRow("Day planning & sleep", "${p.studyPercent}% study · ${100 - p.studyPercent}% projects · ${minutesLabel(p.sleepMinutes)} sleep", category = ActivityCategory.REST, onClick = { open(Forms.dayPlanning(vm)) })
        SectionTitle("University timezone", "Edit") { open(FormSpec("University timezone", listOf(
            FormField("timezone", "University timezone", p.timezone)), "Create each semester with its own name, start date and expected end date in University.") { v ->
            val zone = v.required("timezone"); ZoneId.of(zone)
            vm.preferences { it.copy(timezone = zone) }
        }) }
        Text(p.timezone, style = MaterialTheme.typography.bodyMedium)
        SectionTitle("Reminders")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(p.notifications, { checked -> if (checked) onEnableNotifications() else vm.preferences { it.copy(notifications = false) } })
            Text("  Enable reminders")
        }
        if (platform.notificationSettings != null) ItemRow("Notification categories & sounds", "Classes, meals, prayers, study, projects and more", onClick = { navigate("Notifications") })
        ItemRow("Reminder timing", "Morning ${p.morningTime} · events ${p.eventLeadMinutes}m before\nDeadlines ${p.deadlineLeadHours}h before", onClick = {
            open(FormSpec("Reminder timing", listOf(FormField("morning", "Morning briefing time", p.morningTime),
                FormField("events", "Minutes before classes / exams", p.eventLeadMinutes.toString()),
                FormField("deadlines", "Hours before deadlines", p.deadlineLeadHours.toString()))) { v ->
                val morning = v.timeValue("morning"); val events = v.number("events", 0..1440); val deadlines = v.number("deadlines", 0..168)
                vm.preferences { it.copy(morningTime = morning, eventLeadMinutes = events, deadlineLeadHours = deadlines) }
            })
        })
        platform.rememberSystemNotificationSettings()?.let { openSystemSettings ->
            TextButton(onClick = openSystemSettings) { Text("Android notification settings") }
        }
        val pinWidget = platform.rememberPinWidget()
        if (pinWidget != null) SectionTitle("Home-screen widgets")
        if (pinWidget != null) QuietCard {
            Text("A quieter view of your week", style = MaterialTheme.typography.titleMedium)
            Text("Classes, quizzes, deadlines and everyday tasks in a scrollable agenda. Follows your app theme with a softly translucent background.", style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = pinWidget) { Text("Add agenda widget") }
            Text("You can also long-press your home screen → Widgets → Stillday agenda. Resize it to fit your layout. The + button opens Add Quiz.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        platform.UpdateSettings()
        platform.DriveBackupSection(setup = false)
        platform.LanSyncSection()
        OpsSettingsSection(vm, state)
        SectionTitle("Backups")
        Text("Backups include all courses, schedules, study history and settings. Save them somewhere you can recover if your phone is lost.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = { export("stillday-${vm.repository.today()}.json") }, modifier = Modifier.fillMaxWidth()) { Text("Export backup") }
        OutlinedButton(onClick = { importer(arrayOf("application/json", "text/plain", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth()) { Text("Import backup") }
        SectionTitle("Start fresh")
        TextButton(onClick = { reset = true }) { Text(if (p.demoData) "Remove sample data & set up my semesters" else "Erase local data & start again") }
        Text("Stillday ${platform.appVersion} · works offline", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    importText?.let { text -> AlertDialog(onDismissRequest = { importText = null }, title = { Text("Replace data with this backup?") },
        text = { Text("$importSummary\n\nYour current local data will be replaced. Export a backup first if you want to keep it.") },
        confirmButton = { TextButton(onClick = { vm.action("Backup restored") { vm.repository.import(text); vm.refreshAfterChange() }; importText = null }) { Text("Restore backup") } },
        dismissButton = { TextButton(onClick = { importText = null }) { Text("Cancel") } }) }
    if (reset) AlertDialog(onDismissRequest = { reset = false }, title = { Text("Start fresh?") },
        text = { Text("All local records and study history will be erased. Export a backup first to keep a copy.") },
        confirmButton = { TextButton(onClick = { vm.action { vm.driveBackup.disconnect(); vm.repository.change { Snapshot() }; vm.repository.preferences {
            it.copy(onboardingComplete = false, demoData = false, notifications = false, manualStudyDate = null,
                manualStudyTopicIds = emptyList(), manualStudyHardCap = true, homeLocation = null, universityLocation = null, locationVisit = null)
        }; vm.refreshAfterChange() }; reset = false }) { Text("Erase & start again") } },
        dismissButton = { TextButton(onClick = { reset = false }) { Text("Cancel") } })
}
