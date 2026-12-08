# Backgram Cloud Manifest — schema v1

## Purpose

The manifest is Backgram’s logical catalogue. Telegram messages hold uploaded chunk bytes; this manifest maps those messages back to logical files and virtual folders. Telegram chat ordering and filenames are not treated as the source of truth.

## Snapshot model

- `schemaVersion`: format version; current value is `1`.
- `revision`: monotonically increasing positive snapshot revision.
- `parentRevision`: previous revision, or `null` for the initial snapshot.
- `createdAtEpochMillis`: UTC epoch milliseconds.
- `folders`: stable folder records with optional parent folder IDs.
- `files`: stable logical file records with optional parent folder IDs.

## File and chunk mapping

Each file record stores its stable ID, parent folder, display name, optional MIME type, original byte size, whole-file SHA-256, modification time, and ordered chunk list.

Each chunk stores:

- zero-based contiguous index;
- byte offset in the original file;
- positive byte length;
- SHA-256 of the exact chunk bytes;
- Telegram message ID and Telegram file ID needed to locate the uploaded payload.

The sum of chunk sizes must equal the original file size. Chunk offsets must be contiguous from zero. Empty files have no chunks and use the standard SHA-256 of the empty byte sequence.

## Validation rules

`ManifestValidator` currently checks schema version, revision ordering, unique record IDs, safe single-component names, valid folder references, folder cycles, non-negative timestamps and sizes, SHA-256 formatting, chunk ordering and offsets, Telegram references, and exact file-size coverage.

Validation is structural. It does not contact Telegram, prove that a message still exists, or re-hash downloaded content. Those checks belong to the Telegram adapter and transfer engine.

## JSON representation

`CloudManifestJsonCodec.encode` validates before writing deterministic JSON in model-field order. `decode` uses strict JSON parsing, rejects unknown object keys and incorrect types, and validates the decoded manifest before returning it. Integer fields must be exact base-10 integers that fit their declared Kotlin type; fractional values, exponent notation, and overflow are rejected. Nullable fields are emitted explicitly as JSON `null`. Unknown future versions and older versions without a registered migration fail with `UnsupportedManifestSchemaException`; they are never silently interpreted as v1.

## Commit and recovery contract

`SnapshotRecoveryCoordinator` writes an immutable candidate first, reads it back, checks exact payload equality, decodes and validates it, then publishes a separate commit marker as the commit point. Recovery scans markers newest-first and verifies marker fields, candidate revision, UTF-8 byte length, SHA-256, manifest schema, and revision lineage. Missing, corrupt, truncated, or uncommitted candidates are skipped; the newest earlier valid committed snapshot is returned. Never overwrite the only known-good snapshot in place. The `SnapshotStore` adapter must provide immutable candidate/marker records and read-after-write visibility. The Android app-private implementation is `FileSnapshotStore`; construct it with `File(context.filesDir, "manifest-snapshots")`. It stores candidates and commit markers separately by revision, publishes each through a synced temporary file and same-directory rename, verifies read-back, accepts identical retries, and rejects conflicting rewrites. Corrupt records fail closed. It is process-local and must not be shared across Android processes; Telegram-backed persistence is still pending.

## Current implementation boundary

Versioned Kotlin data models, structural validation, a deterministic schema-v1 JSON codec, and a storage-agnostic two-phase snapshot recovery coordinator are implemented. Unit tests cover candidate-before-marker ordering, read-back failure, marker-write failure, uncommitted candidates, corrupt-newest fallback, stale parents, and malformed markers. The Telegram `SnapshotStore` adapter, actual Telegram persistence, journal replay, and multi-device conflict reconciliation are not implemented yet.

## Incremental journal and replay

`ManifestJournalEntry` records one immutable change with a unique entry ID, base revision, next revision, timestamp, operation type, target ID, and an optional folder or file payload. `ManifestJournalReplayer` orders entries by revision, rejects conflicting duplicate IDs or multiple entries claiming the same revision, requires a contiguous base-to-next revision chain, and validates the manifest after every applied change. Entries at or below the snapshot revision are treated as already included and skipped, making replay safe when a client retries an already-covered journal range.

Supported operations are folder upsert/delete and file upsert/delete. Rename and move are represented as upserts of the same stable ID with updated name or parent ID. Folder deletion is refused while child folders or files remain; callers must explicitly move or delete children first. Delete operations remove the record from the materialized manifest; a durable journal store must retain the immutable delete entry as the tombstone until compaction policy safely covers it with a later snapshot.

`ManifestJournalJsonCodec` now encodes entries deterministically and rejects unknown fields, wrong types, non-integer numeric forms, unsupported operation names, and invalid operation/payload combinations. `ManifestJournalStore` defines the durable append-only storage boundary: identical retries must be idempotent, conflicting IDs/revisions must fail, and entries must remain retained until a verified compaction protocol covers them. `ManifestJournalCompactor` replays retained events, publishes a candidate-first/marker-last snapshot, verifies that recovery returns the exact snapshot and marker, and only then calls `compactThrough`. A failed or unverifiable snapshot leaves journal entries untouched. The interface now has a concrete Android internal-files adapter, `FileManifestJournalStore`. Construct it with `File(context.filesDir, "manifest-journal")`. Each event is stored as an immutable JSON record named from its revision and a SHA-256 digest of its entry ID, preventing path traversal and filename collisions from arbitrary IDs. Appends are serialized within the process, written to a temporary file, flushed and `fsync`ed, atomically renamed into the active directory, and read back for verification. Identical retries are idempotent; conflicting entry IDs or occupied revisions fail closed. Reads reject corrupt records rather than silently skipping them. Compaction requires a matching snapshot commit marker and moves covered records into an archive directory instead of destroying them; archived records remain available for collision checks and idempotent retries. The adapter is process-local (the app must not open the same journal directory from multiple processes); archive retention policy and Telegram-backed storage remain future work. Telegram discovery/retrieval and multi-device conflict resolution remain pending.

## Local durable recovery wiring

`LocalManifestStorage` composes `FileSnapshotStore`, `FileManifestJournalStore`, `SnapshotRecoveryCoordinator`, and `ManifestJournalCompactor` into one app-private recovery path. Construct it with Android `context.filesDir`. Call `initialize(initialManifest)` once, then use `append(entry)` for new catalogue operations and `recover()` after process restart. Recovery loads the newest valid committed snapshot and replays retained journal entries. `compact()` publishes and verifies a new snapshot before the journal adapter archives covered events. The implementation and tests are authored but have not been built or executed; this local adapter is not yet connected to the app UI, upload pipeline, or Telegram.
