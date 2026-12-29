package dev.stillday.app.desktop

import dev.stillday.domain.Semester
import dev.stillday.domain.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate

class DesktopStorageTest {
    @get:Rule val folder = TemporaryFolder()

    private val semester = Semester(id = "s1", title = "Semester 7", start = "2026-08-01", end = "2026-12-20")

    @Test fun snapshotRoundTripsThroughTheJsonFile() = runBlocking {
        val file = File(folder.root, "planner.json")
        val store = JsonSnapshotStore(file)
        assertEquals(Snapshot(), store.load())
        val data = Snapshot(semesters = listOf(semester))
        store.replace(data)
        assertEquals(data, JsonSnapshotStore(file).load())
        val next = data.copy(semesters = listOf(semester.copy(title = "Semester 8")))
        store.update(data, next)
        assertEquals(next, JsonSnapshotStore(file).load())
        assertFalse("no temporary file is left behind", File(file.path + ".new").exists())
    }

    @Test fun anInterruptedWriteLeavesThePreviousCompleteCopy() = runBlocking {
        val file = File(folder.root, "planner.json")
        val data = Snapshot(semesters = listOf(semester))
        JsonSnapshotStore(file).replace(data)
        // A crash after starting the temporary file but before the rename leaves a partial ".new" file.
        File(file.path + ".new").writeText("{\"semesters\": [ {\"id\": \"broken")
        val reopened = JsonSnapshotStore(file)
        assertEquals(data, reopened.load())
        val next = Snapshot()
        reopened.replace(next)
        assertEquals(next, JsonSnapshotStore(file).load())
        assertFalse(File(file.path + ".new").exists())
    }

    @Test fun aLegacyBackupFileFromAnUnfinishedWriteIsRecovered() = runBlocking {
        val file = File(folder.root, "planner.json")
        val data = Snapshot(semesters = listOf(semester))
        JsonSnapshotStore(file).replace(data)
        // AtomicFile-style: the last complete copy kept as ".bak" while the main file was being rewritten.
        file.renameTo(File(file.path + ".bak"))
        file.writeText("{ truncated")
        assertEquals(data, JsonSnapshotStore(file).load())
    }

    @Test fun repositoryKeepsRecordsAndSettingsAcrossRestarts() = runBlocking {
        val storage = DesktopStorage(File(folder.root, "Stillday"))
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val first = storage.repository(scope = scope)
        first.initialize()
        first.setup("Semester 7", LocalDate.of(2026, 8, 1), LocalDate.of(2026, 12, 20))
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancelAndJoin()
        val second = DesktopStorage(storage.root).repository()
        second.initialize()
        assertTrue(second.state.value.preferences.onboardingComplete)
        assertEquals(listOf("Semester 7"), second.state.value.data.semesters.map { it.title })
        assertTrue(storage.snapshot.isFile && storage.settings.isFile)
        assertFalse("the import journal only exists while an import runs", storage.importJournal.exists())
    }

    @Test fun dataFolderFollowsAppDataWithOverrides() {
        assertEquals(File("C:/Users/a/AppData/Roaming", "Stillday"), DesktopPaths.defaultRoot(mapOf("APPDATA" to "C:/Users/a/AppData/Roaming"), "/home/a"))
        assertEquals(File("/home/a", ".stillday"), DesktopPaths.defaultRoot(emptyMap(), "/home/a"))
        assertEquals(File("D:/test"), DesktopPaths.defaultRoot(mapOf("APPDATA" to "C:/x", "STILLDAY_DATA_DIR" to "D:/test"), "/home/a"))
    }
}
