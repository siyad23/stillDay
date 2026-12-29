package dev.stillday.app.desktop.update

import dev.stillday.app.data.AtomicTextFile
import dev.stillday.app.updates.UpdateHttpException
import dev.stillday.app.updates.UpdateTransport
import dev.stillday.domain.UpdatePolicy
import dev.stillday.domain.WindowsUpdateManifest
import dev.stillday.domain.WindowsUpdatePolicy
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*
import java.io.File
import java.security.MessageDigest

sealed interface WindowsRelease {
    data class Available(val manifest: WindowsUpdateManifest, val msiUrl: String, val notes: String, val tag: String) : WindowsRelease
    data object UpToDate : WindowsRelease
    data object NoRelease : WindowsRelease
    /** The latest release has no Windows installer (for example an Android-only release). */
    data object NotConfigured : WindowsRelease
}

/** Finds the Windows installer in Stillday's latest GitHub release, with the same checks as the Android updater. */
class WindowsReleaseSource(private val transport: UpdateTransport) {
    suspend fun check(installedVersionCode: Long): WindowsRelease {
        val body = try { transport.text(UpdatePolicy.API_URL, 1_000_000) }
        catch (e: UpdateHttpException) { if (e.status == 404) return WindowsRelease.NoRelease else throw e }
        val release = UpdatePolicy.json.parseToJsonElement(body).jsonObject
        if (release["draft"]?.jsonPrimitive?.booleanOrNull == true || release["prerelease"]?.jsonPrimitive?.booleanOrNull == true) return WindowsRelease.NoRelease
        val assets = release["assets"]?.jsonArray.orEmpty().map { it.jsonObject }
        fun asset(name: String) = assets.singleOrNull { it["name"]?.jsonPrimitive?.content == name }
        val metadata = asset(WindowsUpdatePolicy.MANIFEST_NAME) ?: return WindowsRelease.NotConfigured
        val metadataUrl = metadata.getValue("browser_download_url").jsonPrimitive.content
        UpdatePolicy.requireReleaseAsset(metadataUrl)
        val manifest = UpdatePolicy.json.decodeFromString(WindowsUpdateManifest.serializer(), transport.text(metadataUrl, 32_768))
        if (!WindowsUpdatePolicy.validateManifest(manifest, installedVersionCode)) return WindowsRelease.UpToDate
        val msi = asset(manifest.msiName) ?: error("The published installer is missing. Try again when the release is complete.")
        val msiUrl = msi.getValue("browser_download_url").jsonPrimitive.content
        UpdatePolicy.requireReleaseAsset(msiUrl)
        require(msi["size"]?.jsonPrimitive?.longOrNull == manifest.sizeBytes) { "The installer size does not match its update details." }
        msi["digest"]?.jsonPrimitive?.contentOrNull?.let { digest ->
            require(digest.equals("sha256:${manifest.sha256}", true)) { "The installer checksum does not match GitHub's checksum." }
        }
        return WindowsRelease.Available(manifest, msiUrl, release["body"]?.jsonPrimitive?.contentOrNull.orEmpty().take(6000),
            release["tag_name"]?.jsonPrimitive?.contentOrNull.orEmpty())
    }
}

enum class UpdatePhase { IDLE, CHECKING, UP_TO_DATE, AVAILABLE, DOWNLOADING, READY, INSTALLING, ERROR }
data class DesktopUpdateState(val phase: UpdatePhase = UpdatePhase.IDLE, val update: WindowsRelease.Available? = null,
    val downloaded: Long = 0, val message: String? = null, val automatic: Boolean = true, val installer: File? = null)

/**
 * Checks for, downloads and installs Windows updates. The MSI runs with a progress bar only (`/passive`) after this
 * app quits, then Stillday opens again. Data in %APPDATA%\Stillday is untouched by the installer.
 */
