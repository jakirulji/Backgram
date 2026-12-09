package com.backgram.app.manifest

import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import com.google.gson.Gson
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Telegram message-backed immutable snapshot store.
 * Blocking calls must run on a worker thread, never the Android main thread.
 */
class TdLibSnapshotStore(
    private val client: Client,
    private val chatId: Long,
    private val timeoutSeconds: Long = 90L,
) : SnapshotStore {
    init { require(chatId != 0L) }

    override fun writeCandidate(candidate: SnapshotCandidate) {
        require(candidate.revision > 0L)
        val payload = candidate.payloadJson.toByteArray(StandardCharsets.UTF_8)
        val encoded = Base64.getEncoder().encodeToString(payload)
        val digest = sha256(payload)
        val pieces = encoded.chunked(PART_SIZE)
        pieces.forEachIndexed { index, part ->
            sendText("$PREFIX|C|${candidate.revision}|$index|${pieces.size}|$digest|$part")
        }
    }

    override fun readCandidate(revision: Long): SnapshotCandidate? {
        require(revision > 0L)
        val records = readAllTextMessages().mapNotNull(::parseCandidatePart)
            .filter { it.revision == revision }
        if (records.isEmpty()) return null
        val count = records.first().count
        val digest = records.first().digest
        if (records.any { it.count != count || it.digest != digest }) {
            throw SnapshotStoreException("Conflicting Telegram candidate parts for revision $revision")
        }
        val grouped = records.groupBy { it.index }
        if (grouped.values.any { parts -> parts.map { it.payload }.distinct().size > 1 }) {
            throw SnapshotStoreException("Conflicting duplicate Telegram candidate part for revision $revision")
        }
        val byIndex = grouped.mapValues { it.value.first() }
        if (byIndex.size != count || (0 until count).any { it !in byIndex }) return null
        val encoded = (0 until count).joinToString("") { byIndex.getValue(it).payload }
        val bytes = try { Base64.getDecoder().decode(encoded) }
            catch (error: Exception) { throw SnapshotStoreException("Invalid candidate encoding for revision $revision", error) }
        if (sha256(bytes) != digest) throw SnapshotStoreException("Telegram candidate checksum mismatch for revision $revision")
        return SnapshotCandidate(revision, String(bytes, StandardCharsets.UTF_8))
    }

    override fun writeCommitMarker(marker: SnapshotCommitMarker) {
        val encoded = Base64.getEncoder().encodeToString(gson.toJson(marker).toByteArray(StandardCharsets.UTF_8))
        sendText("$PREFIX|M|$encoded")
    }

    override fun readCommitMarkers(): List<SnapshotCommitMarker> =
        readAllTextMessages().mapNotNull { body ->
            if (!body.startsWith("$PREFIX|M|")) return@mapNotNull null
            runCatching {
                val json = String(Base64.getDecoder().decode(body.substring("$PREFIX|M|".length)), StandardCharsets.UTF_8)
                gson.fromJson(json, SnapshotCommitMarker::class.java)
            }.getOrElse { throw SnapshotStoreException("Invalid Telegram snapshot commit marker", it) }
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
        if (await(request) !is TdApi.Message) {
            throw SnapshotStoreException("Telegram did not confirm snapshot message publication")
        }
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
            if (result !is TdApi.Messages) throw SnapshotStoreException("Unexpected Telegram history response")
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
        throw SnapshotStoreException("Telegram snapshot history exceeded the safety page limit")
    }

    private fun await(function: TdApi.Function<*>): TdApi.Object {
        val latch = CountDownLatch(1)
        val response = AtomicReference<TdApi.Object?>()
        client.send(function, object : Client.ResultHandler {
            override fun onResult(result: TdApi.Object) {
                response.set(result)
                latch.countDown()
            }
        })
        if (!latch.await(timeoutSeconds, TimeUnit.SECONDS)) throw SnapshotStoreException("Timed out waiting for Telegram")
        val value = response.get() ?: throw SnapshotStoreException("Telegram returned no response")
        if (value is TdApi.Error) throw SnapshotStoreException("Telegram error ${value.code}: ${value.message}")
        return value
    }

    private fun setField(target: Any, name: String, value: Any) {
        target.javaClass.getField(name).set(target, value)
    }

    private fun setOptionalField(target: Any, name: String, value: Any) {
        runCatching { setField(target, name, value) }
    }

    private fun parseCandidatePart(body: String): CandidatePart? {
        val fields = body.split('|', limit = 7)
        if (fields.size != 7 || fields[0] != PREFIX || fields[1] != "C") return null
        return runCatching {
            CandidatePart(fields[2].toLong(), fields[3].toInt(), fields[4].toInt(), fields[5], fields[6]).also {
                require(it.revision > 0 && it.count in 1..MAX_CANDIDATE_PARTS && it.index in 0 until it.count)
                require(it.digest.matches(Regex("[a-f0-9]{64}")))
            }
        }.getOrElse { throw SnapshotStoreException("Malformed Telegram snapshot candidate part", it) }
    }

    private data class CandidatePart(
        val revision: Long, val index: Int, val count: Int, val digest: String, val payload: String
    )

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        private const val PREFIX = "BACKGRAM_SNAPSHOT_V1"
        private const val PART_SIZE = 2400
        private const val MAX_HISTORY_PAGES = 10000
        private const val MAX_CANDIDATE_PARTS = 100000
        private val gson = Gson()
    }
}
