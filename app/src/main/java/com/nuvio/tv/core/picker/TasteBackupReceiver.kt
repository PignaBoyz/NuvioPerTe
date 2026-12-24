package com.nuvio.tv.core.picker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process
import android.util.Log
import java.io.File
import kotlin.concurrent.thread

/**
 * Copies what the profiles watched, saved and voted to the app's external folder, and back.
 * Only adb can call it: the manifest asks the sender for a permission no other app can have.
 */
class TasteBackupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val stored = File(context.filesDir, "datastore")
        val backup = File(context.getExternalFilesDir(null) ?: return, "backup")
        val restoring = intent.action == ACTION_RESTORE
        if (!restoring && intent.action != ACTION_SAVE) return
        val pending = goAsync()
        thread {
            try {
                val count = if (restoring) restore(backup, stored) else save(stored, backup)
                Log.i("TasteBackup", "${if (restoring) "Restored" else "Saved"} $count files")
                // The stores keep their content in memory and would write it over the restored files.
                if (restoring && count > 0) Process.killProcess(Process.myPid())
            } catch (e: Exception) {
                Log.e("TasteBackup", "Failed: ${e.message}")
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_SAVE = "com.nuvio.tv.andrea.BACKUP"
        const val ACTION_RESTORE = "com.nuvio.tv.andrea.RESTORE"

        // Not the configuration. The history can still name the addon a title was played from: keep backups private.
        private val FILES = Regex(
            """(profile_settings|(taste_preferences|watched_items_preferences|watch_progress\w*|library_preferences)(_p\d+)?)\.preferences_pb"""
        )

        internal fun save(stored: File, backup: File): Int {
            backup.deleteRecursively()
            backup.mkdirs()
            return copy(stored, backup)
        }

        internal fun restore(backup: File, stored: File): Int {
            stored.mkdirs()
            return copy(backup, stored) { File(stored, "${it.name}.bak").delete() }
        }

        private fun copy(from: File, to: File, afterEach: (File) -> Unit = {}): Int {
            val files = from.listFiles().orEmpty().filter { FILES.matches(it.name) && it.length() > 0 }
            files.forEach { file ->
                val partial = File(to, "${file.name}.partial")
                file.copyTo(partial, overwrite = true)
                check(partial.renameTo(File(to, file.name))) { "cannot write ${file.name}" }
                afterEach(file)
            }
            return files.size
        }
    }
}
