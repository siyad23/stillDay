package dev.stillday.app.backup

import dev.stillday.app.data.plannerJson
import dev.stillday.domain.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockWebServer
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** The real engine and HTTP client against a stateful server that behaves like Drive v3. */
class DriveSyncEndToEndTest {
    private val account = "person@example.com"
    private val server = MockWebServer()
    private val drive = FakeDrive()
    private lateinit var api: DriveApi
    private val base = content("Base")
    @get:Rule val folder = TemporaryFolder()
    @Before fun setup() { server.dispatcher = drive; server.start(); api = DriveApi(FakeTokens(), APP_VERSION, baseUrl = server.url("/").toString()) }
    @After fun close() { server.shutdown() }

    private fun content(title: String) = BackupContent.parse(plannerJson.encodeToString(Backup(exportedAt = "2026-11-11T12:00:00",
        preferences = Preferences(onboardingComplete = true), data = Snapshot(semesters = listOf(Semester("s", title, "2026-10-01", "2027-02-28"))))))

    private class Local(var content: BackupContent) : BackupLocalStore {
        val preserved = mutableListOf<BackupContent>()
        override suspend fun read() = content
        override suspend fun replace(content: BackupContent, expectedHash: String) {
            if (this.content.hash != expectedHash) throw LocalBackupChangedException()
            this.content = content
        }
        override suspend fun preserve(local: BackupContent, remote: BackupContent) { preserved += listOf(local, remote) }
    }
    /** Stores the same JSON text that a phone keeps in SharedPreferences. */
    private class Links(var saved: String?) : DriveLinkStore {
        override fun read(): DriveLink? = saved?.let { plannerJson.decodeFromString<DriveLink>(it) }
        override fun save(link: DriveLink?) { saved = link?.let { plannerJson.encodeToString(it) } }
    }
    private inner class Phone(start: BackupContent, link: String) {
        val local = Local(start)
        val links = Links(link)
        val baseFolder: File = folder.newFolder()
        val engine = BackupSyncEngine(local, api, links, FileBackupBases(baseFolder))
        val title get() = local.content.backup.data.semesters.single().title
        fun edit(title: String) { local.content = content(title) }
        suspend fun sync() = engine.sync().phase
    }
    private suspend fun connected(): Phone {
        val file = api.create(account, "My backup", base)
        return Phone(base, plannerJson.encodeToString(DriveLink(account, file.id, file.name, base.hash, 1, file.revision)))
    }
    private val remoteTitle get() = BackupContent.parse(drive.files.values.single().text).backup.data.semesters.single().title

