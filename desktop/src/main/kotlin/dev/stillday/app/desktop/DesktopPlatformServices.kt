package dev.stillday.app.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.stillday.app.PlannerController
import dev.stillday.app.data.AppState
import dev.stillday.app.desktop.drive.DesktopDriveSync
import dev.stillday.app.ui.*
import dev.stillday.domain.DisplayDates
import dev.stillday.domain.Preferences
import dev.stillday.domain.ReminderCategory
import dev.stillday.domain.notificationRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.Locale

/**
 * Back navigation for the desktop: Esc and the mouse back button. The most recently registered enabled handler wins,
 * as with Android's back dispatcher.
 */
class BackDispatcher {
    private val handlers = mutableStateListOf<Pair<Any, () -> Boolean>>()
    fun register(owner: Any, handler: () -> Boolean) { handlers.removeAll { it.first === owner }; handlers += owner to handler }
    fun unregister(owner: Any) { handlers.removeAll { it.first === owner } }
    /** True when a handler took the back action. */
    fun back(): Boolean = handlers.asReversed().any { it.second() }
}

/** Desktop features for the shared screens: file dialogs, Drive via the browser, tray reminders and start with Windows. */
class DesktopPlatformServices(private val controller: PlannerController, private val drive: DesktopDriveSync,
    private val back: BackDispatcher, private val lan: dev.stillday.app.desktop.lan.DesktopLanSync? = null,
    private val updater: dev.stillday.app.desktop.update.DesktopUpdater? = null, private val quit: () -> Unit = {},
    private val ops: dev.stillday.app.desktop.ops.DesktopOps? = null, private val window: () -> Frame?) : PlatformServices {
    override val appVersion: String = DesktopBuildConfig.VERSION_NAME

    @Composable override fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
        val current by rememberUpdatedState(onBack)
        val enabledNow by rememberUpdatedState(enabled)
        val owner = remember { Any() }
        DisposableEffect(owner) {
            back.register(owner) { if (enabledNow) { current(); true } else false }
            onDispose { back.unregister(owner) }
        }
    }

    // Windows needs no permission to show tray notifications.
    @Composable override fun rememberNotificationPermission(onResult: (Boolean) -> Unit): (() -> Unit)? = null
    @Composable override fun rememberSystemNotificationSettings(): (() -> Unit)? = null
    @Composable override fun rememberPinWidget(): (() -> Unit)? = null

    @Composable override fun rememberCreateDocument(mimeType: String, onResult: (DocumentWriter?) -> Unit): (String) -> Unit {
        val scope = rememberCoroutineScope()
        val result by rememberUpdatedState(onResult)
        return { name ->
            scope.launch {
                val file = withContext(Dispatchers.IO) { choose("Save", FileDialog.SAVE, name) }
                result(file?.let { DocumentWriter { FileOutputStream(it) } })
            }
        }
    }

    @Composable override fun rememberOpenDocument(onResult: (DocumentReader?) -> Unit): (Array<String>) -> Unit {
        val scope = rememberCoroutineScope()
        val result by rememberUpdatedState(onResult)
        return { _ ->
            scope.launch {
                val file = withContext(Dispatchers.IO) { choose("Open backup", FileDialog.LOAD, "*.json") }
                result(file?.let { DocumentReader { FileInputStream(it) } })
            }
        }
    }

    private fun choose(title: String, mode: Int, file: String): File? {
        val dialog = FileDialog(window(), title, mode)
        dialog.file = file
        if (mode == FileDialog.SAVE) dialog.directory = System.getProperty("user.home")?.let { File(it, "Documents").takeIf(File::isDirectory)?.path ?: it }
        dialog.isVisible = true
        val name = dialog.file ?: return null
        return File(dialog.directory, name)
    }

    @Composable override fun rememberDateTimePicker(): ((Boolean, String, (String) -> Unit) -> Unit)? {
        var request by remember { mutableStateOf<Triple<Boolean, String, (String) -> Unit>?>(null) }
        request?.let { (isDate, value, onChange) ->
            if (isDate) DatePickerPopup(value, { request = null }) { onChange(it); request = null }
            else TimePickerPopup(value, { request = null }) { onChange(it); request = null }
        }
        return { isDate, value, onChange -> request = Triple(isDate, value, onChange) }
    }

    @Composable override fun DriveBackupSection(setup: Boolean) = DesktopDriveControls(drive, controller.state, setup)

    @Composable override fun LanSyncSection() { lan?.let { dev.stillday.app.desktop.lan.DesktopLanControls(it) } }

    @Composable override fun OpsConnection() { ops?.let { dev.stillday.app.desktop.ops.DesktopOpsControls(it, drive, controller.state) } }

    @Composable override fun UpdateSettings() {
        WindowsSettings()
        updater?.let { dev.stillday.app.desktop.update.DesktopUpdateControls(it, appVersion, quit) }
    }

    @Composable override fun UpdateHost(automatic: Boolean, openUpdates: Boolean) {
        updater?.let { dev.stillday.app.desktop.update.DesktopUpdatePrompt(it, quit) }
    }

    override val notificationSettings: (@Composable (AppState, () -> Unit) -> Unit) = { state, onEnable -> DesktopNotificationSettings(controller, state, onEnable) }
    override val wakeAlarmControls: (@Composable (Preferences) -> Unit)? = null
    override val travelLocationEffects: (@Composable (Preferences, Int, (LocationCheck) -> Unit, () -> Unit) -> Unit)? = null
    override val travelPlaces: (@Composable (AppState, LocationCheck, () -> Unit, (FormSpec) -> Unit) -> Unit)? = null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun DatePickerPopup(value: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val day = runCatching { DisplayDates.parse(value) }.getOrElse { LocalDate.now() }
    val picker = rememberDatePickerState(initialSelectedDateMillis = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = {
            picker.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString()) } ?: onDismiss()
        }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }) { DatePicker(picker) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun TimePickerPopup(value: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val time = runCatching { LocalTime.parse(value) }.getOrElse { LocalTime.of(10, 0) }
    val picker = rememberTimePickerState(time.hour, time.minute, is24Hour = true)
    AlertDialog(onDismissRequest = onDismiss, text = { TimePicker(picker) },
        confirmButton = { TextButton(onClick = { onPick(String.format(Locale.ROOT, "%02d:%02d", picker.hour, picker.minute)) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/** Shown where Android has its updates section: this PC's startup setting and the version. */
@Composable private fun WindowsSettings() {
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { enabled = withContext(Dispatchers.IO) { StartWithWindows.isEnabled() } }
    SectionTitle("This PC")
    QuietCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Start with Windows", style = MaterialTheme.typography.titleMedium)
                Text(if (StartWithWindows.available) "Opens quietly in the tray when you sign in, so reminders and sync keep running."
                    else "Available in the installed app.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(enabled, { checked ->
                scope.launch {
                    error = runCatching { withContext(Dispatchers.IO) { StartWithWindows.setEnabled(checked) } }.exceptionOrNull()?.message
                    enabled = withContext(Dispatchers.IO) { StartWithWindows.isEnabled() }
                }
            }, enabled = StartWithWindows.available, modifier = Modifier.semantics { contentDescription = "Start with Windows" })
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Text("Closing the window keeps Stillday in the tray. Use the tray icon's Quit to stop it.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Reminder categories for this PC. Sounds follow Windows' notification settings. */
@Composable private fun DesktopNotificationSettings(vm: PlannerController, state: AppState, onEnable: () -> Unit) {
    Page {
        Text("Only the reminders you want.", style = MaterialTheme.typography.headlineLarge)
        Text("Switch each activity on or off. Reminders appear while Stillday runs, including from the tray.", style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(state.preferences.notifications, { if (it) onEnable() else vm.preferences { p -> p.copy(notifications = false) } },
                modifier = Modifier.semantics { contentDescription = "Enable all reminders" })
            Text("  Reminders")
        }
        if (!state.preferences.notifications) Text("Reminders are off. Your individual choices below are saved for when you enable them.")
        ReminderCategory.entries.forEach { category ->
            val rule = state.preferences.notificationRule(category)
            QuietCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(category.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Switch(rule.enabled, { enabled -> vm.preferences { it.copy(notificationRules = it.notificationRules + (category to rule.copy(enabled = enabled))) } },
                        modifier = Modifier.semantics { contentDescription = "Enable ${category.label}" })
                }
            }
        }
        Text("Windows Focus assist and notification settings still apply. The Fajr wake alarm is on the phone app only.", style = MaterialTheme.typography.bodySmall)
    }
}
