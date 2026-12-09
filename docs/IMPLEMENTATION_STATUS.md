# Backgram implementation status

Last updated: 2026-12-09

APK builds are manual-only via GitHub Actions `workflow_dispatch`. Commits do not create artifacts. Do not dispatch a build unless the user explicitly asks for an APK.

## Project foundation

- [x] Kotlin Android application module and Jetpack Compose entry screen
- [x] Android manifest and Internet permission
- [x] Gradle configuration and manual-only CI workflow
- [x] TDLib Android AAR/JNI integration
- [x] Encrypted app-private TDLib database key using Android Keystore AES-GCM
- [x] Native TDLib authorization state handling
- [x] Phone, code, 2-step password, email, email-code, registration, and other-device authorization UI
- [x] Real Telegram login confirmed by the user on a physical device
- [ ] Verify TDLib session restoration after force-stop/relaunch and verify logout/re-login
- [ ] Reproducible Gradle Wrapper scripts and wrapper JAR
- [ ] First verified APK build (only when explicitly requested)

## Telegram cloud container

- [x] Create one standard supergroup (not a broadcast channel) through TDLib
- [x] Use one fixed Backgram Cloud group title and disable message auto-delete
- [x] Save the created chat ID/title locally and validate the saved chat with TDLib on app restart
- [x] Prevent repeated group creation while a saved group lookup or creation is in progress
- [x] Search the signed-in Telegram account for an existing exact-title Backgram Cloud supergroup on a fresh installation
- [x] Persist a uniquely matched discovered group ID locally; refuse ambiguous multiple matches
- [ ] Device-test private-group creation with the user's Telegram account
- [ ] Device-test discovery on a second install using the same Telegram account
- [ ] Validate group permissions, ownership/admin rights, and continued accessibility
- [ ] Handle deleted, migrated, or inaccessible cloud groups with a recovery flow

**Current limitation:** cross-install discovery is implemented using TDLib's server-side chat search for the exact title `Backgram Cloud`, followed by chat-type and exact-title validation. It has not yet been verified on a second installation. The group reference is still cached locally after discovery. No files or manifest data are uploaded yet.

## Cloud manifest and recovery

- [x] Versioned cloud manifest data model (schema v1)
- [x] Deterministic schema-v1 JSON encoding/decoding with strict field/type/integer validation
- [x] Structural manifest validation for folders, files, chunks, and Telegram references
- [x] Candidate-first snapshot publication with read-back verification and commit-marker-last protocol
- [x] Recovery validates committed candidates and falls back to the newest previous valid snapshot
- [x] Incremental journal model and deterministic revision-ordered replay with idempotency and gap detection
- [x] Strict journal JSON codec and append-only storage contract
- [x] File-backed durable journal adapter with fsynced staged writes, locking, corruption detection, and idempotent append
- [x] Compaction gate verifies the exact committed snapshot before deleting covered local journal entries
- [x] Telegram message-backed snapshot candidate publication and retrieval adapter (chunked text records, Base64 payload, SHA-256 verification)
- [x] Telegram-backed commit-marker publication and discovery
- [x] App action to restore the latest valid cloud snapshot or initialize revision 1 when no committed snapshot exists
- [ ] Device-test Telegram snapshot publish/read-back/recovery and second-device restore
- [ ] Telegram-backed journal discovery and cloud persistence
- [ ] Registered migration path for older schema versions (none exist yet)

## Transfer foundation

- [x] Configurable deterministic chunk-range planner
- [x] Bounded-memory per-chunk and whole-file SHA-256 hashing
- [x] Unit tests authored for chunk-planner boundaries, invalid input, and hash verification
- [ ] Verify current Telegram Free account upload/download limits and safe chunk size using real TDLib behavior
- [ ] Telegram media upload/download adapter
- [ ] Resumable, idempotent chunk transfer with persisted checkpoints
- [ ] Whole-file reconstruction and integrity verification on device

## Synchronization and file manager

- [ ] Local file browsing through SAF/MediaStore
- [ ] Virtual folder tree UI
- [ ] Room database integration
- [ ] Two-way sync engine and conflict handling
- [ ] WorkManager transfer queue and foreground transfer UX
- [ ] Restore catalogue on a second device using the same Telegram account

## Security and release

- [ ] Decide and implement client-side encryption and recovery-key UX
- [ ] Cloud manifest authenticity/integrity protection
- [ ] Safe deletion policy (cloud-retain default until user confirms otherwise)
- [ ] Permission, privacy, and data-retention explanations
- [ ] End-to-end device testing and release verification

## Current development configuration

- Application ID: `com.backgram.app` (provisional; confirm before public release)
- minSdk: 26
- compileSdk / targetSdk: 37
- Java toolchain: 17
- Android Gradle Plugin: 9.4.0
- Gradle distribution: 9.6.0
- TDLib Android dependency: `io.github.tdlib-android:core:0.1.1`

## Engineering notes

TDLib is asynchronous and authorization is driven by `updateAuthorizationState`. Login codes and 2-step passwords are entered by the user in Backgram; the app must not scrape Telegram notifications or SMS.

The current cloud-group setup creates a non-broadcast supergroup and stores its chat ID locally. A Telegram login alone does not yet restore the group reference after reinstall; discovery/recovery must be implemented before the cloud container can be considered recoverable.

No API credentials, authentication codes, 2-step passwords, or signing keys belong in source control.

See `PROJECT_PLAN.md` for product decisions, sync design, chunking, recovery, and release criteria.


## Telegram snapshot storage implementation update (2026-12-09)

Added `TdLibSnapshotStore`, a message-backed implementation of the existing `SnapshotStore` contract:

- Snapshot candidate JSON is UTF-8 encoded, Base64 encoded, and split into conservative 2,400-character message parts with revision/index/count/SHA-256 metadata.
- Commit markers are separate versioned Backgram messages. The existing `SnapshotRecoveryCoordinator` retains candidate-first publication, read-back verification, marker-last commit, and newest-valid fallback.
- Telegram history is paged through TDLib and only messages with the Backgram snapshot prefix are parsed.
- The app now exposes an explicit Initialize / Restore Cloud Catalogue action. It restores a committed snapshot if present, otherwise creates an empty revision-1 catalogue.
- Blocking storage operations run on a dedicated worker thread, not the Android main thread.

**Not yet verified:** this code has not been Gradle-compiled or exercised against the user's Telegram group. Second-device recovery, Telegram message-length behavior, long-history pagination, timeout/flood-wait handling, and the TDLib generated API compatibility still require build and device tests. The journal is still local-only; file bytes are not uploaded. Do not treat cloud storage as production-ready.
