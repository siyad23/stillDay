package dev.stillday.app.data

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.stillday.domain.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class PlannerConverters {
    @TypeConverter fun topicIds(value: String): List<String> = Json.decodeFromString(value)
    @TypeConverter fun topicIds(value: List<String>): String = Json.encodeToString(value)
    @TypeConverter fun cells(value: String): Map<String, String> = Json.decodeFromString(value)
    @TypeConverter fun cells(value: Map<String, String>): String = Json.encodeToString(value)
    @TypeConverter fun choices(value: String): Map<String, List<String>> = Json.decodeFromString(value)
    @TypeConverter fun choices(value: Map<String, List<String>>): String = Json.encodeToString(value)
}

@Dao
abstract class PlannerDao : SnapshotStore {
    @Query("SELECT * FROM semesters ORDER BY start") abstract suspend fun semesters(): List<Semester>
    @Query("SELECT * FROM courses") abstract suspend fun courses(): List<Course>
    @Query("SELECT * FROM schedule_rules") abstract suspend fun rules(): List<ScheduleRule>
    @Query("SELECT * FROM occurrences ORDER BY start") abstract suspend fun occurrences(): List<Occurrence>
    @Query("SELECT * FROM chapters ORDER BY position") abstract suspend fun chapters(): List<Chapter>
    @Query("SELECT * FROM topics ORDER BY position") abstract suspend fun topics(): List<Topic>
    @Query("SELECT * FROM exam_periods") abstract suspend fun periods(): List<ExamPeriod>
    @Query("SELECT * FROM assessments") abstract suspend fun assessments(): List<Assessment>
    @Query("SELECT * FROM assessment_topics") abstract suspend fun coverage(): List<AssessmentTopic>
    @Query("SELECT * FROM assignments") abstract suspend fun assignments(): List<Assignment>
    @Query("SELECT * FROM projects") abstract suspend fun projects(): List<Project>
    @Query("SELECT * FROM milestones ORDER BY position") abstract suspend fun milestones(): List<Milestone>
    @Query("SELECT * FROM todos ORDER BY position") abstract suspend fun todos(): List<Todo>
    @Query("SELECT * FROM experiments") abstract suspend fun experiments(): List<Experiment>
    @Query("SELECT * FROM meal_templates") abstract suspend fun meals(): List<MealTemplate>
    @Query("SELECT * FROM meal_overrides") abstract suspend fun mealOverrides(): List<MealOverride>
    @Query("SELECT * FROM travel ORDER BY departure") abstract suspend fun travel(): List<TravelLeg>
    @Query("SELECT * FROM routines") abstract suspend fun routines(): List<Routine>
    @Query("SELECT * FROM routine_occurrences") abstract suspend fun routineOccurrences(): List<RoutineOccurrence>
    @Query("SELECT * FROM review_events") abstract suspend fun reviews(): List<ReviewEvent>
    @Query("SELECT * FROM study_plans") abstract suspend fun plans(): List<StudyPlanEntry>
    @Query("SELECT * FROM work_slot_assignments ORDER BY start") abstract suspend fun workSlots(): List<WorkSlotAssignment>
    @Query("SELECT * FROM ops_tables ORDER BY spreadsheetId, position") abstract suspend fun opsTables(): List<OpsTable>
    @Query("SELECT * FROM ops_rows ORDER BY tableId, position") abstract suspend fun opsRows(): List<OpsRow>

