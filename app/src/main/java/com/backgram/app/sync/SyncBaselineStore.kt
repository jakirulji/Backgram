package com.backgram.app.sync

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Device-local record of the last content hash known to exist on both sides. */
class SyncBaselineStore(private val file: File) {
    @Synchronized fun load(): List<SyncBaseline> {
        if (!file.exists()) return emptyList()
        val json = file.readText(Charsets.UTF_8)
        require(json.isNotBlank()) { "Sync baseline file is empty; refusing to replace it." }
        val type = object : TypeToken<List<SyncBaseline>>() {}.type
        return Gson().fromJson<List<SyncBaseline>>(json, type)
            ?: throw IllegalStateException("Sync baseline file is invalid.")
    }

    @Synchronized fun upsert(baseline: SyncBaseline) {
        val current = load().filterNot { it.relativePath == baseline.relativePath }
        save(current + baseline)
    }

    @Synchronized fun save(baselines: List<SyncBaseline>) {
        require(baselines.map { it.relativePath }.distinct().size == baselines.size) { "Sync baseline contains duplicate paths." }
        baselines.forEach {
            require(it.relativePath.isNotBlank() && it.cloudFileId.isNotBlank() && it.sha256.matches(Regex("[a-fA-F0-9]{64}"))) { "Invalid sync baseline entry." }
        }
        val parent = file.parentFile ?: throw IllegalStateException("Sync baseline directory is unavailable.")
        check(parent.exists() || parent.mkdirs()) { "Could not create sync baseline directory." }
        val pending = File(parent, file.name + ".pending")
        try {
            FileOutputStream(pending).use { output ->
                output.write(Gson().toJson(baselines.sortedBy { it.relativePath }).toByteArray(Charsets.UTF_8))
                output.flush()
                output.fd.sync()
            }
            try {
                Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(pending.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (t: Throwable) {
            pending.delete()
            throw t
        }
    }
}
