# Backgram implementation status

Last updated: 2026-12-14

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
- [x] Initial Telegram message-backed journal adapter with chunked immutable payloads, commit records, read-back verification, and compaction watermarks (not compiled/device-tested; cross-device concurrent append is not transactionally serialized)
- [ ] Device-test Telegram journal append/read/idempotent retry/compaction and interrupted multi-part writes
- [ ] Resolve distributed revision-conflict handling before enabling multi-device writes
- [ ] Registered migration path for older schema versions (none exist yet)

## Transfer foundation

- [x] Configurable deterministic chunk-range planner
- [x] Bounded-memory per-chunk and whole-file SHA-256 hashing
- [x] Unit tests authored for chunk-planner boundaries, invalid input, and hash verification
- [ ] Verify current Telegram Free account upload/download limits and safe chunk size using real TDLib behavior
- [x] Telegram media upload/download adapter through TDLib
- [x] Resumable, idempotent chunk transfer with persisted checkpoints
- [x] Whole-file reconstruction and integrity verification before destination write
- [x] Reconcile orphaned upload chunks from recent Telegram history using exact file/chunk/SHA-256 markers (bounded scan)
- [x] Automatically enqueue uploads/downloads in a network-constrained foreground WorkManager worker
- [x] Recover interrupted worker sessions and distinguish Android/system pauses from explicit user cancellation
- [ ] Device-test long-running foreground transfers, network-loss pause/resume, force-stop recovery, and notification/cancel behavior

## Synchronization and file manager

- [x] Basic virtual top-level folder creation UI backed by Telegram journal events
- [ ] Local file browsing through SAF/MediaStore
- [ ] Virtual folder tree UI
- [ ] Room database integration
- [x] Two-way sync inventory, SHA-256 comparison, path reconciliation, and safe conflict classification
- [ ] Apply sync actions (resumable local-to-cloud uploads and cloud-to-local downloads)
- [ ] Persist shared baseline after successful transfer on both sides
- [ ] Conflict-resolution UI and safe tombstone propagation
- [x] WorkManager transfer queue and foreground transfer UX (CI-compiled; physical-device validation pending)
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
- TDLib Android dependency: `io.github.tdlib-android:core:0.1.3`

## Engineering notes

Background transfers use a unique WorkManager request per transfer ID with a connected-network constraint and a foreground `dataSync` notification. The worker shares the process-wide TDLib manager, monitors the durable transfer session, and retries paused/failed work. If Android stops the worker because constraints change, the transfer is checkpoint-paused rather than marked user-cancelled. Actual Android-version foreground-service limits, OEM battery management, large-file runtime, and force-stop behavior still require physical-device validation.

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


## Telegram journal storage implementation update (2026-12-10)

Added `TdLibManifestJournalStore`, an initial Telegram message-backed implementation of `ManifestJournalStore`:

- Journal JSON is Base64-encoded and split into bounded message parts with entry ID, revision, part index/count, and SHA-256 metadata.
- A separate commit record makes an entry visible only after all payload parts have been published.
- Reads reassemble committed entries, validate payload hashes and metadata, reject conflicting duplicate parts/revisions, and return entries above the latest compaction watermark.
- Compaction writes a verified-snapshot watermark record instead of deleting Telegram messages, preserving recoverability and audit history.
- Append performs read-before-write conflict checks and read-back verification; identical retries are accepted.

**Critical limitations:** this adapter has not been Gradle-compiled or device-tested. Telegram does not provide a transaction or compare-and-swap primitive for this protocol; concurrent appends from two devices can race on the same revision. The implementation detects conflicting committed revisions and fails closed, but it does not yet provide distributed serialization. It is not wired into a user-facing file/folder mutation flow, and the snapshot/journal stores still need an end-to-end recovery test. Do not rely on this for valuable data yet.


## Telegram journal and virtual-folder integration update (2026-12-11)