    @Upsert abstract suspend fun semesters(rows: List<Semester>)
    @Upsert abstract suspend fun courses(rows: List<Course>)
    @Upsert abstract suspend fun rules(rows: List<ScheduleRule>)
    @Upsert abstract suspend fun occurrences(rows: List<Occurrence>)
    @Upsert abstract suspend fun chapters(rows: List<Chapter>)
    @Upsert abstract suspend fun topics(rows: List<Topic>)
    @Upsert abstract suspend fun periods(rows: List<ExamPeriod>)
    @Upsert abstract suspend fun assessments(rows: List<Assessment>)
    @Upsert abstract suspend fun coverage(rows: List<AssessmentTopic>)
    @Upsert abstract suspend fun assignments(rows: List<Assignment>)
    @Upsert abstract suspend fun projects(rows: List<Project>)
    @Upsert abstract suspend fun milestones(rows: List<Milestone>)
    @Upsert abstract suspend fun todos(rows: List<Todo>)
    @Upsert abstract suspend fun experiments(rows: List<Experiment>)
    @Upsert abstract suspend fun meals(rows: List<MealTemplate>)
    @Upsert abstract suspend fun mealOverrides(rows: List<MealOverride>)
    @Upsert abstract suspend fun travel(rows: List<TravelLeg>)
    @Upsert abstract suspend fun routines(rows: List<Routine>)
    @Upsert abstract suspend fun routineOccurrences(rows: List<RoutineOccurrence>)
    @Upsert abstract suspend fun reviews(rows: List<ReviewEvent>)
    @Upsert abstract suspend fun plans(rows: List<StudyPlanEntry>)
    @Upsert abstract suspend fun workSlots(rows: List<WorkSlotAssignment>)
    @Upsert abstract suspend fun opsTables(rows: List<OpsTable>)
    @Upsert abstract suspend fun opsRows(rows: List<OpsRow>)

    @Query("DELETE FROM semesters") abstract suspend fun clearSemesters()
    @Query("DELETE FROM courses") abstract suspend fun clearCourses()
    @Query("DELETE FROM schedule_rules") abstract suspend fun clearRules()
    @Query("DELETE FROM occurrences") abstract suspend fun clearOccurrences()
    @Query("DELETE FROM chapters") abstract suspend fun clearChapters()
    @Query("DELETE FROM topics") abstract suspend fun clearTopics()
    @Query("DELETE FROM exam_periods") abstract suspend fun clearPeriods()
    @Query("DELETE FROM assessments") abstract suspend fun clearAssessments()
    @Query("DELETE FROM assessment_topics") abstract suspend fun clearCoverage()
    @Query("DELETE FROM assignments") abstract suspend fun clearAssignments()
    @Query("DELETE FROM projects") abstract suspend fun clearProjects()
    @Query("DELETE FROM milestones") abstract suspend fun clearMilestones()
    @Query("DELETE FROM todos") abstract suspend fun clearTodos()
    @Query("DELETE FROM experiments") abstract suspend fun clearExperiments()
    @Query("DELETE FROM meal_templates") abstract suspend fun clearMeals()
    @Query("DELETE FROM meal_overrides") abstract suspend fun clearMealOverrides()
    @Query("DELETE FROM travel") abstract suspend fun clearTravel()
    @Query("DELETE FROM routines") abstract suspend fun clearRoutines()
    @Query("DELETE FROM routine_occurrences") abstract suspend fun clearRoutineOccurrences()
    @Query("DELETE FROM review_events") abstract suspend fun clearReviews()
    @Query("DELETE FROM study_plans") abstract suspend fun clearPlans()
    @Query("DELETE FROM work_slot_assignments") abstract suspend fun clearWorkSlots()
    @Query("DELETE FROM ops_tables") abstract suspend fun clearOpsTables()
    @Query("DELETE FROM ops_rows") abstract suspend fun clearOpsRows()

    @Transaction override suspend fun load(): Snapshot = Snapshot(semesters(), courses(), rules(), occurrences(), chapters(), topics(),
        periods(), assessments(), coverage(), assignments(), projects(), milestones(), todos(), experiments(), meals(),
        mealOverrides(), travel(), routines(), routineOccurrences(), reviews(), plans(), workSlots(), opsTables(), opsRows())

