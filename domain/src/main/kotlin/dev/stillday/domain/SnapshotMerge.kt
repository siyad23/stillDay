package dev.stillday.domain

import kotlinx.serialization.json.*

/** A field both devices changed to different values since their last common copy. The later edit was kept. */
data class OverlappingEdit(val table: String, val id: String, val field: String)
data class MergeResult(val backup: Backup, val overlapping: List<OverlappingEdit>)

/**
 * Three-way, record-level merge of two copies that share [base]. Works on the serialized form, so fields added in
 * later versions merge without changes here.
 *
 * - A record changed on one side takes that change; changed on both, it merges field by field.
 * - When both sides changed the same field, the side edited later wins and the field is reported as overlapping.
 * - Additions on either side are kept. A deletion applies unless the other side edited the record (edits win).
 * - Records whose parent was deleted get the parent back, and unique keys (meal slots) are made unique again.
 *
 * Returns null when the result still fails validation; callers then ask the user to choose a copy.
 */
object SnapshotMerge {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Kept from this device: they describe the phone or PC rather than the planner. */
    val deviceLocalPreferences = setOf("theme", "notifications", "notificationRules", "wakeAlarmEnabled", "highAlarmVolume", "reminderSetupDone")

    private val compositeKeys = mapOf("coverage" to listOf("assessmentId", "topicId"))
    private val uniqueKeys = mapOf("meals" to listOf("weekday", "slot"), "mealOverrides" to listOf("date", "slot"))

    private class Relation(val child: String, val field: String, val parent: String, val applies: (JsonObject) -> Boolean = { true })
    private val relations = listOf(
        Relation("courses", "semesterId", "semesters"),
        Relation("rules", "courseId", "courses"),
        Relation("occurrences", "courseId", "courses"), Relation("occurrences", "ruleId", "rules"),
        Relation("chapters", "courseId", "courses"),
        Relation("topics", "chapterId", "chapters"),
        Relation("periods", "semesterId", "semesters"),
        Relation("assessments", "courseId", "courses"), Relation("assessments", "periodId", "periods"),
        Relation("coverage", "assessmentId", "assessments"), Relation("coverage", "topicId", "topics"),
        Relation("assignments", "courseId", "courses"),
        Relation("projects", "courseId", "courses"),
        Relation("milestones", "ownerId", "projects") { it.bool("project") },
        Relation("milestones", "ownerId", "assignments") { !it.bool("project") },
        Relation("todos", "milestoneId", "milestones"),
        Relation("experiments", "occurrenceId", "occurrences"), Relation("experiments", "courseId", "courses"),
        Relation("routineOccurrences", "routineId", "routines"),
        Relation("reviews", "topicId", "topics"),
        Relation("plans", "topicId", "topics"),
        Relation("workSlots", "topicIds", "topics"), Relation("workSlots", "todoId", "todos"),
        Relation("opsRows", "tableId", "opsTables"))

    /** Object fields merged key by key, so two devices editing different cells of one sheet row both keep their edit. */
    private val nestedFields = mapOf("opsRows" to setOf("cells"))

    fun merge(base: Backup, local: Backup, remote: Backup, localEditedAt: Long? = local.editedAt,
        remoteEditedAt: Long? = remote.editedAt): MergeResult? {
        // Ties go to this device, so two devices merging the same copies agree once either result is synced.
        val localWins = (localEditedAt ?: 0) >= (remoteEditedAt ?: 0)
        val overlapping = mutableListOf<OverlappingEdit>()
        val b = encode(base); val l = encode(local); val r = encode(remote)

        val tables = (l.data().keys + r.data().keys).distinct()
        val merged = tables.associateWith { table ->
            mergeTable(table, b.data().table(table), l.data().table(table), r.data().table(table), localWins, overlapping)
        }.toMutableMap()

        val sources = listOf(l, r, b).map { it.data() }
        restoreParents(merged, sources)
        enforceUnique(merged, if (localWins) l.data() else r.data())

        val preferences = mergeObject("preferences", "", b.obj("preferences"), l.obj("preferences"), r.obj("preferences"),
            localWins, overlapping, keepLocal = deviceLocalPreferences)
        val result = JsonObject(l + mapOf(
            "preferences" to preferences,
            "data" to JsonObject(merged.mapValues { (_, rows) -> JsonArray(rows.values.toList()) }),
            "editedAt" to JsonPrimitive(maxOf(localEditedAt ?: 0, remoteEditedAt ?: 0))))
        val backup = runCatching {
            val decoded = json.decodeFromJsonElement(Backup.serializer(), result)
            decoded.copy(preferences = consistent(decoded.preferences)).also(Validation::backup)
        }.getOrNull() ?: return null
        return MergeResult(backup, overlapping)
    }

    /** Applies this device's own settings to incoming preferences, as a sync that replaces local records does. */
    fun keepDeviceSettings(incoming: Preferences, current: Preferences): Preferences = consistent(incoming.copy(theme = current.theme,
        notifications = current.notifications, notificationRules = current.notificationRules, wakeAlarmEnabled = current.wakeAlarmEnabled,
        highAlarmVolume = current.highAlarmVolume, reminderSetupDone = current.reminderSetupDone))

    /** The wake alarm needs prayer times; another device may have removed them. */
    private fun consistent(p: Preferences) = if (p.wakeAlarmEnabled && p.prayerTimes.isEmpty()) p.copy(wakeAlarmEnabled = false) else p

