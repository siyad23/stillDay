package dev.stillday.app.desktop.drive

import dev.stillday.app.backup.*
import dev.stillday.app.data.plannerJson
import dev.stillday.app.desktop.DesktopStorage
import dev.stillday.domain.Semester
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest
import java.time.LocalDate

/** A small stand-in for Drive v3's app-data files: metadata, media download, multipart create and update. */
private class MiniDrive : Dispatcher() {
    class File(val id: String, val name: String, var text: String, var revision: Int = 1)
    val files = linkedMapOf<String, File>()
    var metadataCalls = 0

    @Synchronized fun edit(id: String, text: String) { files.getValue(id).apply { this.text = text; revision++ } }
    @Synchronized fun text(id: String) = files.getValue(id).text

    @Synchronized override fun dispatch(request: RecordedRequest): MockResponse {
        val url = request.requestUrl!!
        if (request.getHeader("Authorization") != "Bearer token") return MockResponse().setResponseCode(401)
        val path = url.encodedPath
        if (path == "/drive/v3/files") return json(buildJsonObject { putJsonArray("files") { files.values.forEach { addJsonObject {
            put("id", it.id); put("name", it.name); put("modifiedTime", "2026-12-01T10:00:00Z") } } } })
        if (path == "/upload/drive/v3/files" && request.method == "POST") {
            val (meta, text) = parts(request)
            val file = File("file${files.size + 1}", meta.getValue("name").jsonPrimitive.content, text)
            files[file.id] = file
            return json(metadata(file))
        }
        val file = files[url.pathSegments.last()] ?: return MockResponse().setResponseCode(404)
        if (request.method == "PATCH") { file.text = parts(request).second; file.revision++; return json(metadata(file)) }
        if (url.queryParameter("alt") == "media") return MockResponse().setBody(file.text)
        metadataCalls++
        return json(metadata(file))
    }

    private fun metadata(file: File) = buildJsonObject {
        put("id", file.id); put("name", file.name); put("trashed", false); put("headRevisionId", "head-${file.revision}")
        put("md5Checksum", MessageDigest.getInstance("MD5").digest(file.text.toByteArray()).joinToString("") { "%02x".format(it) })
        putJsonObject("appProperties") { put("stilldayBackup", "1"); put("stilldayVersion", "33") }
    }
    private fun parts(request: RecordedRequest): Pair<JsonObject, String> {
        val body = request.body.readUtf8()
        val boundary = request.getHeader("Content-Type")!!.substringAfter("boundary=").trim('"')
        val parts = body.split("--$boundary").drop(1).dropLast(1).map { it.substringAfter("\r\n\r\n").removeSuffix("\r\n") }
        return Json.parseToJsonElement(parts[0]).jsonObject to parts[1]
    }
    private fun json(value: JsonObject) = MockResponse().setHeader("Content-Type", "application/json").setBody(value.toString())
}

class DesktopDriveSyncTest {
    @get:Rule val folder = TemporaryFolder()
    private val drive = MiniDrive()
    private val server = MockWebServer().apply { dispatcher = drive; start() }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    @After fun stop() { scope.cancel(); server.shutdown() }

    private val tokens = object : DriveTokens {
        override suspend fun token(account: String) = "token"
        override suspend fun invalidate(token: String) = Unit
    }
    private val plain = object : SecretCipher {
        override fun seal(plain: ByteArray) = plain
        override fun open(sealed: ByteArray) = sealed
    }

    private suspend fun until(what: String, condition: () -> Boolean) {
        withTimeoutOrNull(15_000) { while (!condition()) delay(50) } ?: fail("Timed out waiting: $what")
    }

    @Test fun localEditsUploadAndRemoteEditsArriveByPolling() = runBlocking {
        val storage = DesktopStorage(folder.root)
        val repository = storage.repository()
        repository.initialize()
        repository.setup("Semester 7", LocalDate.of(2026, 8, 1), LocalDate.of(2026, 12, 20))
        val sync = DesktopDriveSync(repository, storage, OAuthClient("id", "secret"), 33, scope, pollMillis = 300, cipher = plain,
            apiFactory = { DriveApi(tokens, 33, baseUrl = server.url("/").toString()) })
        assertTrue(sync.configured)
        sync.start()
        sync.create("person@example.com", "Stillday backup.json")
        assertEquals(BackupSyncPhase.SYNCED, sync.state.value.phase)
        val id = drive.files.keys.single()
        assertTrue(drive.text(id).contains("Semester 7"))

        // A local edit reaches Drive after the debounce.
        repository.change { it.copy(semesters = it.semesters + Semester(title = "Summer term", start = "2027-01-05", end = "2027-03-01")) }
        until("local edit uploaded") { drive.text(id).contains("Summer term") }
        until("synced again") { sync.state.value.phase == BackupSyncPhase.SYNCED && storage.driveLink.readText().contains(drive.files.getValue(id).revision.toString()) }

        // Another device edits Drive; the 10 s check (300 ms here) brings it in without any local action.
        val remote = BackupContent.parse(drive.text(id)).backup
        val edited = remote.copy(data = remote.data.copy(semesters = remote.data.semesters + Semester(title = "Phone term", start = "2027-04-01", end = "2027-06-01")))
        drive.edit(id, plannerJson.encodeToString(edited))
        until("remote edit applied") { repository.state.value.data.semesters.any { it.title == "Phone term" } }
        assertTrue(drive.metadataCalls > 2)
        assertEquals(BackupSyncPhase.SYNCED, sync.state.value.phase)

        sync.disconnect()
        assertNull(sync.state.value.link)
        assertFalse(storage.driveLink.exists())
    }

    @Test fun withoutAClientDriveIsNotConfigured() {
        val storage = DesktopStorage(folder.root)
        val sync = DesktopDriveSync(storage.repository(), storage, OAuthClient("", ""), 33, scope, cipher = plain)
        assertFalse(sync.configured)
        assertTrue(runCatching { runBlocking { sync.signIn() } }.isFailure)
    }
}
