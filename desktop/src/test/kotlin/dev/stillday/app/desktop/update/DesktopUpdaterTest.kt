package dev.stillday.app.desktop.update

import dev.stillday.app.updates.UpdateTransport
import dev.stillday.domain.UpdatePolicy
import dev.stillday.domain.WindowsUpdateManifest
import dev.stillday.domain.WindowsUpdatePolicy
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class DesktopUpdaterTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @After fun close() { scope.cancel() }

    private val base = "https://github.com/${UpdatePolicy.REPOSITORY}/releases/download/v1.0.32"
    private val msiBytes = ByteArray(300_000) { (it % 251).toByte() }
    private fun hex(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private inner class FakeGitHub(var manifest: WindowsUpdateManifest = WindowsUpdateManifest(versionCode = 34, versionName = "1.0.32",
        msiName = WindowsUpdatePolicy.MSI_NAME, sizeBytes = msiBytes.size.toLong(), sha256 = hex(msiBytes)),
        var served: ByteArray = msiBytes, var withWindows: Boolean = true, var msiUrl: String = "$base/${WindowsUpdatePolicy.MSI_NAME}") : UpdateTransport {
        override suspend fun text(url: String, maxBytes: Int): String = when (url) {
            UpdatePolicy.API_URL -> buildJsonObject {
                put("tag_name", "v1.0.32"); put("draft", false); put("prerelease", false); put("body", "Notes")
                putJsonArray("assets") {
                    addJsonObject { put("name", "Stillday.apk"); put("browser_download_url", "$base/Stillday.apk"); put("size", 10) }
                    if (withWindows) {
                        addJsonObject { put("name", WindowsUpdatePolicy.MANIFEST_NAME); put("browser_download_url", "$base/${WindowsUpdatePolicy.MANIFEST_NAME}"); put("size", 300) }
                        addJsonObject { put("name", manifest.msiName); put("browser_download_url", msiUrl); put("size", manifest.sizeBytes)
                            put("digest", "sha256:${manifest.sha256}") }
                    }
                }
            }.toString()
            "$base/${WindowsUpdatePolicy.MANIFEST_NAME}" -> UpdatePolicy.json.encodeToString(WindowsUpdateManifest.serializer(), manifest)
            else -> error("Unexpected $url")
        }
        override suspend fun download(url: String, destination: File, expectedBytes: Long, progress: (Long) -> Unit) {
            assertEquals(msiUrl, url); destination.writeBytes(served); progress(served.size.toLong())
        }
    }

    /** The installed app lives in its own folder, as `%LOCALAPPDATA%\\Stillday`; downloads go beside it. */
    private fun updater(github: FakeGitHub, installed: Long = 33, exe: File? = File(folder.root, "Stillday/Stillday.exe"),
        launched: MutableList<List<String>> = mutableListOf(), downloads: File = folder.newFolder()) =
        DesktopUpdater(WindowsReleaseSource(github), github, downloads, File(folder.root, "updates-${System.nanoTime()}.json"), installed, scope,
            appExe = exe, launch = { launched += it })

    private suspend fun DesktopUpdater.until(phase: UpdatePhase) = withTimeout(5_000) { while (state.value.phase != phase) delay(5) }

    @Test fun aNewerReleaseIsDownloadedVerifiedAndInstalledAfterQuitting() = runBlocking {
        val launched = mutableListOf<List<String>>()
        val updater = updater(FakeGitHub(), launched = launched)
        updater.check()
        assertEquals(UpdatePhase.AVAILABLE, updater.state.value.phase)
        updater.download(); updater.until(UpdatePhase.READY)
        var quit = false
        updater.install { quit = true }
        assertTrue(quit)
        val command = launched.single()
        assertEquals(listOf("cmd.exe", "/c"), command.take(2))
        val script = File(command[2]).readText()
        assertTrue(script, script.contains("msiexec /i \"${updater.state.value.installer!!.absolutePath}\" /passive /norestart"))
        assertTrue(script.contains("Stillday.exe"))
    }

    /** Removing the old version deletes its install folder; an installer saved there vanished mid-update (Error 1316). */
    @Test fun downloadsAreKeptOutsideTheInstallFolder() {
        val local = File("C:\\Users\\A B\\AppData\\Local")
        val downloads = DesktopUpdater.downloadFolder(local, File("C:\\Users\\A B\\AppData\\Roaming\\Stillday"))
        assertEquals(File(local, "Stillday Updates"), downloads)
        assertFalse(downloads.startsWith(File(local, "Stillday")))
    }

    @Test fun anInstallerInsideTheAppFolderIsNotRun() = runBlocking {
        val launched = mutableListOf<List<String>>()
        val app = folder.newFolder("Installed")
        val updater = updater(FakeGitHub(), exe = File(app, "Stillday.exe"), launched = launched, downloads = File(app, "updates").apply { mkdirs() })
        updater.check(); updater.download(); updater.until(UpdatePhase.READY)
        updater.install { fail("Must not quit") }
        assertEquals(UpdatePhase.ERROR, updater.state.value.phase)
        assertTrue(launched.isEmpty())
    }

    @Test fun startClearsSpentInstallersButKeepsTheInstallLog() {
        val downloads = folder.newFolder()
        val log = File(downloads, DesktopUpdater.INSTALL_LOG).apply { writeText("log") }
        val spent = listOf(File(downloads, WindowsUpdatePolicy.MSI_NAME), File(downloads, "install-1.cmd")).onEach { it.writeText("x") }
        updater(FakeGitHub(), downloads = downloads).start(firstDelayMillis = 60_000)
        assertTrue(log.exists())
        assertTrue(spent.none { it.exists() })
    }

    @Test fun aWrongChecksumIsNeverInstalled() = runBlocking {
        val launched = mutableListOf<List<String>>()
        val github = FakeGitHub(served = msiBytes.copyOf().also { it[0] = 99 })
        val updater = updater(github, launched = launched)
        updater.check(); updater.download(); updater.until(UpdatePhase.ERROR)
        assertTrue(updater.state.value.message!!.contains("checksum"))
        updater.install { fail("Must not quit") }
        assertTrue(launched.isEmpty())
        assertNull(updater.state.value.installer)
    }

    @Test fun aFileChangedAfterDownloadIsRefusedAtInstall() = runBlocking {
        val launched = mutableListOf<List<String>>()
        val updater = updater(FakeGitHub(), launched = launched)
        updater.check(); updater.download(); updater.until(UpdatePhase.READY)
        updater.state.value.installer!!.appendBytes(byteArrayOf(1))
        updater.install { fail("Must not quit") }
        assertEquals(UpdatePhase.ERROR, updater.state.value.phase)
        assertTrue(launched.isEmpty())
    }

    @Test fun upToDateAndAndroidOnlyReleasesOfferNothing() = runBlocking {
        val current = updater(FakeGitHub(), installed = 34); current.check()
        assertEquals(UpdatePhase.UP_TO_DATE, current.state.value.phase)
        val androidOnly = updater(FakeGitHub(withWindows = false)); androidOnly.check()
        assertEquals(UpdatePhase.UP_TO_DATE, androidOnly.state.value.phase)
        assertNull(androidOnly.state.value.update)
    }

    @Test fun installersFromOutsideTheReleaseRepositoryAreRefused() = runBlocking {
        val updater = updater(FakeGitHub(msiUrl = "https://github.com/someone-else/stillDay/releases/download/v1.0.32/Stillday-windows.msi"))
        updater.check()
        assertEquals(UpdatePhase.ERROR, updater.state.value.phase)
    }

    @Test fun runningFromABuildCannotInstall() = runBlocking {
        val launched = mutableListOf<List<String>>()
        val updater = updater(FakeGitHub(), exe = null, launched = launched)
        updater.check(); updater.download(); updater.until(UpdatePhase.READY)
        updater.install { fail("Must not quit") }
        assertTrue(launched.isEmpty())
    }

    @Test fun theAutomaticSettingIsRemembered() {
        val settings = File(folder.root, "u.json")
        val github = FakeGitHub()
        DesktopUpdater(WindowsReleaseSource(github), github, folder.newFolder(), settings, 33, scope).setAutomatic(false)
        assertFalse(DesktopUpdater(WindowsReleaseSource(github), github, folder.newFolder(), settings, 33, scope).state.value.automatic)
    }

    @Test fun installScriptQuotesPathsWithSpaces() {
        val msi = "C:\\Users\\A B (C)\\AppData\\Local\\Stillday Updates\\Stillday-windows.msi"
        val exe = "C:\\Users\\A B (C)\\AppData\\Local\\Stillday\\Stillday.exe"
        val script = DesktopUpdater.installScript(File(msi), File(exe), File("C:\\Users\\A B (C)\\AppData\\Local\\Stillday Updates\\install.log"))
        assertTrue(script, script.contains("msiexec /i \"$msi\" /passive /norestart /l*v \"C:\\Users\\A B (C)\\AppData\\Local\\Stillday Updates\\install.log\""))
        assertTrue(script.contains("if exist \"$exe\" ("))
        assertTrue(script.contains("start \"\" \"$exe\""))
        // Nothing left to open: the installer's own window lets the person retry and see why.
        assertTrue(script.contains("start \"\" msiexec /i \"$msi\"\r\n"))
    }

    /** Runs the real script with cmd.exe and stand-ins for msiexec and the app (Windows only). */
    @Test fun installScriptRunsOnWindows() {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val dir = folder.newFolder("run (1)")
        val msi = File(dir, "Stillday-windows.msi").apply { writeText("msi") }
        val script = DesktopUpdater.installScript(msi, File(dir, "missing.exe"), File(dir, "install.log"))
            // Plain echo instead of starting msiexec: `start` would open a console window for a built-in command.
            .replace("timeout /t 2 /nobreak >nul", "rem").replace("start \"\" /wait msiexec", "echo").replace("start \"\" msiexec", "echo").replace("start \"\" ", "echo ")
        assertFalse(script, "start \"\"" in script)
        val file = File(dir, "install.cmd").apply { writeText(script) }
        val process = ProcessBuilder("cmd.exe", "/c", file.absolutePath).redirectErrorStream(true)
            .redirectOutput(File(dir, "out.txt")).start()
        val done = process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)
        if (!done) process.destroyForcibly()
        assertTrue("the script finished", done)
        // A script deleting itself always ends with "The batch file cannot be found" (exit 1), so check what it did.
        val output = File(dir, "out.txt").readText()
        assertTrue(output, output.lines().any { it.trim() == "/i \"${msi.absolutePath}\"" })
        assertTrue("the installer is kept for a retry when no app is left", msi.exists())
        assertFalse("the script removes itself", file.exists())
    }
}