- Connected TdLibManifestJournalStore to the cloud-catalogue restore path. Recovery now replays committed Telegram journal events over the newest valid committed snapshot.
- Added top-level virtual-folder creation in the app. Folder creation is persisted as an immutable UPSERT_FOLDER journal event and read back through journal replay.
- Added automatic snapshot checkpointing when the active journal reaches 100 events. The checkpoint is published and verified before a Telegram compaction watermark is written; old Telegram messages are retained rather than deleted.
- Added folder and journal-event status to the cloud catalogue UI.

**Still incomplete and unverified:** no Gradle compilation has been run; no Telegram journal or folder operation has been exercised on a device; there is no distributed transaction/lease for simultaneous writes from multiple devices; actual SAF file browsing, upload/download, resumable transfers, two-way sync, conflict resolution, encryption of user file contents, and second-device end-to-end restore remain unfinished. Do not use this build as the sole copy of important files.


## Android SAF file-staging milestone (2026-12-11)

- [x] Added Android Storage Access Framework document picker using the system document provider.
- [x] Added bounded-memory, 64 KiB-buffer staging from the selected URI into app-private cache.
- [x] Calculate SHA-256 during the same copy pass and retain original display name/MIME type/size.
- [x] Keep the original source file untouched; staging failures clean up partial temporary files.
- [x] Expose staged-file details and clear-staged-copy action in the cloud catalogue UI.

**Current boundary:** this is local preparation only. The staged file has not been sent to Telegram, no CloudFile journal event is written, and no cloud download/reconstruction exists yet. Staged copies are temporary cache data and can be removed by Android under storage pressure. Next: TDLib document upload, persist Telegram message/file references only after upload confirmation, then download and verify. Chunked transfer must use a verified Telegram Free limit rather than a guessed constant.


## Android shared-storage permission groundwork (2026-12-11)

- [x] Declared `MANAGE_EXTERNAL_STORAGE` for the full file-manager workflow on Android 11+.
- [x] Added a user-initiated system Settings flow to grant/review Backgram's All files access.
- [x] Added legacy READ/WRITE external-storage declarations for older Android releases.
- [x] UI reflects the Android 11+ special access state after returning from Settings.

**Important:** declaring/requesting this permission does not itself implement a filesystem browser. Directory listing and file operations are the next file-manager layer. Android protected app-data areas remain restricted. Google Play distribution also has strict eligibility rules for All files access; sideload distribution is not subject to Play review but still follows Android platform restrictions.


## Read-only device file browser milestone (2026-12-11)

- [x] Added a shared-storage browser rooted at the device's primary shared-storage directory.
- [x] Added folder navigation, back-to-parent navigation, root shortcut, refresh, and current-folder name filtering.
- [x] Lists directories before files and shows basic file type/size metadata.
- [x] Directory listing runs on an IO dispatcher; the browser does not recursively scan the device.
- [x] Rejects child entries whose canonical parent is not the current directory to avoid following symlink escapes.
- [x] Added explicit legacy runtime permission requests for Android 8–10; Android 11+ continues to use the All files access Settings flow.
- [x] Added a scrollable main screen so the browser remains reachable alongside Telegram setup.

**Current boundary:** this is a read-only first browser slice. File opening, multi-select, copy/move, rename, delete, create-folder, sorting controls, media categories, SAF fallback refinements, and external SD-card roots are not implemented. Android protected app-data folders remain restricted. API 29 scoped-storage behavior is intentionally not described as unrestricted access. CI is running for this change; no APK has been generated and no physical-device browser test has been performed.


## Local multi-selection and folder creation milestone (2026-12-11)

- [x] Long-press any listed file or folder to enter/toggle multi-selection.
- [x] Tap additional items to add/remove them while selection mode is active.
- [x] Added Select all for the currently visible list and Clear selection.
- [x] Added in-place folder creation in the current directory.
- [x] Validates folder names, rejects dot segments, path separators, control characters, and names over 255 characters.
- [x] Confirms the target remains a direct child of the current directory and refuses to overwrite existing items.
- [x] Refreshes the visible listing after successful creation.

