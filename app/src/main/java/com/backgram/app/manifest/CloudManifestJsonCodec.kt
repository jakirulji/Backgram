package com.backgram.app.manifest

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import java.io.StringReader

/**
 * Deterministic schema-v1 JSON codec.
 *
 * Decoding is deliberately strict: unknown keys, wrong JSON types, invalid integer
 * representations, and unsupported schema versions are rejected rather than guessed.
 */
object CloudManifestJsonCodec {
    private val gson: Gson = GsonBuilder()
        .disableHtmlEscaping()
        .serializeNulls()
        .create()

    fun encode(manifest: CloudManifest): String {
        ManifestValidator.validate(manifest).requireValid()
        return gson.toJson(manifest.toJsonObject())
    }

    fun decode(json: String): CloudManifest {
        require(json.isNotBlank()) { "Manifest JSON cannot be blank" }
        val reader = JsonReader(StringReader(json)).apply {
            strictness = Strictness.STRICT
        }
        val root = JsonParser.parseReader(reader).requireObject("manifest")
        reader.close()
        root.requireOnly(
            "schemaVersion", "revision", "parentRevision", "createdAtEpochMillis",
            "folders", "files",
        )

        val schemaVersion = root.requiredInt("schemaVersion")
        if (schemaVersion > CloudManifest.CURRENT_SCHEMA_VERSION) {
            throw UnsupportedManifestSchemaException(
                "Manifest schema $schemaVersion is newer than supported schema " +
                    CloudManifest.CURRENT_SCHEMA_VERSION
            )
        }
        if (schemaVersion < CloudManifest.CURRENT_SCHEMA_VERSION) {
            throw UnsupportedManifestSchemaException(
                "Manifest schema $schemaVersion has no registered migration to schema " +
                    CloudManifest.CURRENT_SCHEMA_VERSION
            )
        }

        val manifest = CloudManifest(
            schemaVersion = schemaVersion,
            revision = root.requiredLong("revision"),
            parentRevision = root.nullableLong("parentRevision"),
            createdAtEpochMillis = root.requiredLong("createdAtEpochMillis"),
            folders = root.requiredArray("folders").mapIndexed { index, element ->
                element.requireObject("folders[$index]").also {
                    it.requireOnly("id", "parentFolderId", "name", "createdAtEpochMillis", "modifiedAtEpochMillis")
                }.let {
                    CloudFolder(
                        id = it.requiredString("id"),
                        parentFolderId = it.nullableString("parentFolderId"),
                        name = it.requiredString("name"),
                        createdAtEpochMillis = it.requiredLong("createdAtEpochMillis"),
                        modifiedAtEpochMillis = it.requiredLong("modifiedAtEpochMillis"),
                    )
                }
            },
            files = root.requiredArray("files").mapIndexed { index, element ->
                element.requireObject("files[$index]").also {
                    it.requireOnly(
                        "id", "parentFolderId", "name", "mimeType", "sizeBytes",
                        "sha256", "modifiedAtEpochMillis", "chunks",
                    )
                }.let { file ->
                    CloudFile(
                        id = file.requiredString("id"),
                        parentFolderId = file.nullableString("parentFolderId"),
                        name = file.requiredString("name"),
                        mimeType = file.nullableString("mimeType"),
                        sizeBytes = file.requiredLong("sizeBytes"),
                        sha256 = file.requiredString("sha256"),
                        modifiedAtEpochMillis = file.requiredLong("modifiedAtEpochMillis"),
                        chunks = file.requiredArray("chunks").mapIndexed { chunkIndex, chunkElement ->
                            chunkElement.requireObject("files[$index].chunks[$chunkIndex]").also {
                                it.requireOnly(
                                    "index", "offsetBytes", "sizeBytes", "sha256",
                                    "telegramMessageId", "telegramFileId",
                                )
                            }.let {
                                CloudChunk(
                                    index = it.requiredInt("index"),
                                    offsetBytes = it.requiredLong("offsetBytes"),
                                    sizeBytes = it.requiredLong("sizeBytes"),
                                    sha256 = it.requiredString("sha256"),
                                    telegramMessageId = it.requiredLong("telegramMessageId"),
                                    telegramFileId = it.requiredString("telegramFileId"),
                                )
                            }
                        },
                    )
                }
            },
        )
        ManifestValidator.validate(manifest).requireValid()
        return manifest
    }

