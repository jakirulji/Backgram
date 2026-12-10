package com.backgram.app

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.util.UUID

internal data class TrashEntry(
    val id: String,
    val originalPath: String,
    val trashPath: String,
    val deletedAtEpochMs: Long
)

/**
 * Durable index for reversible shared-storage deletes.
 *
 * The index is committed before a rename. If the process dies between the
 * index write and rename, recover() removes the stale pending record. If it
 * dies after rename, the record remains and the hidden item can be restored.
 */
internal class DurableTrashStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("backgram_trash_v1", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val listType = object : TypeToken<List<TrashEntry>>() {}.type

    @Synchronized
    fun entries(): List<TrashEntry> = runCatching {
        gson.fromJson<List<TrashEntry>>(preferences.getString(KEY_ENTRIES, null), listType) ?: emptyList()
    }.getOrDefault(emptyList())

    @Synchronized
    fun addPending(original: File, trashed: File): TrashEntry {
        val entry = TrashEntry(UUID.randomUUID().toString(), original.absolutePath, trashed.absolutePath, System.currentTimeMillis())
        val updated = entries() + entry
        check(write(updated)) { "Could not save the trash recovery record." }
        return entry
    }

    @Synchronized
    fun remove(id: String) {
        check(write(entries().filterNot { it.id == id })) { "Could not update the trash index." }
    }

    @Synchronized
    fun recover(root: File): List<TrashEntry> {
        val rootPath = root.canonicalPath
        val valid = entries().filter { entry ->
            runCatching {
                val original = File(entry.originalPath).canonicalFile
                val trashed = File(entry.trashPath).absoluteFile
                val inRoot = { file: File -> file.path == rootPath || file.path.startsWith(rootPath + File.separator) }
                inRoot(original) && inRoot(trashed) &&
                    (trashed.exists() || original.exists())
            }.getOrDefault(false)
        }.filter { entry ->
            // A missing trash path with an existing original means a crash
            // occurred before the move, or the item has already been restored.
            File(entry.trashPath).exists()
        }
        check(write(valid)) { "Could not repair the trash index." }
        return valid
    }

    @Synchronized
    fun clear() {
        check(write(emptyList())) { "Could not clear the trash index." }
    }

    private fun write(value: List<TrashEntry>): Boolean =
        preferences.edit().putString(KEY_ENTRIES, gson.toJson(value)).commit()

    private companion object {
        const val KEY_ENTRIES = "entries"
    }
}