    @Transaction override suspend fun replace(s: Snapshot) {
        clearOpsRows(); clearOpsTables(); clearWorkSlots(); clearPlans(); clearReviews(); clearRoutineOccurrences(); clearRoutines(); clearTravel(); clearMealOverrides(); clearMeals()
        clearExperiments(); clearTodos(); clearMilestones(); clearProjects(); clearAssignments(); clearCoverage(); clearAssessments()
        clearPeriods(); clearTopics(); clearChapters(); clearOccurrences(); clearRules(); clearCourses(); clearSemesters()
        semesters(s.semesters); courses(s.courses); rules(s.rules); occurrences(s.occurrences); chapters(s.chapters); topics(s.topics)
        periods(s.periods); assessments(s.assessments); coverage(s.coverage); assignments(s.assignments); projects(s.projects)
        milestones(s.milestones); todos(s.todos); experiments(s.experiments); meals(s.meals); mealOverrides(s.mealOverrides)
        travel(s.travel); routines(s.routines); routineOccurrences(s.routineOccurrences); reviews(s.reviews); plans(s.plans); workSlots(s.workSlots)
        opsTables(s.opsTables); opsRows(s.opsRows)
    }

    /**
     * Rewrites only the tables that differ. [previous] must match the stored records; use [replace] when that is unknown.
     * Each changed table is cleared first because a row-by-row upsert can break unique indices when rows swap values.
     */
    @Transaction override suspend fun update(previous: Snapshot, next: Snapshot) {
        if (previous.semesters != next.semesters) { clearSemesters(); semesters(next.semesters) }
        if (previous.courses != next.courses) { clearCourses(); courses(next.courses) }
        if (previous.rules != next.rules) { clearRules(); rules(next.rules) }
        if (previous.occurrences != next.occurrences) { clearOccurrences(); occurrences(next.occurrences) }
        if (previous.chapters != next.chapters) { clearChapters(); chapters(next.chapters) }
        if (previous.topics != next.topics) { clearTopics(); topics(next.topics) }
        if (previous.periods != next.periods) { clearPeriods(); periods(next.periods) }
        if (previous.assessments != next.assessments) { clearAssessments(); assessments(next.assessments) }
        if (previous.coverage != next.coverage) { clearCoverage(); coverage(next.coverage) }
        if (previous.assignments != next.assignments) { clearAssignments(); assignments(next.assignments) }
        if (previous.projects != next.projects) { clearProjects(); projects(next.projects) }
        if (previous.milestones != next.milestones) { clearMilestones(); milestones(next.milestones) }
        if (previous.todos != next.todos) { clearTodos(); todos(next.todos) }
        if (previous.experiments != next.experiments) { clearExperiments(); experiments(next.experiments) }
        if (previous.meals != next.meals) { clearMeals(); meals(next.meals) }
        if (previous.mealOverrides != next.mealOverrides) { clearMealOverrides(); mealOverrides(next.mealOverrides) }
        if (previous.travel != next.travel) { clearTravel(); travel(next.travel) }
        if (previous.routines != next.routines) { clearRoutines(); routines(next.routines) }
        if (previous.routineOccurrences != next.routineOccurrences) { clearRoutineOccurrences(); routineOccurrences(next.routineOccurrences) }
        if (previous.reviews != next.reviews) { clearReviews(); reviews(next.reviews) }
        if (previous.plans != next.plans) { clearPlans(); plans(next.plans) }
        if (previous.workSlots != next.workSlots) { clearWorkSlots(); workSlots(next.workSlots) }
        if (previous.opsTables != next.opsTables) { clearOpsTables(); opsTables(next.opsTables) }
        if (previous.opsRows != next.opsRows) { clearOpsRows(); opsRows(next.opsRows) }
    }
}

@Database(entities = [Semester::class, Course::class, ScheduleRule::class, Occurrence::class, Chapter::class, Topic::class,
    ExamPeriod::class, Assessment::class, AssessmentTopic::class, Assignment::class, Project::class, Milestone::class,
    Todo::class, Experiment::class, MealTemplate::class, MealOverride::class, TravelLeg::class, Routine::class,
    RoutineOccurrence::class, ReviewEvent::class, StudyPlanEntry::class, WorkSlotAssignment::class, OpsTable::class, OpsRow::class],
    version = 11, exportSchema = true)