    @Test fun editsTravelBetweenTwoDevicesThroughTheSameFile() = runBlocking {
        val first = connected(); val second = Phone(base, first.links.saved!!)
        assertEquals(BackupSyncPhase.SYNCED, first.sync())
        assertEquals(1, drive.uploads)

        first.edit("Edited on first")
        assertEquals(BackupSyncPhase.SYNCED, first.sync())
        assertEquals("Edited on first", remoteTitle); assertEquals(2, drive.uploads)

        assertEquals(BackupSyncPhase.SYNCED, second.sync())
        assertEquals("Edited on first", second.title); assertEquals(2, drive.uploads)

        second.edit("Edited on second")
        assertEquals(BackupSyncPhase.SYNCED, second.sync())
        assertEquals(BackupSyncPhase.SYNCED, first.sync())
        assertEquals("Edited on second", first.title)

        drive.calls.clear()
        assertEquals(BackupSyncPhase.SYNCED, first.sync())
        assertNull(drive.calls.single().url.queryParameter("alt"))
    }
    @Test fun conflictingEditsWaitAndCanKeepThisDevice() = runBlocking {
        val phone = connected(); phone.edit("Mine")
        drive.edit(phone.links.read()!!.fileId, content("Theirs"))
        val result = phone.engine.sync()
        assertEquals(BackupSyncPhase.CONFLICT, result.phase)
        assertEquals("Theirs", remoteTitle); assertEquals("Mine", phone.title)
        assertEquals(BackupSyncPhase.SYNCED, phone.engine.resolve(result.conflict!!, false).phase)
        assertEquals("Mine", remoteTitle)
        assertTrue(phone.local.preserved.any { it.hash == content("Theirs").hash })
        assertEquals(BackupSyncPhase.SYNCED, phone.sync())
    }
    @Test fun conflictingEditsWaitAndCanUseDrive() = runBlocking {
        val phone = connected(); phone.edit("Mine")
        drive.edit(phone.links.read()!!.fileId, content("Theirs"))
        val conflict = phone.engine.sync().conflict!!
        assertEquals(BackupSyncPhase.SYNCED, phone.engine.resolve(conflict, true).phase)
        assertEquals("Theirs", phone.title); assertEquals("Theirs", remoteTitle)
        assertTrue(phone.local.preserved.any { it.hash == content("Mine").hash })
        assertEquals(1, drive.uploads)
    }
    @Test fun connectionsSavedByEarlierVersionsRecoverOnTheNextSync() = runBlocking {
        for (saved in listOf("", ""","remoteEtag":null""", ""","remoteEtag":"\"old-etag\""""")) {
            drive.files.clear()
            val file = api.create(account, "My backup", base)
            val phone = Phone(base, """{"account":"$account","fileId":"${file.id}","name":"My backup","baseHash":"${base.hash}","lastSynced":123$saved}""")
            phone.edit("Edited while sync was broken")
            assertEquals(BackupSyncPhase.SYNCED, phone.sync())
            assertEquals("Edited while sync was broken", remoteTitle)
            assertTrue(phone.local.preserved.isEmpty())
            assertTrue(api.unchanged(account, file.id, phone.links.read()!!.remoteRevision!!))
        }
    }
    /** The same content as an app version without the autoFillDay setting wrote it, with that version's hash. */
    private fun beforeModelUpdate(content: BackupContent): Pair<BackupContent, String> {
        val root = plannerJson.parseToJsonElement(content.text).jsonObject
        val old = BackupContent.parse(plannerJson.encodeToString(JsonObject(root +
            ("preferences" to JsonObject(root.getValue("preferences").jsonObject - "autoFillDay")))))
        val hash = BackupContent.fingerprint(plannerJson.parseToJsonElement(old.text).jsonObject)
        assertNotEquals(hash, old.hash); assertEquals(content.hash, old.hash)
        return old to hash
    }
    /** A phone that last synced with the older version and has just been updated. */
    private suspend fun updatedPhone(baseText: String? = null): Phone {
        val (old, oldHash) = beforeModelUpdate(base)
        val file = api.create(account, "My backup", old)
        return Phone(base, plannerJson.encodeToString(DriveLink(account, file.id, file.name, oldHash, 1, file.revision))).apply {
            File(baseFolder, "$oldHash.json").writeText(baseText ?: old.text)
        }
    }
    @Test fun appUpdateAloneDoesNotUploadOrConflict() = runBlocking {
        val phone = updatedPhone()
        assertEquals(BackupSyncPhase.SYNCED, phone.sync())
        assertEquals(1, drive.uploads); assertEquals(base.hash, phone.links.read()!!.baseHash)
    }
    @Test fun uneditedPhoneDownloadsARemoteEditAfterAnAppUpdate() = runBlocking {
        val phone = updatedPhone()
        drive.edit(phone.links.read()!!.fileId, content("Theirs"))
        assertEquals(BackupSyncPhase.SYNCED, phone.sync())
        assertEquals("Theirs", phone.title); assertEquals(1, drive.uploads)
    }
    @Test fun unchangedBackupRewrittenInTheNewFormatDoesNotConflictWithALocalEdit() = runBlocking {
        val phone = updatedPhone(); phone.edit("Mine")
        drive.edit(phone.links.read()!!.fileId, base)
        assertEquals(BackupSyncPhase.SYNCED, phone.sync())
        assertEquals("Mine", remoteTitle)
    }
    @Test fun realEditsOnBothSidesMergeAfterAnAppUpdate() = runBlocking {
        val phone = updatedPhone(); phone.edit("Mine")
        drive.edit(phone.links.read()!!.fileId, content("Theirs"))
        val result = phone.engine.sync()
        // Same field on both sides with no edit times: this device's edit is kept, and both versions are preserved.
        assertEquals(BackupSyncPhase.SYNCED, result.phase); assertEquals(1, result.overlapping)
        assertEquals("Mine", phone.title); assertEquals("Mine", remoteTitle)
        assertTrue(phone.local.preserved.any { it.hash == content("Theirs").hash })
    }
    private fun BackupContent.change(editedAt: Long, transform: (Snapshot) -> Snapshot) =
        BackupContent.parse(plannerJson.encodeToString(backup.copy(data = transform(backup.data), editedAt = editedAt)))
    @Test fun editsToDifferentRecordsOnTwoDevicesMergeWithoutAsking() = runBlocking {
        val first = connected(); val second = Phone(base, first.links.saved!!)
        assertEquals(BackupSyncPhase.SYNCED, first.sync()); assertEquals(BackupSyncPhase.SYNCED, second.sync())
        first.local.content = first.local.content.change(10) { it.copy(semesters = it.semesters.map { s -> s.copy(title = "Renamed on phone") }) }
        second.local.content = second.local.content.change(20) { it.copy(semesters = it.semesters + Semester("s2", "Semester 8", "2027-03-01", "2027-07-31")) }
        assertEquals(BackupSyncPhase.SYNCED, first.sync())
        val merged = second.engine.sync()
        assertEquals(BackupSyncPhase.SYNCED, merged.phase); assertTrue(merged.merged); assertEquals(0, merged.overlapping)
        assertEquals(BackupSyncPhase.SYNCED, first.sync())
        for (device in listOf(first, second)) {
            val semesters = device.local.content.backup.data.semesters.associate { it.id to it.title }
            assertEquals(mapOf("s" to "Renamed on phone", "s2" to "Semester 8"), semesters)
        }
        assertEquals(first.local.content.hash, second.local.content.hash)
        // Settled: another round changes nothing and uploads nothing.
        val uploads = drive.uploads
        assertEquals(BackupSyncPhase.SYNCED, first.sync()); assertEquals(BackupSyncPhase.SYNCED, second.sync())
        assertEquals(uploads, drive.uploads)
    }
    @Test fun deviceSettingsAreNotACrossDeviceChange() = runBlocking {
        val phone = connected(); assertEquals(BackupSyncPhase.SYNCED, phone.sync())
        val uploads = drive.uploads
        phone.local.content = BackupContent.parse(plannerJson.encodeToString(phone.local.content.backup.copy(
            preferences = phone.local.content.backup.preferences.copy(theme = ThemeChoice.PAPER, notifications = true), editedAt = 99)))
        assertEquals(BackupSyncPhase.SYNCED, phone.sync()); assertEquals(uploads, drive.uploads)
    }
    @Test fun damagedOrMismatchedBaseFileFallsBackToAskingAndIsReplaced() = runBlocking {
        for (damaged in listOf("not json", content("Unrelated").text)) {
            drive.files.clear()
            val phone = updatedPhone(damaged)
            drive.edit(phone.links.read()!!.fileId, content("Theirs"))
            val result = phone.engine.sync()
            assertEquals(BackupSyncPhase.CONFLICT, result.phase); assertEquals("Base", phone.title)
            phone.engine.resolve(result.conflict!!, true)
            assertEquals(listOf("${content("Theirs").hash}.json"), phone.baseFolder.list()!!.toList())
        }
    }
    @Test fun syncedContentIsStoredOnceAndDeletedOnDisconnect() = runBlocking {
        val phone = connected()
        phone.sync(); phone.edit("Mine"); phone.sync()
        assertEquals(listOf("${content("Mine").hash}.json"), phone.baseFolder.list()!!.toList())
        phone.engine.disconnect()
        assertEquals(0, phone.baseFolder.list()!!.size); assertNull(phone.links.read())
    }
    @Test fun storedUploadWithALostResponseIsNotAConflictWithItself() = runBlocking {
        for (next in listOf("Two", "Base")) {
            drive.files.clear()
            val phone = connected(); phone.edit("One")
            drive.loseUpdateResponses = true
            expectFailure<IOException> { phone.sync() }
            drive.loseUpdateResponses = false
            assertEquals("One", remoteTitle); assertEquals(base.hash, phone.links.read()!!.baseHash)
            val restarted = Phone(content(next), phone.links.saved!!)
            assertEquals(BackupSyncPhase.SYNCED, restarted.sync())
            assertEquals(next, remoteTitle); assertEquals(next, restarted.title)
            assertTrue(restarted.links.read()!!.pendingHashes.isEmpty()); assertTrue(restarted.local.preserved.isEmpty())
        }
    }
    @Test fun earlierUploadThatArrivesLateIsStillRecognised() = runBlocking {
        val phone = connected()
        drive.fail = { call -> if (call.method == "PATCH") FakeDrive.error(503, "backendError", "Try later") else null }
        for (title in listOf("One", "Two")) { phone.edit(title); expectFailure<IOException> { phone.sync() } }
        drive.fail = null
        drive.edit(phone.links.read()!!.fileId, content("One"))
        phone.edit("Three")
        assertEquals(BackupSyncPhase.SYNCED, phone.sync()); assertEquals("Three", remoteTitle)
    }
    @Test fun uploadThatWasNeverStoredDoesNotHideAnotherDevicesEdit() = runBlocking {
        val phone = connected(); phone.edit("Mine")
        drive.fail = { call -> if (call.method == "PATCH") FakeDrive.error(503, "backendError", "Try later") else null }
        expectFailure<IOException> { phone.sync() }
        drive.fail = null
        drive.edit(phone.links.read()!!.fileId, content("Theirs"))
        assertEquals(BackupSyncPhase.CONFLICT, phone.sync())
        assertEquals("Theirs", remoteTitle); assertEquals("Mine", phone.title)
    }
    @Test fun backupWrittenBeforeNewDefaultFieldsIsNotAFalseConflict() = runBlocking {
        val (old, oldHash) = beforeModelUpdate(base)
        val file = api.create(account, "My backup", old)
        val phone = Phone(base, plannerJson.encodeToString(DriveLink(account, file.id, file.name, oldHash, 1)))
        phone.edit("Edited after the app update")
        assertEquals(BackupSyncPhase.SYNCED, phone.sync())
        assertEquals("Edited after the app update", remoteTitle)
    }
    @Test fun failedUploadKeepsTheEditPendingAndTheNextSyncSendsIt() = runBlocking {
        val phone = connected(); phone.edit("Mine")
        drive.fail = { call -> if (call.method == "PATCH") FakeDrive.error(403, "userRateLimitExceeded", "Slow down") else null }
        expectFailure<IOException> { phone.sync() }
        assertEquals(base.hash, phone.links.read()!!.baseHash); assertEquals("Base", remoteTitle)
        drive.fail = null
        assertEquals(BackupSyncPhase.SYNCED, phone.sync())
        assertEquals("Mine", remoteTitle)
    }
}
