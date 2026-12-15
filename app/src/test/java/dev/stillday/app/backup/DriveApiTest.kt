package dev.stillday.app.backup

import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Status
import dev.stillday.app.data.plannerJson
import dev.stillday.domain.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.*
import org.junit.Assert.*
import java.io.IOException

class DriveApiTest {
    private val account = "person@example.com"
    private val server = MockWebServer()
    private val drive = FakeDrive()
    private val tokens = FakeTokens()
    private lateinit var api: DriveApi
    private fun content(title: String) = BackupContent.parse(plannerJson.encodeToString(Backup(exportedAt = "2026-11-11T12:00:00",
        preferences = Preferences(), data = Snapshot(semesters = listOf(Semester("s", title, "2026-10-01", "2027-02-28"))))))
    private val content = content("First")
    private val edited = content("Edited")
    @Before fun setup() { server.dispatcher = drive; server.start(); api = DriveApi(tokens, baseUrl = server.url("/").toString()) }
    @After fun close() { server.shutdown() }

    @Test fun createdBackupCanBeReadAndUpdatedWithoutAnyEtag() = runBlocking {
        val file = api.create(account, "My backup", content)
        val read = api.read(account, file.id)
        assertEquals(content.hash, read.content.hash); assertEquals(file.revision, read.revision)
        val saved = api.write(account, file.id, read.revision, edited)
        assertNotEquals(read.revision, saved.revision)
        assertEquals(saved.revision, api.read(account, file.id).revision)
        assertEquals(edited.text, drive.files.getValue(file.id).text)
        val patch = drive.calls.single { it.method == "PATCH" }
        assertEquals("/upload/drive/v3/files/${file.id}", patch.url.encodedPath)
        assertEquals("Bearer test-token", patch.authorization)
        assertTrue(drive.calls.all { it.ifMatch == null })
    }
    @Test fun staleRevisionIsRefusedWithoutSendingAnUpload() = runBlocking {
        val file = api.create(account, "My backup", content)
        drive.edit(file.id, edited)
        expectFailure<DriveConflictException> { api.write(account, file.id, file.revision!!, content("Third")) }
        assertEquals(0, drive.calls.count { it.method == "PATCH" })
        assertEquals(edited.text, drive.files.getValue(file.id).text)
    }
    @Test fun readDownloadsAgainWhenTheFileChangesDuringDownload() = runBlocking {
        val file = api.create(account, "My backup", content)
        drive.afterDownload = { drive.edit(file.id, edited) }
        assertEquals(edited.hash, api.read(account, file.id).content.hash)
        assertEquals(2, drive.calls.count { it.url.queryParameter("alt") == "media" })
    }
    @Test fun unchangedBackupCheckFetchesOnlyMetadata() = runBlocking {
        val file = api.create(account, "My backup", content)
        drive.calls.clear()
        assertTrue(api.unchanged(account, file.id, file.revision!!))
        assertNull(drive.calls.single().url.queryParameter("alt"))
    }
    @Test fun serverSideVersionChangesAreNotMistakenForEdits() = runBlocking {
        val file = api.create(account, "My backup", content)
        drive.files.getValue(file.id).version++
        assertTrue(api.unchanged(account, file.id, file.revision!!))
    }
    @Test fun eitherContentFieldOrVersionAloneStillIdentifiesARevision() = runBlocking {
        for (omitted in listOf(setOf("headRevisionId"), setOf("md5Checksum"), setOf("headRevisionId", "md5Checksum"))) {
            drive.omitted = omitted
            val file = api.create(account, "My backup", content)
            assertTrue(api.unchanged(account, file.id, file.revision!!))
            drive.edit(file.id, edited)
            assertFalse(api.unchanged(account, file.id, file.revision!!))
            api.write(account, file.id, api.read(account, file.id).revision, content)
            assertEquals(content.text, drive.files.getValue(file.id).text)
        }
    }
    @Test fun missingRevisionPreventsConnectingReadingOrUploading() = runBlocking {
        val file = api.create(account, "My backup", content)
        drive.omitted = setOf("headRevisionId", "md5Checksum", "version")
        expectFailure<IllegalArgumentException> { api.create(account, "Another", content) }
        drive.calls.clear()
        expectFailure<IllegalArgumentException> { api.read(account, file.id) }
        expectFailure<IllegalArgumentException> { api.write(account, file.id, file.revision!!, edited) }
        expectFailure<IllegalArgumentException> { api.write(account, file.id, "", edited) }
        assertEquals(2, drive.calls.size); assertEquals(0, drive.uploads)
    }
    @Test fun uploadThatDriveStoredDifferentlyIsNotReportedAsSaved() = runBlocking {
        val file = api.create(account, "My backup", content)
        drive.corruptUploads = true
        expectFailure<IOException> { api.write(account, file.id, file.revision!!, edited) }
        assertEquals(1, drive.calls.count { it.method == "PATCH" })
    }
    @Test fun expiredCachedTokenIsReplacedOnceWithoutAskingToReconnect() = runBlocking {
        tokens.current = "expired"; tokens.renewed = "test-token"
        assertTrue(api.list(account).isEmpty())
        assertEquals(listOf("expired"), tokens.invalidated)
    }
    @Test fun rejectedAuthorizationRequiresReconnect() = runBlocking {
        tokens.current = "revoked"
        expectFailure<DriveAuthException> { api.list(account) }
        assertEquals(2, drive.calls.size)
    }
    @Test fun listingUsesOnlyPrivateAppStorageAndFollowsPagination() = runBlocking {
        val first = api.create(account, "First", content); val second = api.create(account, "Second", edited)
        drive.files["foreign"] = FakeDrive.StoredFile("foreign", "Other", "{}", JsonObject(emptyMap()))
        drive.pageSize = 1; drive.calls.clear()
        assertEquals(listOf(first.id, second.id), api.list(account).map { it.id })
        assertEquals(listOf(null, "1"), drive.calls.map { it.url.queryParameter("pageToken") })
    }
    @Test fun creationSetsPrivateParentAndDoesNotTouchOtherBackups() = runBlocking {
        val first = api.create(account, "First backup", content)
        val second = api.create(account, "My backup", edited)
        assertNotEquals(first.id, second.id); assertEquals(content.text, drive.files.getValue(first.id).text)
        val call = drive.calls.last()
        assertEquals("POST", call.method)
        assertTrue(call.body.contains("appDataFolder")); assertTrue(call.body.contains("My backup")); assertTrue(call.body.contains("stilldayBackup"))
    }
    @Test fun futureAppOrTrashedBackupIsNeitherReadNorOverwritten() = runBlocking {
        val file = api.create(account, "My backup", content)
        val stored = drive.files.getValue(file.id)
        val properties = stored.properties
        stored.properties = JsonObject(properties + ("stilldayVersion" to JsonPrimitive("99999")))
        drive.calls.clear()
        expectFailure<IllegalArgumentException> { api.read(account, file.id) }
        expectFailure<IllegalArgumentException> { api.write(account, file.id, file.revision!!, edited) }
        stored.properties = properties; stored.trashed = true
        expectFailure<IllegalArgumentException> { api.write(account, file.id, file.revision!!, edited) }
        expectFailure<IllegalArgumentException> { api.write(account, "../other", file.revision!!, edited) }
        assertEquals(3, drive.calls.size); assertEquals(0, drive.uploads)
    }
    @Test fun missingFileAndOversizedBackupRemainFailures() = runBlocking {
        expectFailure<IOException> { api.read(account, "missing") }
        val file = api.create(account, "My backup", content)
        drive.fail = { call -> if (call.url.queryParameter("alt") == "media")
            MockResponse().setHeader("Content-Length", BackupContent.MAX_BYTES + 1) else null }
        expectFailure<IllegalArgumentException> { api.read(account, file.id) }
        assertEquals(1, drive.uploads)
    }
    @Test fun googleErrorReasonsBecomeDistinctInstructions() = runBlocking {
        suspend fun message(response: MockResponse): String {
            drive.fail = { response }
            return expectFailure<IOException> { api.list(account) }.message!!
        }
        assertTrue(message(FakeDrive.error(403, "accessNotConfigured", "Disabled", "PERMISSION_DENIED")).contains("API is not enabled"))
        assertTrue(message(FakeDrive.error(403, "forbidden", "Disabled", "PERMISSION_DENIED", "SERVICE_DISABLED")).contains("API is not enabled"))
        assertTrue(message(FakeDrive.error(403, "storageQuotaExceeded", "Full")).contains("storage is full"))
        assertTrue(message(FakeDrive.error(403, "userRateLimitExceeded", "Slow down")).contains("busy"))
        assertTrue(message(FakeDrive.error(429, "rateLimitExceeded", "Slow down", "RESOURCE_EXHAUSTED")).contains("busy"))
        assertTrue(message(FakeDrive.error(404, "notFound", "File not found.")).contains("not found"))
        val unknown = message(FakeDrive.error(403, "somethingNew", "Rejected test-token"))
        assertTrue(unknown.contains("somethingNew")); assertFalse(unknown.contains("test-token"))
        assertTrue(message(MockResponse().setResponseCode(503).setBody("<html>Unavailable</html>")).contains("HTTP 503"))
        assertTrue(message(MockResponse().setResponseCode(403)).contains("denied access"))
    }
    @Test fun onlyARealCancellationIsReportedAsOne() {
        fun error(code: Int) = ApiException(Status(code))
        assertTrue(driveConsentMessage(null).contains("cancelled"))
        assertTrue(driveConsentMessage(error(16)).contains("cancelled")); assertTrue(driveConsentMessage(error(12501)).contains("cancelled"))
        for (code in listOf(7, 8, 10, 17)) {
            assertFalse(driveConsentMessage(error(code)).contains("cancelled"))
            assertTrue(driveConsentMessage(error(code)).contains("status $code"))
            assertTrue(driveAuthorizationError(error(code)).message!!.contains("status $code"))
        }
        assertTrue(driveConsentMessage(error(10)).contains("SHA-1"))
    }
    @Test fun missingDrivePermissionDiscardsTheTokenAndRequiresReconnect() = runBlocking {
        for (response in listOf(FakeDrive.error(403, "insufficientPermissions", "Insufficient Permission"),
            FakeDrive.error(403, "forbidden", "Insufficient scopes", "PERMISSION_DENIED", "ACCESS_TOKEN_SCOPE_INSUFFICIENT"))) {
            tokens.invalidated.clear()
            drive.fail = { response }
            expectFailure<DriveAuthException> { api.list(account) }
            assertEquals(listOf("test-token"), tokens.invalidated)
        }
    }
}
