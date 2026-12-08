package com.backgram.app.manifest

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

data class SnapshotCandidate(val revision: Long, val payloadJson: String)

/** A marker publishes a candidate. Unmarked candidates are never recoverable. */
data class SnapshotCommitMarker(
    val revision: Long,
    val parentRevision: Long?,
    val payloadSha256: String,
    val payloadByteLength: Long,
    val committedAtEpochMillis: Long,
)

/** Implement with immutable Telegram messages for candidates and markers. */
interface SnapshotStore {
    fun writeCandidate(candidate: SnapshotCandidate)
    fun readCandidate(revision: Long): SnapshotCandidate?
    fun writeCommitMarker(marker: SnapshotCommitMarker)
    fun readCommitMarkers(): List<SnapshotCommitMarker>
}

data class RecoveredSnapshot(val manifest: CloudManifest, val marker: SnapshotCommitMarker)
data class SnapshotRecoveryResult(
    val snapshot: RecoveredSnapshot?,
    val rejectedRevisions: Map<Long, String>,
) { val hasSnapshot: Boolean get() = snapshot != null }

class SnapshotRecoveryException(message: String) : IllegalStateException(message)

/** Candidate-first, marker-last publication with newest-valid recovery and fallback. */
class SnapshotRecoveryCoordinator(private val store: SnapshotStore) {
    fun publish(manifest: CloudManifest): SnapshotCommitMarker {
        ManifestValidator.validate(manifest).requireValid()
        val current = recover().snapshot?.manifest
        val expectedParent = current?.revision
        require(manifest.parentRevision == expectedParent) {
            "Snapshot parent ${manifest.parentRevision} does not match current revision $expectedParent"
        }
        if (current != null) require(manifest.revision > current.revision) {
            "New snapshot revision must be greater than current revision"
        }

        val json = CloudManifestJsonCodec.encode(manifest)
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        store.writeCandidate(SnapshotCandidate(manifest.revision, json))

        val persisted = store.readCandidate(manifest.revision)
            ?: throw SnapshotRecoveryException("Candidate ${manifest.revision} was not readable after write")
        if (persisted.revision != manifest.revision || persisted.payloadJson != json) {
            throw SnapshotRecoveryException("Candidate ${manifest.revision} failed read-back verification")
        }
        if (CloudManifestJsonCodec.decode(persisted.payloadJson) != manifest) {
            throw SnapshotRecoveryException("Candidate ${manifest.revision} changed during serialization")
        }

        val marker = SnapshotCommitMarker(
            revision = manifest.revision,
            parentRevision = manifest.parentRevision,
            payloadSha256 = sha256(bytes),
            payloadByteLength = bytes.size.toLong(),
            committedAtEpochMillis = manifest.createdAtEpochMillis,
        )
        // This is the commit point. A failed marker write leaves an ignored candidate.
        store.writeCommitMarker(marker)
        if (store.readCommitMarkers().none { it == marker }) {
            throw SnapshotRecoveryException("Commit marker ${manifest.revision} was not visible after publication")
        }
        return marker
    }

    fun recover(): SnapshotRecoveryResult {
        val rejected = linkedMapOf<Long, String>()
        val markers = try {
            store.readCommitMarkers().sortedWith(
                compareByDescending<SnapshotCommitMarker> { it.revision }
                    .thenByDescending { it.committedAtEpochMillis }
            )
        } catch (error: Exception) {
            return SnapshotRecoveryResult(null, mapOf(-1L to "Unable to read commit markers: ${error.message}"))
        }
        for (marker in markers) {
            val markerError = validateMarker(marker)
            if (markerError != null) {
                rejected[marker.revision] = markerError
                continue
            }
            val candidate = try { store.readCandidate(marker.revision) } catch (error: Exception) {
                rejected[marker.revision] = "Candidate read failed: ${error.message}"; continue
            }
            if (candidate == null) { rejected[marker.revision] = "Committed candidate is missing"; continue }
            if (candidate.revision != marker.revision) {
                rejected[marker.revision] = "Candidate revision does not match commit marker"; continue
            }
            val bytes = candidate.payloadJson.toByteArray(StandardCharsets.UTF_8)
            if (bytes.size.toLong() != marker.payloadByteLength) {
                rejected[marker.revision] = "Candidate byte length does not match commit marker"; continue
            }
            if (!sha256(bytes).equals(marker.payloadSha256, ignoreCase = true)) {
                rejected[marker.revision] = "Candidate SHA-256 does not match commit marker"; continue
            }
            val manifest = try { CloudManifestJsonCodec.decode(candidate.payloadJson) } catch (error: Exception) {
                rejected[marker.revision] = "Candidate manifest is invalid: ${error.message}"; continue
            }
            if (manifest.revision != marker.revision || manifest.parentRevision != marker.parentRevision) {
                rejected[marker.revision] = "Manifest revision lineage does not match commit marker"; continue
            }
            return SnapshotRecoveryResult(RecoveredSnapshot(manifest, marker), rejected)
        }
        return SnapshotRecoveryResult(null, rejected)
    }

    private fun validateMarker(marker: SnapshotCommitMarker): String? {
        if (marker.revision <= 0L) return "Marker revision must be positive"
        if (marker.parentRevision != null &&
            (marker.parentRevision <= 0L || marker.parentRevision >= marker.revision)
        ) return "Marker parent revision is invalid"
        if (!SHA256_PATTERN.matches(marker.payloadSha256)) return "Marker payload SHA-256 is invalid"
        if (marker.payloadByteLength < 0L) return "Marker payload length cannot be negative"
        if (marker.committedAtEpochMillis < 0L) return "Marker timestamp cannot be negative"
        return null
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object { val SHA256_PATTERN = Regex("^[a-fA-F0-9]{64}$") }
}