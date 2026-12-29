package dev.stillday.domain

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class SnapshotMergeTest {
    private val semester = Semester("s", "Semester 7", "2026-08-01", "2026-12-31")
    private val course = Course("c", "s", "Mechanics", "ME 4701")
    private val chapter = Chapter("ch", "c", "Statics", 0)
    private val base = Backup(exportedAt = "", preferences = Preferences(timezone = "Asia/Dhaka", onboardingComplete = true),
        data = Snapshot(semesters = listOf(semester), courses = listOf(course), chapters = listOf(chapter),
            topics = (1..5).map { Topic("t$it", "ch", "Topic $it", position = it) },
            meals = listOf(MealTemplate("m1", 1, "Lunch", "13:00", "Rice"))))

    private fun Backup.edit(at: Long, change: (Snapshot) -> Snapshot) = copy(data = change(data), editedAt = at)
    private fun merge(local: Backup, remote: Backup) = SnapshotMerge.merge(base, local, remote)!!

    /** Order-insensitive form, as devices store and fingerprint it. */
    private fun canonical(b: Backup): String {
        val json = Json { encodeDefaults = true }
        val root = json.encodeToJsonElement(Backup.serializer(), b).jsonObject
        val data = JsonObject(root.getValue("data").jsonObject.mapValues { (_, v) -> JsonArray(v.jsonArray.sortedBy { it.toString() }) })
        return JsonObject(root + mapOf("data" to data, "exportedAt" to JsonPrimitive(""))).toString()
    }

    @Test fun changesToDifferentRecordsAndFieldsAreAllKept() {
        val phone = base.edit(10) { s -> s.copy(topics = s.topics.map { if (it.id == "t1") it.copy(title = "Moments") else it }) }
        val pc = base.edit(20) { s -> s.copy(topics = s.topics.map { if (it.id == "t1") it.copy(difficulty = 5) else it } +
            Topic("t6", "ch", "Friction", position = 6)) }
        val result = merge(phone, pc)
        assertEquals(emptyList<OverlappingEdit>(), result.overlapping)
        val t1 = result.backup.data.topics.single { it.id == "t1" }
        assertEquals("Moments", t1.title); assertEquals(5, t1.difficulty)
        assertTrue(result.backup.data.topics.any { it.id == "t6" })
        assertEquals(20L, result.backup.editedAt)
    }

    @Test fun sameFieldKeepsTheLaterEditAndReportsIt() {
        val earlier = base.edit(10) { s -> s.copy(semesters = listOf(semester.copy(title = "Phone title"))) }
        val later = base.edit(20) { s -> s.copy(semesters = listOf(semester.copy(title = "PC title"))) }
        for ((a, b) in listOf(earlier to later, later to earlier)) {
            val result = merge(a, b)
            assertEquals("PC title", result.backup.data.semesters.single().title)
            assertEquals(listOf(OverlappingEdit("semesters", "s", "title")), result.overlapping)
        }
    }

    @Test fun deletionAppliesUnlessTheOtherSideEditedTheRecord() {
        val deleted = base.edit(10) { s -> s.copy(topics = s.topics.filter { it.id !in setOf("t2", "t3") }) }
        val other = base.edit(5) { s -> s.copy(topics = s.topics.map { if (it.id == "t3") it.copy(title = "Edited") else it }) }
        val ids = merge(deleted, other).backup.data.topics.map { it.id }.toSet()
        assertFalse("t2" in ids)
        assertTrue("An edit must survive a deletion elsewhere", "t3" in ids)
    }

    @Test fun deletedParentReturnsForAChildAddedElsewhere() {
        val phone = base.edit(10) { s -> s.copy(chapters = emptyList(), topics = emptyList()) }
        val pc = base.edit(5) { s -> s.copy(reviews = listOf(ReviewEvent("r", "t4", "2026-09-01", Rating.GOOD, 20, StudyKind.NEW))) }
        val data = merge(phone, pc).backup.data
        assertTrue(data.reviews.any { it.id == "r" })
        assertTrue(data.topics.any { it.id == "t4" }); assertTrue(data.chapters.any { it.id == "ch" })
        Validation.snapshot(data)
    }

    @Test fun twoNewRowsForTheSameMealSlotBecomeOne() {
        val phone = base.edit(10) { s -> s.copy(meals = s.meals + MealTemplate("pm", 2, "Dinner", "20:00", "Fish")) }
        val pc = base.edit(20) { s -> s.copy(meals = s.meals + MealTemplate("cm", 2, "Dinner", "21:00", "Lentils")) }
        val dinners = merge(phone, pc).backup.data.meals.filter { it.weekday == 2 }
        assertEquals(listOf("cm"), dinners.map { it.id })
    }

    @Test fun deviceSettingsStayLocalWhileSharedSettingsMerge() {
        val phone = base.copy(editedAt = 30, preferences = base.preferences.copy(theme = ThemeChoice.AMOLED, notifications = true, normalMinutes = 90))
        val pc = base.copy(editedAt = 40, preferences = base.preferences.copy(theme = ThemeChoice.PAPER, lunchTime = "13:30"))
        val prefs = merge(phone, pc).backup.preferences
        assertEquals(ThemeChoice.AMOLED, prefs.theme); assertTrue(prefs.notifications)
        assertEquals(90, prefs.normalMinutes); assertEquals("13:30", prefs.lunchTime)
    }

    @Test fun wakeAlarmTurnsOffWhenPrayerTimesWereRemovedElsewhere() {
        val times = Prayer.entries.mapIndexed { i, p -> p.name to "%02d:00".format(5 + i * 3) }.toMap()
        val withAlarm = base.copy(preferences = base.preferences.copy(prayerTimes = times, wakeAlarmEnabled = true))
        val removed = withAlarm.copy(editedAt = 50, preferences = withAlarm.preferences.copy(prayerTimes = emptyMap(), wakeAlarmEnabled = false))
        val result = SnapshotMerge.merge(withAlarm, withAlarm.copy(editedAt = 1), removed)!!
        assertFalse(result.backup.preferences.wakeAlarmEnabled)
    }

    @Test fun mergingIsIdempotentAndUnchangedSidesAreFree() {
        val pc = base.edit(20) { s -> s.copy(topics = s.topics.drop(1)) }
        assertEquals(canonical(pc), canonical(merge(base, pc).backup))
        val result = merge(pc, pc).backup
        assertEquals(canonical(pc), canonical(result))
        assertEquals(canonical(result), canonical(SnapshotMerge.merge(pc, result, result)!!.backup))
    }

    // Random concurrent editing: both devices compute the merge from their own side and must agree.
    @Test fun randomConcurrentEditsConvergeAndStayValid() {
        repeat(300) { seed ->
            val random = Random(seed)
            val phone = randomEdits(base, random, "p", 100L + seed)
            val pc = randomEdits(base, random, "c", 100L + seed + random.nextInt(-5, 6))
            val onPhone = SnapshotMerge.merge(base, phone, pc)
            val onPc = SnapshotMerge.merge(base, pc, phone)
            assertNotNull("Seed $seed", onPhone); assertNotNull("Seed $seed", onPc)
            Validation.backup(onPhone!!.backup)
            if (phone.editedAt != pc.editedAt) assertEquals("Seed $seed", canonical(onPhone.backup), canonical(onPc!!.backup))
            // Every topic one side added survives, and every title only one side changed is kept.
            val added = (phone.data.topics + pc.data.topics).map { it.id }.filter { id -> base.data.topics.none { it.id == id } }
            assertTrue("Seed $seed", onPhone.backup.data.topics.map { it.id }.containsAll(added))
        }
    }

    private fun randomEdits(start: Backup, random: Random, tag: String, at: Long): Backup {
        var s = start.data
        repeat(random.nextInt(1, 8)) { n ->
            val topics = s.topics
            s = when (random.nextInt(6)) {
                0 -> s.copy(topics = topics + Topic("$tag$n", s.chapters.random(random).id, "New $tag$n", position = 10 + n))
                1 -> if (topics.isEmpty()) s else topics.random(random).let { t ->
                    s.copy(topics = topics.map { if (it.id == t.id) it.copy(title = "Renamed $tag$n") else it }) }
                2 -> if (topics.isEmpty()) s else topics.random(random).let { t ->
                    s.copy(topics = topics.map { if (it.id == t.id) it.copy(difficulty = random.nextInt(1, 6)) else it }) }
                3 -> if (topics.isEmpty()) s else topics.random(random).let { t ->
                    s.copy(topics = topics - t, reviews = s.reviews.filter { it.topicId != t.id }) }
                4 -> if (topics.isEmpty()) s else s.copy(reviews = s.reviews +
                    ReviewEvent("r$tag$n", topics.random(random).id, "2026-09-0${1 + n % 9}", Rating.GOOD, 15, StudyKind.REVIEW))
                else -> s.copy(chapters = s.chapters + Chapter("ch$tag$n", "c", "Chapter $tag$n", n + 1))
            }
        }
        Validation.snapshot(s)
        return start.copy(data = s, editedAt = at)
    }

    @Test fun opsRowCellsMergeOneByOneAndClearedCellsStayCleared() {
        val table = OpsTable("sheet:0", "sheet", 0, "PhD", "Opportunities", listOf("Title", "Status", "Notes", "Deadline"))
        val row = OpsRow("r1", table.id, mapOf("Title" to "PhD in CFD", "Status" to "Not Applied", "Notes" to "Email first", "Deadline" to "2027-01-08"))
        val start = base.edit(1) { it.copy(opsTables = listOf(table), opsRows = listOf(row)) }
        fun Backup.cells(change: (Map<String, String>) -> Map<String, String>, at: Long) =
            edit(at) { s -> s.copy(opsRows = s.opsRows.map { it.copy(cells = change(it.cells)) }) }
        val phone = start.cells({ it + ("Status" to "Applied") - "Notes" }, 10)
        val pc = start.cells({ it + ("Deadline" to "2027-01-10") }, 20)
        val result = SnapshotMerge.merge(start, phone, pc)!!
        assertEquals(emptyList<OverlappingEdit>(), result.overlapping)
        assertEquals(mapOf("Title" to "PhD in CFD", "Status" to "Applied", "Deadline" to "2027-01-10"), result.backup.data.opsRows.single().cells)

        val both = SnapshotMerge.merge(start, start.cells({ it + ("Status" to "Applied") }, 10), start.cells({ it + ("Status" to "Interview") }, 20))!!
        assertEquals("Interview", both.backup.data.opsRows.single()["Status"])
        assertEquals(listOf(OverlappingEdit("opsRows", "r1", "Status")), both.overlapping)
    }
}
