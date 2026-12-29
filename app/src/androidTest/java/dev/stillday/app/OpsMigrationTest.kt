package dev.stillday.app

import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.stillday.app.data.*
import dev.stillday.domain.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OpsMigrationTest {
    @Test fun schemaTenAddsEmptyOpsTablesKeepsRecordsThenPersistsSheetRows() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val name = "ops-migration-${newId()}.db"
        val schema = JSONObject(instrumentation.context.assets.open("dev.stillday.app.data.PlannerDatabase/10.json").bufferedReader().use { it.readText() }).getJSONObject("database")
        val helper = FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
            .callback(object : SupportSQLiteOpenHelper.Callback(10) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    val entities = schema.getJSONArray("entities")
                    for (i in 0 until entities.length()) {
                        val entity = entities.getJSONObject(i); val table = entity.getString("tableName")
                        db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                        val indices = entity.optJSONArray("indices") ?: org.json.JSONArray()
                        for (j in 0 until indices.length()) db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                    }
                    val setup = schema.getJSONArray("setupQueries")
                    for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unexpected fixture upgrade")
            }).build())
        fun insert(table: String, json: JSONObject) {
            val keys = json.keys().asSequence().toList()
            val values = keys.map { key -> when (val value = json.get(key)) {
                JSONObject.NULL -> null
                is Boolean -> if (value) 1 else 0
                else -> value
            } }.toTypedArray()
            helper.writableDatabase.execSQL("INSERT INTO $table (${keys.joinToString()}) VALUES (${keys.joinToString { "?" }})", values)
        }
        try {
            val semester = Semester("s", "Semester 7", "2026-10-01", "2027-03-01")
            val course = Course("c", "s", "Existing math")
            insert("semesters", JSONObject(plannerJson.encodeToString(semester)))
            insert("courses", JSONObject(plannerJson.encodeToString(course)))
            helper.close()
            val database = Room.databaseBuilder(context, PlannerDatabase::class.java, name).addMigrations(PlannerDatabase.MIGRATION_10_11).build()
            try {
                val original = database.planner().load()
                assertEquals(listOf(semester), original.semesters)
                assertEquals(listOf(course), original.courses)
                assertTrue(original.opsTables.isEmpty()); assertTrue(original.opsRows.isEmpty())
                val table = OpsTable(OpsTable.id("sheet-1", 0), "sheet-1", 0, "Operations", "Tasks", listOf("Stillday ID", "Task", "Status", "Due"),
                    choices = mapOf("Status" to listOf("Open", "Done")), readOnly = listOf("Due"), position = 0)
                val rows = listOf(OpsRow("row-1", table.id, mapOf("Task" to "Order parts", "Status" to "Open"), position = 0),
                    OpsRow("row-2", table.id, mapOf("Task" to "Call supplier, \"urgent\""), position = 1, unsynced = true))
                val edited = original.copy(opsTables = listOf(table), opsRows = rows)
                database.planner().replace(edited)
                val loaded = database.planner().load()
                assertEquals(listOf(table), loaded.opsTables)
                assertEquals(rows, loaded.opsRows)
                assertEquals(edited, loaded)
            } finally { database.close() }
        } finally { helper.close(); context.deleteDatabase(name) }
    }
}
