package dev.stillday.app.data

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * A text file that is either fully written or absent, like android.util.AtomicFile: content goes to a temporary file,
 * is flushed to disk and then renamed over [base]. Uses the same `.new` and `.bak` names as AtomicFile, so a file left by
 * an earlier version is still found and cleaned up.
 */
class AtomicTextFile(val base: File) {
    private val partial = File(base.path + ".new")
    private val legacyBackup = File(base.path + ".bak")

    fun exists(): Boolean = base.exists() || legacyBackup.exists()

    fun read(): String {
        // AtomicFile on Android 10 and lower kept the previous file here while writing; it is the last complete copy.
        if (legacyBackup.exists()) { base.delete(); legacyBackup.renameTo(base) }
        return base.readText(Charsets.UTF_8)
    }

    fun write(text: String) {
        if (legacyBackup.exists()) { base.delete(); legacyBackup.renameTo(base) }
        base.absoluteFile.parentFile?.mkdirs()
        try {
            FileOutputStream(partial).use { output ->
                output.write(text.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            try { Files.move(partial.toPath(), base.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }
            catch (_: java.nio.file.AtomicMoveNotSupportedException) { Files.move(partial.toPath(), base.toPath(), StandardCopyOption.REPLACE_EXISTING) }
        } catch (error: Exception) {
            partial.delete()
            throw error
        }
    }

    fun delete() {
        base.delete(); partial.delete(); legacyBackup.delete()
    }
}
