# Durable journal storage

Backgram now has a file-backed durable journal adapter. Each immutable journal entry is stored in a separate revision-named JSON file under an app-private directory.

## Guarantees
- Identical repeated appends are idempotent; conflicting entry IDs and occupied revisions are rejected.
- Writes use a temporary file, flush with fsync, and publish with same-directory atomic rename where supported.
- An in-process mutex and OS file lock serialize access.
- Reads validate every entry and its filename. Corruption fails closed instead of silently dropping changes.
- Entries are returned in revision order.

## Android integration
Construct `FileDurableJournalStore(File(context.filesDir, "backgram/journal"))` from an application context. This survives process death and app restarts, but Android removes it when the app is uninstalled or app data is cleared. It is local durable storage, not cloud backup.

## Compaction safety
Use `VerifiedJournalCompactor`, not direct compaction in production flows. It first recovers the exact committed snapshot revision through `SnapshotRecoveryCoordinator`; only then does it remove journal entries covered by that snapshot. A missing or failed snapshot leaves the journal untouched.

## Remaining integration
This adapter is not connected to Telegram yet. It does not encrypt metadata, synchronize across devices, or protect against device loss/uninstall. Client-side encryption and the Telegram-backed storage adapter remain separate work.