package com.backgram.app.manifest

import com.google.gson.Gson
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Telegram message-backed append-only journal.
 *
 * Each event is published as immutable payload parts followed by a commit record.
 * Readers ignore incomplete payloads. Compaction is represented by a durable
 * watermark message; Telegram messages are deliberately not deleted.
 *
 * All blocking methods must run on a worker thread.
 */
class TdLibManifestJournalStore(
    private val client: Client,
    private val chatId: Long,
    private val timeoutSeconds: Long = 90L,
) : ManifestJournalStore {
    init { require(chatId != 0L) }

    override fun append(entry: ManifestJournalEntry) = synchronized(PROCESS_LOCK) {
        ManifestJournalReplayer.validateEntryShape(entry)
        val existing = readCommittedEntries()
        existing.firstOrNull { it.entryId == entry.entryId }?.let {
            if (it == entry) return@synchronized
            throw ManifestJournalStoreException("Entry ID ${entry.entryId} already exists with different content")
        }
        existing.firstOrNull { it.revision == entry.revision }?.let {
            throw ManifestJournalStoreException("Revision ${entry.revision} is already occupied by entry ${it.entryId}")
        }

        val json = ManifestJournalJsonCodec.encode(entry)
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        val encoded = Base64.getEncoder().encodeToString(bytes)
        val digest = sha256(bytes)
        val parts = encoded.chunked(PART_SIZE)
        parts.forEachIndexed { index, part ->
            sendText("$PREFIX|P|${entry.revision}|${entry.entryId}|${index}|${parts.size}|$digest|$part")
        }
        val commit = "$PREFIX|C|${entry.revision}|${entry.entryId}|${parts.size}|$digest"
        sendText(commit)

        val verified = readCommittedEntries().firstOrNull { it.entryId == entry.entryId }
        if (verified != entry) throw ManifestJournalStoreException("Telegram journal entry failed read-back verification")
    }

    override fun readAll(): List<ManifestJournalEntry> = synchronized(PROCESS_LOCK) {
        val entries = readCommittedEntries()
        val watermark = readCompactionWatermark()
        entries.filter { it.revision > watermark }
            .sortedWith(compareBy<ManifestJournalEntry> { it.revision }.thenBy { it.entryId })
    }

    override fun compactThrough(revision: Long, committedSnapshot: SnapshotCommitMarker) = synchronized(PROCESS_LOCK) {
        require(revision > 0L)
        require(committedSnapshot.revision == revision) {
            "Commit marker revision must exactly match compaction revision"
        }
        require(committedSnapshot.payloadSha256.matches(SHA256))
        require(committedSnapshot.payloadByteLength >= 0L && committedSnapshot.committedAtEpochMillis >= 0L)
        val markerJson = gson.toJson(committedSnapshot)
        val markerDigest = sha256(markerJson.toByteArray(StandardCharsets.UTF_8))
        val record = "$PREFIX|X|$revision|$markerDigest|${Base64.getEncoder().encodeToString(markerJson.toByteArray(StandardCharsets.UTF_8))}"
        val existing = readCompactionRecords().firstOrNull { it.first == revision }
        if (existing != null) {
            if (existing.second != markerDigest) throw ManifestJournalStoreException("Conflicting compaction marker for revision $revision")
            return@synchronized
        }
        sendText(record)
        val verified = readCompactionRecords().firstOrNull { it.first == revision }
        if (verified?.second != markerDigest) throw ManifestJournalStoreException("Telegram compaction marker failed read-back verification")
    }

    private fun readCommittedEntries(): List<ManifestJournalEntry> {
        val bodies = readAllTextMessages()
        val parts = mutableMapOf<String, MutableList<JournalPart>>()
        val commits = mutableMapOf<String, JournalCommit>()
        bodies.forEach { body ->
            when {
                body.startsWith("$PREFIX|P|") -> parsePart(body)?.let { part ->
                    parts.getOrPut(part.entryId) { mutableListOf() }.add(part)
                }
                body.startsWith("$PREFIX|C|") -> parseCommit(body)?.let { commit ->
                    val old = commits.putIfAbsent(commit.entryId, commit)
                    if (old != null && old != commit) throw ManifestJournalStoreException("Conflicting commit records for ${commit.entryId}")
                }
            }
        }
        val decoded = commits.values.map { commit ->
            val matching = parts[commit.entryId].orEmpty().filter {
                it.revision == commit.revision && it.count == commit.count && it.digest == commit.digest
            }
            val grouped = matching.groupBy { it.index }
            if (grouped.values.any { group -> group.map { it.payload }.distinct().size > 1 }) {
                throw ManifestJournalStoreException("Conflicting duplicate journal part for ${commit.entryId}")
            }
            if (grouped.size != commit.count || (0 until commit.count).any { it !in grouped }) {
                throw ManifestJournalStoreException("Committed journal entry ${commit.entryId} is incomplete")
            }
            val encoded = (0 until commit.count).joinToString("") { grouped.getValue(it).first().payload }
            val bytes = try { Base64.getDecoder().decode(encoded) }
                catch (error: Exception) { throw ManifestJournalStoreException("Invalid journal payload encoding", error) }
            if (sha256(bytes) != commit.digest) throw ManifestJournalStoreException("Journal payload checksum mismatch")
            val entry = try { ManifestJournalJsonCodec.decode(String(bytes, StandardCharsets.UTF_8)) }
                catch (error: Exception) { throw ManifestJournalStoreException("Invalid committed journal payload", error) }
            if (entry.entryId != commit.entryId || entry.revision != commit.revision) {
                throw ManifestJournalStoreException("Journal commit metadata does not match payload")
            }
            entry
        }
        decoded.groupBy { it.revision }.entries.firstOrNull { it.value.map(ManifestJournalEntry::entryId).distinct().size > 1 }?.let {
            throw ManifestJournalStoreException("Multiple committed journal entries claim revision ${it.key}")
        }
        decoded.groupBy { it.entryId }.entries.firstOrNull { it.value.distinct().size > 1 }?.let {
            throw ManifestJournalStoreException("Conflicting committed journal entry ID ${it.key}")
        }
        return decoded.distinctBy { it.entryId }
    }

    private fun readCompactionWatermark(): Long =
        readCompactionRecords().maxOfOrNull { it.first } ?: 0L

    private fun readCompactionRecords(): List<Pair<Long, String>> =
        readAllTextMessages().mapNotNull { body ->
            if (!body.startsWith("$PREFIX|X|")) return@mapNotNull null
            val fields = body.split('|', limit = 5)
            if (fields.size != 5) throw ManifestJournalStoreException("Malformed journal compaction record")
            val revision = fields[2].toLongOrNull()
                ?: throw ManifestJournalStoreException("Invalid compaction revision")
            val digest = fields[3]
            if (revision <= 0L || !digest.matches(SHA256)) throw ManifestJournalStoreException("Invalid compaction metadata")
            val json = try { String(Base64.getDecoder().decode(fields[4]), StandardCharsets.UTF_8) }
                catch (error: Exception) { throw ManifestJournalStoreException("Invalid compaction marker encoding", error) }
            if (sha256(json.toByteArray(StandardCharsets.UTF_8)) != digest) {
                throw ManifestJournalStoreException("Compaction marker checksum mismatch")
            }
            val marker = try { gson.fromJson(json, SnapshotCommitMarker::class.java) }
                catch (error: Exception) { throw ManifestJournalStoreException("Invalid snapshot marker in journal compaction record", error) }
            if (marker == null || marker.revision != revision || marker.payloadByteLength < 0L ||
                !marker.payloadSha256.matches(SHA256) ||
                (marker.parentRevision != null && (marker.parentRevision <= 0L || marker.parentRevision >= revision))) {
                throw ManifestJournalStoreException("Invalid snapshot marker in journal compaction record")
            }
            revision to digest
        }.distinct().also { records ->
            records.groupBy { it.first }.entries.firstOrNull { it.value.map { pair -> pair.second }.distinct().size > 1 }?.let {
                throw ManifestJournalStoreException("Conflicting compaction records for revision ${it.key}")
            }
        }

    private fun parsePart(body: String): JournalPart? {
        val f = body.split('|', limit = 8)
        if (f.size != 8) throw ManifestJournalStoreException("Malformed journal part")
        val revision = f[2].toLongOrNull() ?: throw ManifestJournalStoreException("Invalid journal revision")
        val index = f[4].toIntOrNull() ?: throw ManifestJournalStoreException("Invalid journal part index")
        val count = f[5].toIntOrNull() ?: throw ManifestJournalStoreException("Invalid journal part count")
        if (revision <= 0L || f[3].isBlank() || count !in 1..MAX_PARTS || index !in 0 until count || !f[6].matches(SHA256)) {
            throw ManifestJournalStoreException("Invalid journal part metadata")
        }
        return JournalPart(revision, f[3], index, count, f[6], f[7])
    }

    private fun parseCommit(body: String): JournalCommit? {
        val f = body.split('|')
        if (f.size != 6) throw ManifestJournalStoreException("Malformed journal commit")
        val revision = f[2].toLongOrNull() ?: throw ManifestJournalStoreException("Invalid journal commit revision")
        val count = f[4].toIntOrNull() ?: throw ManifestJournalStoreException("Invalid journal commit part count")
        if (revision <= 0L || f[3].isBlank() || count !in 1..MAX_PARTS || !f[5].matches(SHA256)) {
            throw ManifestJournalStoreException("Invalid journal commit metadata")
        }
        return JournalCommit(revision, f[3], count, f[5])
    }

    private fun readAllTextMessages(): List<String> {
        val output = mutableListOf<String>()
        var fromMessageId = 0L
        var previousOldest = Long.MAX_VALUE
        var page = 0
        while (page++ < MAX_HISTORY_PAGES) {
            val request = TdApi.GetChatHistory()
            setField(request, "chatId", chatId)
            setField(request, "fromMessageId", fromMessageId)
            setField(request, "offset", 0)
            setField(request, "limit", 100)
            setOptionalField(request, "onlyLocal", false)
            val result = await(request)
            if (result !is TdApi.Messages) throw ManifestJournalStoreException("Unexpected Telegram history response")
            val messages = result.messages ?: emptyArray()
            if (messages.isEmpty()) return output
            messages.forEach { message ->
                val content = message.content
                if (content is TdApi.MessageText) {
                    val body = content.text?.text.orEmpty()
                    if (body.startsWith("$PREFIX|")) output += body
                }
            }
            val oldest = messages.minOf { it.id }
            if (oldest >= previousOldest || oldest == 0L) return output
            previousOldest = oldest
            fromMessageId = oldest
        }
        throw ManifestJournalStoreException("Telegram journal history exceeded the safety page limit")
    }

    private fun sendText(value: String) {
        val formatted = TdApi.FormattedText().apply { text = value; entities = emptyArray() }
        val input = TdApi.InputMessageText().apply { text = formatted; clearDraft = false }
        val request = TdApi.SendMessage()
        setField(request, "chatId", chatId)
        setField(request, "inputMessageContent", input)
        setOptionalField(request, "messageThreadId", 0L)
        setOptionalField(request, "replyToMessageId", 0L)
        setOptionalField(request, "disableNotification", true)
        setOptionalField(request, "fromBackground", true)
        if (await(request) !is TdApi.Message) throw ManifestJournalStoreException("Telegram did not confirm journal message publication")
    }

    private fun await(function: TdApi.Function<*>): TdApi.Object {
        val latch = CountDownLatch(1)
        val response = AtomicReference<TdApi.Object?>()
        client.send(function, object : Client.ResultHandler {
            override fun onResult(result: TdApi.Object) { response.set(result); latch.countDown() }
        })
        if (!latch.await(timeoutSeconds, TimeUnit.SECONDS)) throw ManifestJournalStoreException("Timed out waiting for Telegram")
        val value = response.get() ?: throw ManifestJournalStoreException("Telegram returned no response")
        if (value is TdApi.Error) throw ManifestJournalStoreException("Telegram error ${value.code}: ${value.message}")
        return value
    }

    private fun setField(target: Any, name: String, value: Any) { target.javaClass.getField(name).set(target, value) }
    private fun setOptionalField(target: Any, name: String, value: Any) { runCatching { setField(target, name, value) } }
    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private data class JournalPart(val revision: Long, val entryId: String, val index: Int, val count: Int, val digest: String, val payload: String)
    private data class JournalCommit(val revision: Long, val entryId: String, val count: Int, val digest: String)

    companion object {
        private const val PREFIX = "BACKGRAM_JOURNAL_V1"
        private const val PART_SIZE = 1800
        private const val MAX_PARTS = 100000
        private const val MAX_HISTORY_PAGES = 10000
        private val SHA256 = Regex("^[a-f0-9]{64}$")
        private val gson = Gson()
        private val PROCESS_LOCK = Any()
    }
}
