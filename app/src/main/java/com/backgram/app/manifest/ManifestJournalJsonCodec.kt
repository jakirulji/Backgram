package com.backgram.app.manifest

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import java.io.StringReader

/** Deterministic, strict JSON representation for immutable journal entries. */
object ManifestJournalJsonCodec {
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().serializeNulls().create()

    fun encode(entry: ManifestJournalEntry): String {
        ManifestJournalReplayer.validateEntryShape(entry)
        return gson.toJson(entry)
    }

    fun decode(json: String): ManifestJournalEntry {
        require(json.isNotBlank()) { "Journal JSON cannot be blank" }
        val reader = JsonReader(StringReader(json)).apply { strictness = Strictness.STRICT }
        val root = JsonParser.parseReader(reader)
        reader.close()
        require(root.isJsonObject) { "Journal entry must be a JSON object" }
        val obj = root.asJsonObject
        obj.requireOnly("entryId", "baseRevision", "revision", "createdAtEpochMillis", "operation", "targetId", "folder", "file")
        listOf("entryId", "baseRevision", "revision", "createdAtEpochMillis", "operation", "targetId", "folder", "file")
            .forEach { require(obj.has(it)) { "Missing required field: $it" } }

        obj.requireString("entryId")
        obj.requireInteger("baseRevision", Long.MIN_VALUE, Long.MAX_VALUE)
        obj.requireInteger("revision", Long.MIN_VALUE, Long.MAX_VALUE)
        obj.requireInteger("createdAtEpochMillis", Long.MIN_VALUE, Long.MAX_VALUE)
        obj.requireString("operation")
        obj.requireString("targetId")
        val operation = runCatching { JournalOperationType.valueOf(obj.get("operation").asString) }
            .getOrElse { throw IllegalArgumentException("Unknown journal operation", it) }

        obj.get("folder").takeUnless { it.isJsonNull }?.let { folder ->
            folder.requireObject("folder").requireOnly("id", "parentFolderId", "name", "createdAtEpochMillis", "modifiedAtEpochMillis")
            val f = folder.asJsonObject
            f.requireString("id")
            f.requireNullableString("parentFolderId")
            f.requireString("name")
            f.requireInteger("createdAtEpochMillis", Long.MIN_VALUE, Long.MAX_VALUE)
            f.requireInteger("modifiedAtEpochMillis", Long.MIN_VALUE, Long.MAX_VALUE)
        }
        obj.get("file").takeUnless { it.isJsonNull }?.let { file ->
            file.requireObject("file").requireOnly("id", "parentFolderId", "name", "mimeType", "sizeBytes", "sha256", "modifiedAtEpochMillis", "chunks")
            val f = file.asJsonObject
            f.requireString("id")
            f.requireNullableString("parentFolderId")
            f.requireString("name")
            f.requireNullableString("mimeType")
            f.requireInteger("sizeBytes", Long.MIN_VALUE, Long.MAX_VALUE)
            f.requireString("sha256")
            f.requireInteger("modifiedAtEpochMillis", Long.MIN_VALUE, Long.MAX_VALUE)
            require(f.has("chunks") && f.get("chunks").isJsonArray) { "file.chunks must be an array" }
            f.getAsJsonArray("chunks").forEach { chunk ->
                chunk.requireObject("chunk").requireOnly("index", "offsetBytes", "sizeBytes", "sha256", "telegramMessageId", "telegramFileId")
                val c = chunk.asJsonObject
                c.requireInteger("index", Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
                c.requireInteger("offsetBytes", Long.MIN_VALUE, Long.MAX_VALUE)
                c.requireInteger("sizeBytes", Long.MIN_VALUE, Long.MAX_VALUE)
                c.requireString("sha256")
                c.requireInteger("telegramMessageId", Long.MIN_VALUE, Long.MAX_VALUE)
                c.requireString("telegramFileId")
            }
        }

        val entry = gson.fromJson(obj, ManifestJournalEntry::class.java)
        require(entry.operation == operation) { "Invalid journal operation" }
        ManifestJournalReplayer.validateEntryShape(entry)
        return entry
    }

    private fun JsonObject.requireOnly(vararg allowed: String) {
        val unknown = keySet() - allowed.toSet()
        require(unknown.isEmpty()) { "Unknown JSON field(s): ${unknown.sorted().joinToString()}" }
    }

    private fun JsonObject.requireString(name: String) {
        val value = get(name)
        require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isString) { "$name must be a string" }
    }

    private fun JsonObject.requireNullableString(name: String) {
        val value = get(name)
        require(value != null && (value.isJsonNull || (value.isJsonPrimitive && value.asJsonPrimitive.isString))) {
            "$name must be a string or null"
        }
    }

    private fun JsonObject.requireInteger(name: String, min: Long, max: Long) {
        val value = get(name)
        require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isNumber) { "$name must be an integer" }
        val raw = value.asString
        require(INTEGER.matches(raw)) { "$name must be an exact base-10 integer" }
        val parsed = raw.toLongOrNull() ?: throw IllegalArgumentException("$name is outside the 64-bit range")
        require(parsed in min..max) { "$name is outside its supported range" }
    }

    private fun JsonElement.requireObject(label: String): JsonObject =
        takeIf { isJsonObject }?.asJsonObject ?: throw IllegalArgumentException("$label must be an object")

    private val INTEGER = Regex("-?(0|[1-9][0-9]*)")
}