    private fun CloudManifest.toJsonObject() = JsonObject().apply {
        addProperty("schemaVersion", schemaVersion)
        addProperty("revision", revision)
        addNullable("parentRevision", parentRevision)
        addProperty("createdAtEpochMillis", createdAtEpochMillis)
        add("folders", JsonArray().also { array -> folders.forEach { array.add(it.toJsonObject()) } })
        add("files", JsonArray().also { array -> files.forEach { array.add(it.toJsonObject()) } })
    }

    private fun CloudFolder.toJsonObject() = JsonObject().apply {
        addProperty("id", id)
        addNullable("parentFolderId", parentFolderId)
        addProperty("name", name)
        addProperty("createdAtEpochMillis", createdAtEpochMillis)
        addProperty("modifiedAtEpochMillis", modifiedAtEpochMillis)
    }

    private fun CloudFile.toJsonObject() = JsonObject().apply {
        addProperty("id", id)
        addNullable("parentFolderId", parentFolderId)
        addProperty("name", name)
        addNullable("mimeType", mimeType)
        addProperty("sizeBytes", sizeBytes)
        addProperty("sha256", sha256)
        addProperty("modifiedAtEpochMillis", modifiedAtEpochMillis)
        add("chunks", JsonArray().also { array -> chunks.forEach { array.add(it.toJsonObject()) } })
    }

    private fun CloudChunk.toJsonObject() = JsonObject().apply {
        addProperty("index", index)
        addProperty("offsetBytes", offsetBytes)
        addProperty("sizeBytes", sizeBytes)
        addProperty("sha256", sha256)
        addProperty("telegramMessageId", telegramMessageId)
        addProperty("telegramFileId", telegramFileId)
    }

    private fun JsonObject.addNullable(name: String, value: String?) {
        if (value == null) add(name, com.google.gson.JsonNull.INSTANCE) else addProperty(name, value)
    }

    private fun JsonObject.addNullable(name: String, value: Long?) {
        if (value == null) add(name, com.google.gson.JsonNull.INSTANCE) else addProperty(name, value)
    }

    private fun JsonElement.requireObject(label: String): JsonObject =
        takeIf { isJsonObject }?.asJsonObject ?: throw IllegalArgumentException("$label must be an object")

    private fun JsonObject.requireOnly(vararg allowed: String) {
        val allowedSet = allowed.toSet()
        val unknown = keySet() - allowedSet
        require(unknown.isEmpty()) { "Unknown JSON field(s): ${unknown.sorted().joinToString()}" }
    }

    private fun JsonObject.requiredElement(name: String): JsonElement =
        get(name) ?: throw IllegalArgumentException("Missing required field: $name")

    private fun JsonObject.requiredString(name: String): String {
        val value = requiredElement(name)
        require(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "$name must be a string" }
        return value.asString
    }

    private fun JsonObject.nullableString(name: String): String? {
        val value = requiredElement(name)
        if (value.isJsonNull) return null
        require(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "$name must be a string or null" }
        return value.asString
    }

    private fun JsonObject.requiredLong(name: String): Long =
        requiredElement(name).exactLong(name)

    private fun JsonObject.nullableLong(name: String): Long? {
        val value = requiredElement(name)
        return if (value.isJsonNull) null else value.exactLong(name)
    }

    private fun JsonElement.exactLong(label: String): Long {
        require(isJsonPrimitive && asJsonPrimitive.isNumber) { "$label must be an integer number" }
        val raw = asString
        require(INTEGER_PATTERN.matches(raw)) { "$label must be an exact integer" }
        return raw.toLongOrNull() ?: throw IllegalArgumentException("$label is outside the 64-bit integer range")
    }

    private fun JsonObject.requiredInt(name: String): Int {
        val value = requiredLong(name)
        require(value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) { "$name is outside the 32-bit integer range" }
        return value.toInt()
    }

    private fun JsonObject.requiredArray(name: String): List<JsonElement> {
        val value = requiredElement(name)
        require(value.isJsonArray) { "$name must be an array" }
        return value.asJsonArray.toList()
    }

    private val INTEGER_PATTERN = Regex("-?(0|[1-9][0-9]*)")
}

class UnsupportedManifestSchemaException(message: String) : IllegalArgumentException(message)