class DesktopUpdater(private val source: WindowsReleaseSource, private val transport: UpdateTransport, private val folder: File,
    private val settings: File, private val installedVersionCode: Long, private val scope: CoroutineScope,
    /** The installed Stillday.exe, or null when running from a build (no installer to update). */
    val appExe: File? = System.getProperty("jpackage.app-path")?.let(::File),
    private val launch: (List<String>) -> Unit = { ProcessBuilder(it).start() },
    private val now: () -> Long = System::currentTimeMillis) {
    private val mutable = MutableStateFlow(DesktopUpdateState(automatic = readAutomatic()))
    val state: StateFlow<DesktopUpdateState> = mutable.asStateFlow()
    private var job: Job? = null

    /** Checks shortly after start and then daily while automatic checks are on. */
    fun start(firstDelayMillis: Long = 60_000, intervalMillis: Long = 24 * 60 * 60_000L) {
        // Last run's installer and script are spent; the install log is kept so a failed update can be looked into.
        folder.listFiles()?.filter { it.name != INSTALL_LOG }?.forEach { it.delete() }
        scope.launch {
            delay(firstDelayMillis)
            while (isActive) {
                if (mutable.value.automatic && mutable.value.phase in setOf(UpdatePhase.IDLE, UpdatePhase.UP_TO_DATE, UpdatePhase.ERROR)) check(quiet = true)
                delay(intervalMillis)
            }
        }
    }

    fun setAutomatic(enabled: Boolean) {
        mutable.value = mutable.value.copy(automatic = enabled)
        runCatching { AtomicTextFile(settings).write(buildJsonObject { put("automatic", enabled) }.toString()) }
    }

    suspend fun check(quiet: Boolean = false) {
        if (mutable.value.phase in setOf(UpdatePhase.CHECKING, UpdatePhase.DOWNLOADING, UpdatePhase.INSTALLING)) return
        mutable.value = mutable.value.copy(phase = UpdatePhase.CHECKING, message = null)
        mutable.value = try {
            when (val result = withContext(Dispatchers.IO) { source.check(installedVersionCode) }) {
                is WindowsRelease.Available -> mutable.value.copy(phase = UpdatePhase.AVAILABLE, update = result)
                WindowsRelease.UpToDate -> mutable.value.copy(phase = UpdatePhase.UP_TO_DATE, message = "Stillday is up to date.")
                WindowsRelease.NoRelease, WindowsRelease.NotConfigured -> mutable.value.copy(phase = UpdatePhase.UP_TO_DATE,
                    message = "No Windows update is published yet.")
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            mutable.value.copy(phase = if (quiet) UpdatePhase.IDLE else UpdatePhase.ERROR, message = e.message ?: "Couldn't check for updates.")
        }
    }

    /** Downloads and verifies the installer; the state becomes READY with the file. */
    fun download() {
        val update = mutable.value.update ?: return
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            mutable.value = mutable.value.copy(phase = UpdatePhase.DOWNLOADING, downloaded = 0, message = null)
            folder.mkdirs()
            val target = File(folder, update.manifest.msiName)
            try {
                target.delete()
                transport.download(update.msiUrl, target, update.manifest.sizeBytes) { mutable.value = mutable.value.copy(downloaded = it) }
                WindowsUpdatePolicy.validateDownload(update.manifest, target.length(), sha256(target))
                mutable.value = mutable.value.copy(phase = UpdatePhase.READY, installer = target)
            } catch (e: CancellationException) { target.delete(); throw e }
            catch (e: Exception) {
                target.delete()
                mutable.value = mutable.value.copy(phase = UpdatePhase.ERROR, message = e.message ?: "The download failed. Try again.")
            }
        }
    }

    /** Starts the installer after this app quits ([quit] must exit the process promptly), then reopens Stillday. */
    fun install(quit: () -> Unit) {
        val installer = mutable.value.installer?.takeIf { it.isFile } ?: return
        val exe = appExe ?: run { mutable.value = mutable.value.copy(phase = UpdatePhase.ERROR, message = "Updates install only in the installed app."); return }
        // Re-check right before running: the file must still be exactly what the release published.
        val update = mutable.value.update ?: return
        try { WindowsUpdatePolicy.validateDownload(update.manifest, installer.length(), sha256(installer)) }
        catch (e: IllegalArgumentException) { installer.delete(); mutable.value = mutable.value.copy(phase = UpdatePhase.ERROR, message = e.message); return }
        // The old version's uninstall wipes its whole folder, so an installer inside it would vanish mid-install.
        if (installer.canonicalFile.startsWith(exe.canonicalFile.parentFile)) {
            mutable.value = mutable.value.copy(phase = UpdatePhase.ERROR, message = "The update was saved inside the app folder. Install it from the release page instead.")
            return
        }
        val script = File(folder, "install-${now()}.cmd")
        script.writeText(installScript(installer, exe, File(folder, INSTALL_LOG)), Charsets.UTF_8)
        mutable.value = mutable.value.copy(phase = UpdatePhase.INSTALLING)
        launch(listOf("cmd.exe", "/c", script.absolutePath))
        quit()
    }

    private fun readAutomatic(): Boolean = runCatching {
        if (!settings.exists()) true else Json.parseToJsonElement(AtomicTextFile(settings).read()).jsonObject["automatic"]?.jsonPrimitive?.booleanOrNull ?: true
    }.getOrDefault(true)

    companion object {
        const val INSTALL_LOG = "install.log"

        /**
         * Where installers are downloaded: `%LOCALAPPDATA%\Stillday Updates`, beside the installed app, never inside
         * it. The MSI installs to `%LOCALAPPDATA%\Stillday`, and removing the old version (which a major upgrade does
         * before copying the new files) deletes that whole folder, including an installer saved there.
         */
        fun downloadFolder(localAppData: File?, fallback: File): File =
            localAppData?.let { File(it, "Stillday Updates") } ?: File(fallback, "updates")

        fun sha256(file: File): String = MessageDigest.getInstance("SHA-256").let { digest ->
            file.inputStream().use { input -> val buffer = ByteArray(1 shl 16); while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) } }
            digest.digest().joinToString("") { "%02x".format(it) }
        }

        /**
         * Waits for this app to exit, installs with a progress bar and no questions (logging to [log]), then opens
         * Stillday again. A cancelled or failed install that was rolled back leaves the old version, which opens. If no
         * Stillday is left at all, the installer opens with its full window so the person can retry and see any error.
         */
        fun installScript(installer: File, exe: File, log: File): String {
            val paths = listOf(installer, exe, log).map { it.absolutePath }
            require(paths.none { it.contains('"') || it.contains('%') || it.contains('\n') || it.contains('!') }) { "Unexpected installer path." }
            val (msi, app, logPath) = paths
            return listOf("@echo off", "timeout /t 2 /nobreak >nul",
                "start \"\" /wait msiexec /i \"$msi\" /passive /norestart /l*v \"$logPath\"",
                "if exist \"$app\" (",
                "  del \"$msi\"",
                "  start \"\" \"$app\"",
                ") else (",
                "  start \"\" msiexec /i \"$msi\"",
                ")",
                "del \"%~f0\"").joinToString("\r\n", postfix = "\r\n")
        }
    }
}
