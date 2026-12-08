package com.backgram.app.manifest

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import java.io.File
import java.io.FileOutputStream
import java.io.StringReader
import java.nio.charset.StandardCharsets

/** Immutable, app-private snapshot files. Construct with File(context.filesDir, "manifest-snapshots"). */
class FileSnapshotStore(rootDirectory: File) : SnapshotStore {
    private val candidates = File(rootDirectory, "candidates")
    private val markers = File(rootDirectory, "markers")
    private val temp = File(rootDirectory, "tmp")

    init { ensureDirectory(candidates); ensureDirectory(markers); ensureDirectory(temp) }

    override fun writeCandidate(candidate: SnapshotCandidate) = synchronized(PROCESS_LOCK) {
        require(candidate.revision > 0L && candidate.payloadJson.isNotBlank())
        val obj = JsonObject().apply {
            addProperty("revision", candidate.revision)
            addProperty("payloadJson", candidate.payloadJson)
        }
        publish(File(candidates, name(candidate.revision)), gson.toJson(obj), "candidate")
    }

    override fun readCandidate(revision: Long): SnapshotCandidate? = synchronized(PROCESS_LOCK) {
        require(revision > 0L)
        val file = File(candidates, name(revision))
        if (!file.exists()) return@synchronized null
        try {
            val obj = parse(file)
            only(obj, "revision", "payloadJson")
            require(obj.size() == 2)
            SnapshotCandidate(obj.long("revision"), obj.string("payloadJson")).also {
                require(it.revision == revision) { "Candidate revision mismatch" }
            }
        } catch (e: Exception) { throw SnapshotStoreException("Corrupt candidate at revision " + revision, e) }
    }

    override fun writeCommitMarker(marker: SnapshotCommitMarker) = synchronized(PROCESS_LOCK) {
        validate(marker)
        val obj = JsonObject().apply {
            addProperty("revision", marker.revision)
            if (marker.parentRevision == null) add("parentRevision", com.google.gson.JsonNull.INSTANCE)
            else addProperty("parentRevision", marker.parentRevision)
            addProperty("payloadSha256", marker.payloadSha256)
            addProperty("payloadByteLength", marker.payloadByteLength)
            addProperty("committedAtEpochMillis", marker.committedAtEpochMillis)
        }
        publish(File(markers, name(marker.revision)), gson.toJson(obj), "commit marker")
    }

    override fun readCommitMarkers(): List<SnapshotCommitMarker> = synchronized(PROCESS_LOCK) {
        val files = markers.listFiles() ?: throw SnapshotStoreException("Unable to list marker directory")
        files.filter { it.isFile && it.name.endsWith(".json") }.sortedBy { it.name }.map { file ->
            try {
                val obj = parse(file)
                only(obj, "revision", "parentRevision", "payloadSha256", "payloadByteLength", "committedAtEpochMillis")
                require(obj.size() == 5)
                val parent = obj.get("parentRevision")
                require(parent != null && (parent.isJsonNull || (parent.isJsonPrimitive && parent.asJsonPrimitive.isNumber)))
                SnapshotCommitMarker(
                    obj.long("revision"),
                    if (parent.isJsonNull) null else parent.exactLong("parentRevision"),
                    obj.string("payloadSha256"),
                    obj.long("payloadByteLength"),
                    obj.long("committedAtEpochMillis"),
                ).also {
                    validate(it)
                    require(file.name == name(it.revision)) { "Marker filename mismatch" }
                }
            } catch (e: Exception) { throw SnapshotStoreException("Corrupt marker: " + file.name, e) }
        }
    }

    private fun publish(destination: File, content: String, label: String) {
        if (destination.exists()) {
            if (destination.readText(Charsets.UTF_8) == content) return
            throw SnapshotStoreException("Conflicting immutable " + label)
        }
        val pending = File(temp, destination.name + "." + System.nanoTime() + ".pending")
        try {
            FileOutputStream(pending).use {
                it.write(content.toByteArray(StandardCharsets.UTF_8)); it.flush(); it.fd.sync()
            }
            if (!pending.renameTo(destination)) {
                if (destination.exists() && destination.readText(Charsets.UTF_8) == content) return
                throw SnapshotStoreException("Atomic " + label + " publication failed")
            }
            if (destination.readText(Charsets.UTF_8) != content) throw SnapshotStoreException(label + " read-back mismatch")
        } finally { if (pending.exists()) pending.delete() }
    }

    private fun parse(file: File): JsonObject {
        val reader = JsonReader(StringReader(file.readText(Charsets.UTF_8))).apply { strictness = Strictness.STRICT }
        val element = JsonParser.parseReader(reader)
        reader.close()
        require(element.isJsonObject)
        return element.asJsonObject
    }

    private fun only(obj: JsonObject, vararg names: String) {
        require((obj.keySet() - names.toSet()).isEmpty()) { "Unknown fields" }
    }

    private fun JsonObject.string(key: String): String {
        val value = get(key)
        require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isString)
        return value.asString
    }

    private fun JsonObject.long(key: String): Long = get(key)?.exactLong(key)
        ?: throw IllegalArgumentException("Missing field " + key)

    private fun com.google.gson.JsonElement.exactLong(key: String): Long {
        require(isJsonPrimitive && asJsonPrimitive.isNumber)
        val raw = asString
        require(INTEGER.matches(raw))
        return raw.toLongOrNull() ?: throw IllegalArgumentException("Invalid integer " + key)
    }

    private fun validate(m: SnapshotCommitMarker) {
        require(m.revision > 0L)
        require(m.parentRevision == null || (m.parentRevision > 0L && m.parentRevision < m.revision))
        require(SHA256.matches(m.payloadSha256))
        require(m.payloadByteLength >= 0L && m.committedAtEpochMillis >= 0L)
    }

    private fun name(revision: Long) = revision.toString().padStart(20, '0') + ".json"

    private fun ensureDirectory(dir: File) {
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) throw SnapshotStoreException("Cannot create " + dir)
        if (!dir.isDirectory) throw SnapshotStoreException("Not a directory: " + dir)
    }

    companion object {
        private val gson: Gson = GsonBuilder().disableHtmlEscaping().serializeNulls().create()
        private val PROCESS_LOCK = Any()
        private val SHA256 = Regex("^[a-fA-F0-9]{64}$")
        private val INTEGER = Regex("-?(0|[1-9][0-9]*)")
    }
}

class SnapshotStoreException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)
