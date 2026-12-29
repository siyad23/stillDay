package dev.stillday.app.desktop

import com.sun.jna.Platform
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg

/** The "Start with Windows" setting: a value under the current user's Run key that launches Stillday into the tray. */
object StartWithWindows {
    const val RUN_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"
    const val VALUE_NAME = "Stillday"
    const val BACKGROUND_FLAG = "--background"

    /** The installed launcher, set by jpackage. Null when running from Gradle, where there is nothing stable to start. */
    fun launcher(): String? = System.getProperty("jpackage.app-path")?.takeIf { it.isNotBlank() && Platform.isWindows() }

    /** The Run-key command: the quoted launcher path followed by the background flag. */
    fun command(launcher: String): String {
        require(launcher.isNotBlank() && '"' !in launcher) { "Invalid launcher path" }
        return "\"$launcher\" $BACKGROUND_FLAG"
    }

    /** Whether a Run-key [value] starts this [launcher] (case-insensitive, as Windows paths are). */
    fun startsLauncher(value: String?, launcher: String): Boolean =
        value != null && value.trim().removePrefix("\"").substringBefore('"').equals(launcher, ignoreCase = true)

    val available: Boolean get() = launcher() != null

    fun isEnabled(): Boolean {
        val launcher = launcher() ?: return false
        return runCatching {
            Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, RUN_KEY, VALUE_NAME) &&
                startsLauncher(Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER, RUN_KEY, VALUE_NAME), launcher)
        }.getOrDefault(false)
    }

    fun setEnabled(enabled: Boolean) {
        val launcher = launcher() ?: error("Start with Windows works in the installed app.")
        if (enabled) Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, RUN_KEY, VALUE_NAME, command(launcher))
        else if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, RUN_KEY, VALUE_NAME))
            Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, RUN_KEY, VALUE_NAME)
    }
}
