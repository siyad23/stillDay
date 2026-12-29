package dev.stillday.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import dev.stillday.app.data.AppState
import dev.stillday.domain.Preferences
import java.io.InputStream
import java.io.OutputStream

/** Opens a file the user chose. Null means it could not be opened. */
fun interface DocumentReader { fun open(): InputStream? }
/** Opens the destination the user chose for writing. Null means it could not be opened. */
fun interface DocumentWriter { fun open(): OutputStream? }

/**
 * What the shared screens need from the platform they run on. Each platform provides one through
 * [LocalPlatformServices]. A nullable member is a feature that platform does not have; its controls are hidden.
 */
interface PlatformServices {
    /** Shown as the app version in Settings. */
    val appVersion: String

    /** Handles the platform's back gesture or key while [enabled]. */
    @Composable fun BackHandler(enabled: Boolean, onBack: () -> Unit)

    /**
     * Returns a request for permission to show notifications, which reports whether it was granted. Null when the
     * platform needs no permission, so reminders can be enabled directly.
     */
    @Composable fun rememberNotificationPermission(onResult: (Boolean) -> Unit): (() -> Unit)?

    /** Opens the system's notification settings for this app, or null if there are none. */
    @Composable fun rememberSystemNotificationSettings(): (() -> Unit)?

    /** Offers to add the agenda widget, or null where there are no widgets. */
    @Composable fun rememberPinWidget(): (() -> Unit)?

    /** Asks where to save a new file (suggested name passed to the result). Gives null when cancelled. */
    @Composable fun rememberCreateDocument(mimeType: String, onResult: (DocumentWriter?) -> Unit): (suggestedName: String) -> Unit

    /** Asks for a file to open, limited to the given types. Gives null when cancelled. */
    @Composable fun rememberOpenDocument(onResult: (DocumentReader?) -> Unit): (mimeTypes: Array<String>) -> Unit

    /**
     * Shows a date or time picker for a form field and reports the chosen ISO value ("2026-08-10" or "14:05"). Null when
     * the platform has no picker; the value is then typed.
     */
    @Composable fun rememberDateTimePicker(): ((isDate: Boolean, value: String, onChange: (String) -> Unit) -> Unit)?

    /** Google Drive backup controls: the first-run setup card when [setup], otherwise the Settings section. */
    @Composable fun DriveBackupSection(setup: Boolean)

    /** Same-Wi-Fi sync between the phone and the desktop app: pairing and status. Nothing where unsupported. */
    @Composable fun LanSyncSection() {}

    /**
     * The Google account behind Ops: connect (Android consent screen, or the browser on Windows), the connected account
     * and disconnect. Shown inside the Ops settings; nothing where Sheets is unsupported.
     */
    @Composable fun OpsConnection() {}

    /** The app updates section in Settings. */
    @Composable fun UpdateSettings()

    /** Checks for and offers app updates while the planner is open. */
    @Composable fun UpdateHost(automatic: Boolean, openUpdates: Boolean)

    /** The notification categories and sounds page, or null if the platform has no such page. */
    val notificationSettings: (@Composable (state: AppState, onEnable: () -> Unit) -> Unit)?

    /** Controls for the Fajr wake-up alarm, or null where alarms are unavailable. */
    val wakeAlarmControls: (@Composable (preferences: Preferences) -> Unit)?

    /** Detects the current place while the planner is visible, or null without location access. */
    val travelLocationEffects: (@Composable (preferences: Preferences, refresh: Int, updateCheck: (LocationCheck) -> Unit,
        offerReturn: () -> Unit) -> Unit)?

    /** The current place and saved places, or null without location access. */
    val travelPlaces: (@Composable (state: AppState, check: LocationCheck, refresh: () -> Unit, open: (FormSpec) -> Unit) -> Unit)?
}

val LocalPlatformServices = staticCompositionLocalOf<PlatformServices> { error("No PlatformServices provided") }
