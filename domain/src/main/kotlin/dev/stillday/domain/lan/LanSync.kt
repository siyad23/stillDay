package dev.stillday.domain.lan

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Messages after the handshake.
 *
 * The PC acts as the phone's sync store, the way Google Drive does: its current copy is the "remote file" and the
 * copy's fingerprint is its revision. The phone runs the same sync engine it uses for Drive (with a separate common
 * copy for this PC), so merging happens on one side only and every write is a compare-and-swap. Two devices editing
 * at the same time therefore converge exactly as they do through Drive.
 *
 * Requests carry an [id] that the matching response repeats. [LanChanged] is pushed by the PC whenever its copy
 * changes, so the phone can sync at once instead of polling.
 */
@Serializable sealed interface LanMessage

/** Phone → PC: send your copy, unless its revision is still [ifNot]. */
@Serializable data class LanRead(val id: Long, val ifNot: String? = null) : LanMessage
/** Phone → PC: replace your copy with [backupJson] if your revision is still [expectedRevision]. */
@Serializable data class LanWrite(val id: Long, val expectedRevision: String, val backupJson: String) : LanMessage

/** PC → phone: the PC's copy and its revision. */
@Serializable data class LanCopy(val id: Long, val revision: String, val backupJson: String) : LanMessage
/** PC → phone: the copy is still [revision] (answer to [LanRead] with a matching [LanRead.ifNot]). */
@Serializable data class LanUnchanged(val id: Long, val revision: String) : LanMessage
/** PC → phone: the write was stored; the PC's copy is now [revision]. */
@Serializable data class LanWritten(val id: Long, val revision: String) : LanMessage
/** PC → phone: the PC's copy changed since [LanWrite.expectedRevision] was read; read again and merge. */
@Serializable data class LanConflict(val id: Long, val revision: String) : LanMessage
/** PC → phone: the request failed for a reason that isn't a conflict, such as an invalid copy. */
@Serializable data class LanError(val id: Long, val message: String) : LanMessage
/** PC → phone, unrequested: the PC's copy is now [revision]. */
@Serializable data class LanChanged(val revision: String) : LanMessage

object LanFrames {
    private val json = Json { ignoreUnknownKeys = true; classDiscriminator = "type" }
    const val MAX_PLAIN = 64 * 1024 * 1024

    /** JSON, gzip-compressed; a planner backup shrinks to a fraction of its size. */
    fun encode(message: LanMessage): ByteArray = ByteArrayOutputStream().also { out ->
        GZIPOutputStream(out).use { it.write(json.encodeToString(LanMessage.serializer(), message).toByteArray(Charsets.UTF_8)) }
    }.toByteArray()

    fun decode(bytes: ByteArray): LanMessage {
        val text = GZIPInputStream(ByteArrayInputStream(bytes)).use { input ->
            val out = ByteArrayOutputStream(); val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer); if (n < 0) break
                out.write(buffer, 0, n); require(out.size() <= MAX_PLAIN) { "Message too large." }
            }
            out.toString("UTF-8")
        }
        return json.decodeFromString(LanMessage.serializer(), text)
    }
}
