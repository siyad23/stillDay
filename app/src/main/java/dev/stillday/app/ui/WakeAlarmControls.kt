package dev.stillday.app.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.stillday.app.PlannerViewModel
import dev.stillday.app.WakeAlarms
import dev.stillday.domain.*
import java.time.Instant
import java.time.ZoneId

@Composable fun WakeAlarmControls(vm: PlannerViewModel, p: Preferences) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(p) {
        WakeAlarms.refresh(context, p)
        refresh++
        onPauseOrDispose { }
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) vm.preferences { it.copy(wakeAlarmEnabled = true) }
        else Toast.makeText(context, "Allow notifications so your alarm has snooze and dismiss controls.", Toast.LENGTH_LONG).show()
        refresh++
    }
    fun openSettings(intent: Intent) {
        runCatching { context.startActivity(intent) }.onFailure { Toast.makeText(context, "This setting is unavailable on this device.", Toast.LENGTH_LONG).show() }
    }
    // Read again after returning from Android's access screens.
    val exact = remember(refresh, p) { WakeAlarms.allowed(context) }
    val notifications = remember(refresh, p) { WakeAlarms.notificationsAllowed(context) }
    val scheduled = remember(refresh, p) { WakeAlarms.nextScheduled(context) }
    SectionTitle("Wake-up alarm")
    QuietCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(p.wakeAlarmEnabled, { enabled ->
                when {
                    !enabled -> vm.preferences { it.copy(wakeAlarmEnabled = false) }
                    p.prayerTimes.isEmpty() -> Toast.makeText(context, "Set your prayer times first.", Toast.LENGTH_LONG).show()
                    Build.VERSION.SDK_INT >= 33 && !notifications -> notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else -> vm.preferences { it.copy(wakeAlarmEnabled = true) }
                }
            })
            Text("  Automatic Fajr wake-up", style = MaterialTheme.typography.bodyLarge)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(p.highAlarmVolume, { high -> vm.preferences { it.copy(highAlarmVolume = high) } })
            Text("Raise alarm volume to maximum", style = MaterialTheme.typography.bodyMedium)
        }
        Text("Stillday manages this alarm, including while the app is closed. It updates when you change Fajr or your wake-up offset. Volume changes apply to the phone's alarm stream when it rings.", style = MaterialTheme.typography.bodyMedium)
        if (p.wakeAlarmEnabled && !exact) {
            Text("Alarm not scheduled: allow Alarms & reminders.", color = MaterialTheme.colorScheme.error)
            if (Build.VERSION.SDK_INT >= 31) OutlinedButton(onClick = {
                openSettings(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")))
            }) { Text("Allow alarms & reminders") }
        }
        if (p.wakeAlarmEnabled && !notifications) {
            Text("Alarm not scheduled: allow Stillday notifications.", color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }) { Text("Notification settings") }
        }
        if (p.wakeAlarmEnabled && scheduled > 0) {
            val at = Instant.ofEpochMilli(scheduled).atZone(ZoneId.of(p.timezone)).toLocalDateTime()
            Text("Next alarm: ${dateLabel(at.toString())} · ${timeLabel(at.toString())}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        if (p.wakeAlarmEnabled && Build.VERSION.SDK_INT >= 34 && !context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()) {
            TextButton(onClick = { openSettings(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}"))) }) { Text("Allow alarm screen on lock screen") }
        }
        Text("The alarm follows Android's Do Not Disturb and device policies. Check that alarms are allowed in your sleep settings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(enabled = p.prayerTimes.isNotEmpty(), onClick = {
            val intent = WakeAlarms.clockIntent(p)
            if (intent == null || intent.resolveActivity(context.packageManager) == null) Toast.makeText(context, "No compatible Clock app found.", Toast.LENGTH_LONG).show()
            else { if (p.highAlarmVolume) WakeAlarms.raiseVolume(context); openSettings(intent) }
        }) { Text("Create optional Clock backup alarm") }
        Text("Clock backup alarms are separate. Edit or remove them in Clock if Fajr changes.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { openSettings(Intent(AlarmClock.ACTION_SHOW_ALARMS)) }) { Text("Open Clock") }
    }
}