    private fun encode(backup: Backup) = json.encodeToJsonElement(Backup.serializer(), backup).jsonObject
    private fun JsonObject.obj(key: String) = this[key] as? JsonObject ?: JsonObject(emptyMap())
    private fun JsonObject.data() = obj("data")
    private fun JsonObject.table(name: String) = (this[name] as? JsonArray).orEmpty().map { it.jsonObject }
    private fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull == true

    private fun key(table: String, row: JsonObject): String =
        compositeKeys[table]?.joinToString("\u0000") { row[it].toString() } ?: row["id"].toString()

    private fun mergeTable(table: String, base: List<JsonObject>, local: List<JsonObject>, remote: List<JsonObject>,
        localWins: Boolean, overlapping: MutableList<OverlappingEdit>): LinkedHashMap<String, JsonObject> {
        val b = base.associateBy { key(table, it) }; val l = local.associateBy { key(table, it) }; val r = remote.associateBy { key(table, it) }
        // Local order first, then rows only the other side has, so a merge that adds nothing keeps local order.
        val keys = (l.keys + r.keys.filter { it !in l }).toList()
        val out = LinkedHashMap<String, JsonObject>()
        for (k in keys) {
            val was = b[k]; val mine = l[k]; val theirs = r[k]
            val row = when {
                mine == null && theirs == null -> null
                was == null -> when {
                    mine == null -> theirs
                    theirs == null || mine == theirs -> mine
                    else -> mergeObject(table, k, JsonObject(emptyMap()), mine, theirs, localWins, overlapping)
                }
                // Deleted here: stays deleted unless the other side edited it.
                mine == null -> theirs?.takeIf { it != was }
                theirs == null -> mine.takeIf { it != was }
                else -> mergeObject(table, k, was, mine, theirs, localWins, overlapping)
            }
            if (row != null) out[k] = row
        }
        return out
    }

    private fun mergeObject(table: String, id: String, base: JsonObject, local: JsonObject, remote: JsonObject, localWins: Boolean,
        overlapping: MutableList<OverlappingEdit>, keepLocal: Set<String> = emptySet()): JsonObject {
        val fields = (local.keys + remote.keys.filter { it !in local }).toList()
        return JsonObject(fields.associateWith { field ->
            val was = base[field]; val mine = local[field]; val theirs = remote[field]
            when {
                field in keepLocal -> mine ?: theirs!!
                mine == theirs -> mine!!
                mine == null -> theirs!!
                theirs == null -> mine
                mine == was -> theirs
                theirs == was -> mine
                field in nestedFields[table].orEmpty() && mine is JsonObject && theirs is JsonObject ->
                    mergeEntries(table, id, was as? JsonObject ?: JsonObject(emptyMap()), mine, theirs, localWins, overlapping)
                else -> {
                    overlapping += OverlappingEdit(table, id.trim('"'), field)
                    if (localWins) mine else theirs
                }
            }
        })
    }

    /**
     * Key-by-key merge where a missing key is a value too: a cell cleared on one side stays cleared unless the other side
     * changed it. Overlaps are reported with the key as the field.
     */
    private fun mergeEntries(table: String, id: String, base: JsonObject, local: JsonObject, remote: JsonObject, localWins: Boolean,
        overlapping: MutableList<OverlappingEdit>): JsonObject {
        val keys = (local.keys + remote.keys.filter { it !in local } + base.keys.filter { it !in local && it !in remote }).toList()
        val out = LinkedHashMap<String, JsonElement>()
        for (k in keys) {
            val was = base[k]; val mine = local[k]; val theirs = remote[k]
            val value = when {
                mine == theirs -> mine
                mine == was -> theirs
                theirs == was -> mine
                else -> { overlapping += OverlappingEdit(table, id.trim('"'), k); if (localWins) mine else theirs }
            }
            if (value != null) out[k] = value
        }
        return JsonObject(out)
    }

    /** An edit to a child wins over deleting its parent, so the parent comes back from whichever copy still has it. */
    private fun restoreParents(merged: MutableMap<String, LinkedHashMap<String, JsonObject>>, sources: List<JsonObject>) {
        repeat(100) {
            var restored = false
            for (relation in relations) {
                val children = merged[relation.child]?.values?.toList() ?: continue
                for (child in children) {
                    if (!relation.applies(child)) continue
                    val wanted = when (val value = child[relation.field]) {
                        is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        is JsonPrimitive -> listOfNotNull(value.contentOrNull?.takeIf { it.isNotBlank() })
                        else -> emptyList()
                    }
                    val parents = merged.getOrPut(relation.parent) { LinkedHashMap() }
                    for (id in wanted) {
                        val k = JsonPrimitive(id).toString()
                        if (k in parents) continue
                        val copy = sources.firstNotNullOfOrNull { source -> source.table(relation.parent).find { it["id"] == JsonPrimitive(id) } }
                        if (copy != null) { parents[k] = copy; restored = true }
                    }
                }
            }
            if (!restored) return
        }
    }

    /** Two devices can each add a row for the same meal slot. The later-edited device's row is kept. */
    private fun enforceUnique(merged: MutableMap<String, LinkedHashMap<String, JsonObject>>, winner: JsonObject) {
        for ((table, fields) in uniqueKeys) {
            val rows = merged[table] ?: continue
            val winnerIds = winner.table(table).map { it["id"] }.toSet()
            rows.values.groupBy { row -> fields.map { row[it] } }.values.filter { it.size > 1 }.forEach { group ->
                val keep = group.firstOrNull { it["id"] in winnerIds } ?: group.first()
                group.filter { it !== keep }.forEach { rows.remove(key(table, it)) }
            }
        }
    }
}