@TypeConverters(PlannerConverters::class)
abstract class PlannerDatabase : RoomDatabase() {
    abstract fun planner(): PlannerDao
    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE topics ADD COLUMN kind TEXT NOT NULL DEFAULT 'TOPIC'")
                db.execSQL("ALTER TABLE topics ADD COLUMN practiceStatus TEXT NOT NULL DEFAULT 'NOT_STARTED'")
            }
        }
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE courses ADD COLUMN labType TEXT NOT NULL DEFAULT 'EXPERIMENT'")
                db.execSQL("ALTER TABLE projects ADD COLUMN courseId TEXT DEFAULT NULL")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_projects_courseId ON projects(courseId)")
            }
        }
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE experiments ADD COLUMN preworkDueAt TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE experiments ADD COLUMN reportDueAt TEXT DEFAULT NULL")
            }
        }
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE routines ADD COLUMN durationMinutes INTEGER NOT NULL DEFAULT 30")
                db.execSQL("ALTER TABLE routines ADD COLUMN endTime TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE routine_occurrences ADD COLUMN durationMinutes INTEGER NOT NULL DEFAULT 30")
                db.execSQL("ALTER TABLE meal_overrides ADD COLUMN time TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE assessments ADD COLUMN durationMinutes INTEGER NOT NULL DEFAULT 60")
            }
        }
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE meal_templates ADD COLUMN defaultPlan TEXT NOT NULL DEFAULT 'FOLLOW_DEFAULT'")
            }
        }
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE schedule_rules ADD COLUMN location TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE schedule_rules SET location = COALESCE((SELECT location FROM courses WHERE courses.id = schedule_rules.courseId), '')")
                db.execSQL("ALTER TABLE exam_periods ADD COLUMN focusOverride TEXT NOT NULL DEFAULT 'AUTO'")
            }
        }
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE review_events ADD COLUMN workSlotId TEXT DEFAULT NULL")
                db.execSQL("CREATE TABLE IF NOT EXISTS work_slot_assignments (id TEXT NOT NULL, date TEXT NOT NULL, start TEXT NOT NULL, end TEXT NOT NULL, mode TEXT NOT NULL, topicIds TEXT NOT NULL DEFAULT '[]', todoId TEXT DEFAULT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_work_slot_assignments_date ON work_slot_assignments(date)")
            }
        }
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE experiments ADD COLUMN courseId TEXT DEFAULT NULL")
                db.execSQL("UPDATE experiments SET courseId = (SELECT courseId FROM occurrences WHERE occurrences.id = experiments.occurrenceId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_experiments_courseId ON experiments(courseId)")
            }
        }
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE assessments ADD COLUMN obtainedMarks REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE assessments ADD COLUMN maximumMarks REAL DEFAULT NULL")
            }
        }
        /** Ops: tabs and rows of linked Google spreadsheets. */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `ops_tables` (`id` TEXT NOT NULL, `spreadsheetId` TEXT NOT NULL, `sheetId` INTEGER NOT NULL, `spreadsheetTitle` TEXT NOT NULL, `title` TEXT NOT NULL, `headers` TEXT NOT NULL, `choices` TEXT NOT NULL, `readOnly` TEXT NOT NULL, `position` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `ops_rows` (`id` TEXT NOT NULL, `tableId` TEXT NOT NULL, `cells` TEXT NOT NULL, `position` INTEGER NOT NULL, `unsynced` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_ops_rows_tableId` ON `ops_rows` (`tableId`)")
            }
        }
        fun create(context: Context) = Room.databaseBuilder(context, PlannerDatabase::class.java, "stillday.db")
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11).build()
    }
}
