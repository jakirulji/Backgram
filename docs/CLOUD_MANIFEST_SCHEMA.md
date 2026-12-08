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

## JSON representation\n\n`CloudManifestJsonCodec.encode` validates before writing deterministic JSON in model-field order. `decode` uses strict JSON parsing, rejects unknown object keys and incorrect types, and validates the decoded manifest before returning it. Integer fields must be exact base-10 integers that fit their declared Kotlin type; fractional values, exponent notation, and overflow are rejected. Nullable fields are emitted explicitly as JSON `null`. Unknown future versions and older versions without a registered migration fail with `UnsupportedManifestSchemaException`; they are never silently interpreted as v1.\n\n## Commit and recovery contract

Future persistence must write a candidate snapshot and its payload completely before publishing a commit marker. A reader should select the newest fully valid committed snapshot and fall back to the previous known-good revision if a candidate is incomplete or corrupt. Do not mutate the only known-good snapshot in place.

## Current implementation boundary

Versioned Kotlin data models, structural validation, and a deterministic schema-v1 JSON codec are implemented. The codec preserves nulls and Unicode, requires exact integer values within Kotlin numeric ranges, rejects unknown fields and malformed structures, and explicitly rejects unsupported schema versions. No older schema version currently exists to migrate. Telegram snapshot storage, journal replay, and multi-device conflict reconciliation are not implemented yet.
