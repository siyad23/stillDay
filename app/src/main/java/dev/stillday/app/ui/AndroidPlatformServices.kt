package dev.stillday.app.ui

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import dev.stillday.app.AgendaWidgets
import dev.stillday.app.BuildConfig
import dev.stillday.app.PlannerViewModel
import dev.stillday.app.R
import dev.stillday.app.data.AppState
import dev.stillday.domain.DisplayDates
import dev.stillday.domain.Preferences
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/** Android features for the shared screens: activity results, permissions, widgets, Drive sign-in, updates and alarms. */
class AndroidPlatformServices(private val vm: PlannerViewModel) : PlatformServices {
    override val appVersion: String = BuildConfig.VERSION_NAME

    @Composable override fun BackHandler(enabled: Boolean, onBack: () -> Unit) = androidx.activity.compose.BackHandler(enabled, onBack)

    @Composable override fun rememberNotificationPermission(onResult: (Boolean) -> Unit): (() -> Unit)? {
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), onResult)
        return if (Build.VERSION.SDK_INT >= 33) { { permission.launch(Manifest.permission.POST_NOTIFICATIONS) } } else null
    }

    @Composable override fun rememberSystemNotificationSettings(): (() -> Unit)? {
        val context = LocalContext.current
        return { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }
    }

    @Composable override fun rememberPinWidget(): (() -> Unit)? {
        val context = LocalContext.current
        return {
            if (!AgendaWidgets.pin(context)) Toast.makeText(context,
                "Long-press your home screen, choose Widgets, then Stillday agenda.", Toast.LENGTH_LONG).show()
        }
    }

    @Composable override fun rememberCreateDocument(mimeType: String, onResult: (DocumentWriter?) -> Unit): (String) -> Unit {
        val context = LocalContext.current
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mimeType)) { uri ->
            onResult(uri?.let { DocumentWriter { context.contentResolver.openOutputStream(it) } })
        }
        return { name -> launcher.launch(name) }
    }

    @Composable override fun rememberOpenDocument(onResult: (DocumentReader?) -> Unit): (Array<String>) -> Unit {
        val context = LocalContext.current
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            onResult(uri?.let { DocumentReader { context.contentResolver.openInputStream(it) } })
        }
        return { types -> launcher.launch(types) }
    }

    @Composable override fun rememberDateTimePicker(): ((Boolean, String, (String) -> Unit) -> Unit)? {
        val context = LocalContext.current
        val pickerTheme = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) R.style.Theme_Stillday_Picker_Dark else R.style.Theme_Stillday_Picker_Light
        return { isDate, value, onChange ->
            if (isDate) {
                val day = runCatching { DisplayDates.parse(value) }.getOrElse { LocalDate.now() }
                DatePickerDialog(context, pickerTheme, { _, year, month, date -> onChange(LocalDate.of(year, month + 1, date).toString()) }, day.year, day.monthValue - 1, day.dayOfMonth).show()
            } else {
                val time = runCatching { LocalTime.parse(value) }.getOrElse { LocalTime.of(10, 0) }
                TimePickerDialog(context, pickerTheme, { _, hour, minute -> onChange(String.format(Locale.ROOT, "%02d:%02d", hour, minute)) }, time.hour, time.minute, true).show()
            }
        }
    }

    @Composable override fun DriveBackupSection(setup: Boolean) = DriveBackupControls(vm, setup)

    @Composable override fun LanSyncSection() {
        if (BuildConfig.BUILD_TYPE == "studio") return
        SectionTitle("Sync with your PC")
        QuietCard { dev.stillday.app.lan.LanSyncControls(vm.getApplication<dev.stillday.app.StilldayApplication>().lanSync) }
    }

    @Composable override fun OpsConnection() {
        if (BuildConfig.BUILD_TYPE == "studio") return
        dev.stillday.app.ops.OpsConnectionControls(vm.getApplication<dev.stillday.app.StilldayApplication>().opsSync, vm.driveBackup, vm.state)
    }

    @Composable override fun UpdateSettings() = dev.stillday.app.ui.UpdateSettings(vm.updates)

    @Composable override fun UpdateHost(automatic: Boolean, openUpdates: Boolean) = dev.stillday.app.ui.UpdateHost(vm.updates, automatic, openUpdates)

    override val notificationSettings: (@Composable (AppState, () -> Unit) -> Unit) = { state, onEnable -> NotificationSettings(vm, state, onEnable) }

    override val wakeAlarmControls: (@Composable (Preferences) -> Unit)? =
        if (BuildConfig.BUILD_TYPE != "studio") { p -> WakeAlarmControls(vm, p) } else null

    override val travelLocationEffects: (@Composable (Preferences, Int, (LocationCheck) -> Unit, () -> Unit) -> Unit) =
        { preferences, refresh, updateCheck, offerReturn -> TravelLocationEffects(vm, preferences, refresh, updateCheck, offerReturn) }

    override val travelPlaces: (@Composable (AppState, LocationCheck, () -> Unit, (FormSpec) -> Unit) -> Unit) =
        { state, check, refresh, open -> TravelPlaces(vm, state, check, refresh, open) }
}

/** Provides the Android [PlatformServices] to shared screens. */
@Composable fun StilldayPlatform(vm: PlannerViewModel, content: @Composable () -> Unit) {
    val services = remember(vm) { AndroidPlatformServices(vm) }
    CompositionLocalProvider(LocalPlatformServices provides services, content = content)
}

/** The planner as the Android app shows it. */
@Composable fun AndroidPlannerApp(vm: PlannerViewModel, openUpdates: Boolean = false, initialRoute: String? = null,
    studioDay: StudioDayContent? = null, studioNavigation: StudioNavigation? = null) = StilldayPlatform(vm) {
    PlannerApp(vm.controller, openUpdates, initialRoute, studioDay, studioNavigation)
}