**Current boundary:** selection is groundwork only; bulk copy/move/delete and per-item actions are not implemented. The file browser remains read-only apart from creating directories. This change is awaiting CI and has not been device-tested.


## Local file operations milestone (2026-12-11)

- [x] Added file opening through Android ACTION_VIEW using a non-exported AndroidX FileProvider and temporary read-URI grants.
- [x] Added same-folder file rename with filename validation, canonical-parent checks, and no-overwrite behavior.
- [x] Added same-folder file copy with no-overwrite naming and background IO.
- [x] Added multi-selection Move to an existing destination folder inside primary shared storage. It rejects path escapes, moving a folder into itself/descendants, and destination collisions; a failed batch attempts rollback.
- [x] Added confirmation-based reversible delete: selected items are renamed to hidden Backgram trash entries in their original folders; the browser hides those entries and exposes Undo. This is not permanent deletion.
- [x] File operations avoid deleting the original during ordinary copy and do not overwrite existing destinations.

**Limitations and validation:** Move uses same-filesystem rename semantics and may fail safely on unsupported filesystem boundaries; batch rollback is best-effort. Trash records are persisted in app-private SharedPreferences before the filesystem rename and reconciled on startup, allowing restore after app restart. Restore-all and explicitly confirmed permanent emptying are available; there is no automatic expiry policy or per-item restore yet. Bulk file/folder copy uses bounded-memory streaming, hidden staging paths, no-overwrite publication, and rejects symbolic links/path escapes; interrupted copies may leave hidden staging entries that require future cleanup. External SD-card roots, Android protected app-data folders, SAF fallback for restricted locations, progress/cancellation for long copies, and device-level validation remain outstanding. No APK was generated.

## Durable trash, bulk copy, and folder rename update (2026-12-11)

- [x] Added an app-private durable trash index with a pre-rename recovery record and startup reconciliation.
- [x] Restoring trashed items remains available after process/app restart; conflicting original names are never overwritten.
- [x] Added explicit permanent Empty Trash confirmation; no automatic expiry or silent purge is performed.
- [x] Added bulk copy for selected files and folders to an existing shared-storage destination.
- [x] Copies stream with a fixed 64 KiB buffer, stage under a hidden sibling name, sync file output, and publish by final rename only after success.
- [x] Rejects copy path escapes, symbolic links, copying a folder into itself/descendants, and destination overwrites.
- [x] Added folder rename using the same path/name validation and no-overwrite behavior as file rename.

**Remaining caveats:** Trash is indexed in app-private SharedPreferences, not a database; it is durable across ordinary app restarts but not designed for external edits to hidden trash paths. Restore is currently Restore All rather than individual restore. Permanent deletion is recursive and irreversible after explicit confirmation. Large copies have no progress/cancel UI; a force-stop during copy can leave hidden .backgram-copy-* staging data. No physical-device testing or APK build has been performed.


## Two-way sync analysis milestone (2026-12-14)

- Added a bounded-memory local inventory scanner with SHA-256 hashing, canonical-root checks, symlink exclusion, Backgram staging/trash exclusion, and Android/data + Android/obb exclusion.
- Added cloud virtual-path reconstruction from folder parent IDs and a deterministic reconciliation planner.
- Classifies local-only uploads, cloud-only downloads, one-sided changes (when a common baseline exists), simultaneous changes, duplicate cloud paths, changed cloud identity, and missing-side cases.
- Missing files are never interpreted as delete commands. Conflicts and missing-side cases remain review-only.
- Added an atomic device-local baseline store and unit tests for baseline persistence and reconciliation classification.
- Added a Sync Center preview panel to analyze the current shared-storage root against the restored Telegram catalogue.

**Important boundary:** this milestone is the analysis/reconciliation layer only. It does not yet execute the upload/download plan, persist a new baseline after successful transfer, or propagate deletes. Automatic apply remains disabled until the existing transfer APIs are safely adapted for stable cloud IDs, folder destinations, and crash-safe baseline commits. First-run same-path files with different hashes are deliberately flagged as conflicts. Physical-device scan performance and SAF/Android storage behavior still require testing.
