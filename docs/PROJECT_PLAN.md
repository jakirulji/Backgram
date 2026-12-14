# Backgram — Project Plan

> **Product:** Backgram  
> **Tagline (working):** Your files. One Telegram-backed space.  
> **Status:** TDLib login verified by the user; initial private cloud-group setup implemented (device validation pending)  
> **Repository:** https://github.com/jakirulji/Backgram  
> **Initial target:** Android, Telegram Free accounts  
> **Document purpose:** Single source of truth for product scope, architecture, engineering decisions, risks, and delivery milestones.

---

## 1. Product vision

Backgram is an Android-first file manager with a Telegram-backed cloud storage layer. It lets a user browse and manage local files, synchronize selected content to a private Telegram group, and restore the logical folder structure on another device after signing in to the same Telegram account.

Telegram is the transport and storage substrate; Backgram is responsible for the file-management experience, metadata, integrity, synchronization, and recovery.

Backgram must not present Telegram as a purpose-built object-storage service or promise unlimited, permanent, or uninterrupted storage. The product must work within Telegram's current terms, API limits, file-size limits, rate limits, and account restrictions.

### Product principles

1. **User owns the file structure:** folders and subfolders are represented by Backgram metadata, not by Telegram's chat UI.
2. **One logical file:** chunked transport must be invisible to ordinary file browsing and download workflows.
3. **Recoverable by design:** reinstalling the app or moving to another phone must not destroy the cloud catalogue.
4. **Integrity before convenience:** verify chunks and reconstructed files; never silently accept corrupted content.
5. **Safe synchronization:** no silent destructive action and no blind last-writer-wins conflict handling.
6. **Bounded resource use:** large files are streamed with bounded memory, resumable transfers, and checkpoints.
7. **Honest reliability:** background work is best-effort under Android and OEM restrictions; show queue and failure states clearly.
8. **Security by design:** private group membership is not equivalent to end-to-end encryption.

---

## 2. Confirmed product decisions

The following decisions are confirmed and should be treated as baseline requirements unless the owner explicitly changes them.

| Area | Confirmed decision |
|---|---|
| Product identity | New, standalone app named **Backgram**; separate from AUREON and other projects |
| Repository | `jakirulji/Backgram` |
| Platform | Android first |
| Cloud provider | Telegram |
| Initial account tier | Telegram Free accounts |
| Future tier | Telegram Premium may be supported later |
| Telegram integration | TDLib / MTProto direction; do not build the product around the Bot API |
| Cloud topology | One central private Telegram group/supergroup, not one group per folder |
| Folder model | Virtual folder and subfolder tree maintained by Backgram metadata |
| Sync | Two-way local ↔ Telegram cloud synchronization |
| Large files | Split into multiple Telegram-uploadable chunks; represent and restore as one logical file |
| User experience | Full file manager, not merely an upload screen |
| Preferred Android stack | Kotlin + Jetpack Compose |
| Local database | Room |
| Background scheduling | WorkManager, with foreground execution where Android policy requires it |
| Integrity | SHA-256 checksums for chunks and complete files |
| Memory model | Streaming I/O and bounded buffers; never load a multi-GB file fully into RAM |
| Security direction | Client-side encryption is part of the intended architecture; exact key and recovery UX remains an open decision |

---

## 3. Goals and non-goals

### Goals

- Browse local storage through Android-supported access mechanisms.
- Create, rename, move, copy, and delete local files and folders where permissions allow.
- Browse the Backgram cloud catalogue as a virtual folder tree.
- Upload and download files with progress, pause/resume, retry, and integrity verification.
- Split files into chunks compatible with the currently verified Telegram Free upload constraints.
- Reassemble downloaded chunks into the original file bytes.
- Synchronize local and cloud changes with explicit conflict handling.
- Restore the catalogue after reinstall or on a second device using the same Telegram account and the recovery process.
- Provide category views, search, previews, transfer queue, and clear error states.
- Keep the architecture configurable so Premium-related limits can be introduced later without changing existing logical file records.

### Non-goals for the initial release

- Replacing Google Drive, Dropbox, S3, or a dedicated object-storage backend.
- Guaranteeing unlimited storage, permanent retention, or uninterrupted background transfers.
- Bypassing Telegram's terms, API controls, rate limits, or account restrictions.
- Treating ordinary Telegram groups as Secret Chats or claiming they provide end-to-end encryption.
- Unrestricted access to every Android system directory. Android scoped storage, SAF, and MediaStore rules apply.
- Multi-user collaborative editing or enterprise team storage.
- Windows desktop client in the initial Android milestone.

---

## 4. Primary user workflows

### 4.1 First-time setup

1. Install Backgram and review the permissions and security explanation.
2. Enter the phone number and follow TDLib's native authentication state flow.
3. Prefer a verification code delivered by Telegram to an already-authorized Telegram session when Telegram offers that delivery type. The user manually enters that code in Backgram.
4. If Telegram offers another delivery method (such as SMS or a supported fallback), present only the method(s) returned by Telegram and let the user choose where the API permits.
5. Handle any required 2-step verification password through TDLib's supported flow; never store or log the password, login code, or session secrets.
6. Establish the authorized Telegram session and validate the account.
7. Create or select the one central private group/supergroup used by Backgram.
8. Validate that the account and group are accessible and usable for the required operations.
9. Initialize a versioned cloud manifest and local Room database.
10. Let the user choose the local folders/files to include in synchronization.

**Login delivery requirement:** Backgram must use TDLib's native authorization API and its returned authentication-code type. Telegram may deliver the code inside an already logged-in Telegram app (for example, an existing mobile or desktop session). This is the preferred path when Telegram selects/offers it, but Backgram cannot force Telegram to use in-app delivery on every login. Do not build a fake Telegram notification, scrape another app's messages, or request notification/SMS-reading permissions to auto-capture codes. The user should manually enter the code in Backgram. Provide clear resend/change-delivery actions only when TDLib reports them as available.

The app must explain why Telegram access is required and what content is stored in the private group. Never ask the user to paste their Telegram password or login code into an untrusted field.

### 4.2 Upload

1. User selects a file or folder.
2. Backgram scans supported content and creates stable file/folder IDs.
3. The sync engine compares local state with the cloud manifest.
4. The chunk planner calculates chunk boundaries using the currently verified account-tier limit and a safety margin.
5. The transfer engine streams each chunk, uploads it, and records the Telegram message/file reference.
6. Backgram verifies available metadata and checksums.
7. A new manifest revision is committed only after all required chunks are confirmed.
8. The UI reports completion, partial failure, or a resumable state.

Do not publish a manifest entry as complete while required chunks are missing.

### 4.3 Download and reconstruction

1. User opens a virtual cloud folder and selects a logical file.
2. Backgram reads the file's chunk manifest.
3. The transfer engine downloads chunks to temporary staging files.
4. Each chunk is checked against its expected size and checksum.
5. Chunks are assembled in order into a temporary output file.
6. The complete file is checked against its whole-file SHA-256 and expected size.
7. Only after verification does Backgram atomically move the output into the selected destination where the platform permits.
8. Temporary data is cleaned up safely; resumable checkpoints are retained when appropriate.

### 4.4 Reinstall / new-device recovery

1. Install Backgram on the new or reinstalled device.
2. Sign in to the same Telegram account.
3. Locate and validate the central Backgram group.
4. Fetch the latest complete, valid manifest snapshot and replay subsequent journal entries.
5. Rebuild the virtual folder tree and file index.
6. If client-side encryption is enabled, unlock the catalogue and files using the documented recovery mechanism.
7. Download file content on demand; the cloud catalogue can be restored without downloading every file.

A Telegram login alone cannot decrypt client-side encrypted data if the encryption key has been lost. Key recovery is therefore a release-blocking design decision.

### 4.5 Two-way synchronization

The sync engine compares three states where possible: last-known synchronized state, current local state, and current cloud state. It classifies changes as local-only, cloud-only, same-change, or conflict.

Never silently overwrite a newer or divergent copy. When a conflict cannot be safely resolved automatically, preserve both versions and ask the user to choose.

---

## 5. Telegram integration architecture

### 5.1 Telegram login and verification-code delivery

The login experience must follow Telegram's native TDLib authorization flow.

- The user enters their Telegram phone number in Backgram.
- Backgram requests authorization through TDLib and observes the authentication state returned by TDLib.
- When Telegram selects/offers delivery through an already-authorized Telegram session, the verification code is delivered to the user's existing Telegram app/session. This is the preferred experience.
- The user manually enters the received code in Backgram.
- If Telegram returns a different supported delivery type or offers a fallback, Backgram must display the available option(s) rather than assuming in-app delivery or hardcoding SMS.
- Handle resend, next delivery method, expiration, invalid code, flood-wait, and 2-step verification states using TDLib's returned state and supported methods.
- Do not scrape Telegram notifications/messages or request notification/SMS permissions merely to auto-read authentication codes.
- Never log, analytics-track, or persist login codes, 2-step verification passwords, or raw authentication secrets.
- Persist the authorized TDLib session only through the supported secure session mechanism; logout must revoke/clear local session data appropriately.

**Important limitation:** Telegram controls which code-delivery method is available for a given login attempt. Backgram can prefer and correctly support Telegram in-app code delivery when returned by Telegram, but cannot guarantee that Telegram will always send the code to an existing session.

### 5.2 Integration approach

Use TDLib / MTProto rather than the Telegram Bot API as the core account integration. The exact TDLib version, Android packaging strategy, authentication flow, and supported methods must be validated in a technical spike before committing to implementation.

Telegram API and TDLib behavior can change. All limits must be treated as runtime/configuration constraints, not permanent constants copied into code.

### 5.3 Central group model

- Use one private group/supergroup as the Backgram cloud container.
- Each uploaded chunk is stored as a Telegram message/media object.
- Backgram metadata maps a logical file and its chunk sequence to Telegram message/file references.
- Folder structure exists in Backgram's manifest, not as a set of Telegram groups.
- Group identity and ownership/permissions must be validated on every device.
- The app should detect when the group is unavailable, deleted, migrated, or inaccessible and provide a recovery path.

A channel may offer different posting and membership semantics, but the current product requirement is a group. Do not silently change this topology. Revisit only if a technical or policy constraint makes the group model infeasible.

### 5.4 Telegram constraints

Before implementation and before release, verify the current official Telegram documentation and actual TDLib behavior for:

- Maximum upload size by account tier and API path.
- Maximum download size and file reference behavior.
- Rate limits, flood-wait handling, and concurrent transfer limits.
- Media upload and download semantics.
- Message and group history behavior.
- Group migration and identifier changes.
- Session persistence, logout, and authorization lifecycle.
- Telegram API terms, developer requirements, and user-account restrictions.

Chunk size must be lower than the verified current limit, with a configurable safety margin. Do not hardcode a guessed limit or assume Premium behavior is identical to Free.

### 5.5 Chunking strategy

Each logical file has a stable ID and a chunk manifest. Chunk records should include:

- Logical file ID.
- Chunk index and total chunk count.
- Byte offset and exact byte length.
- SHA-256 checksum.
- Telegram message ID and the necessary file reference metadata.
- Upload status and retry/checkpoint information.
- Format/schema version.

Chunk sizes should be configurable per account tier and Telegram capability. The chunk planner must avoid excessive tiny chunks while staying safely below the verified upload cap.

### 5.6 Resumability and idempotency

- Persist transfer state before and after each meaningful operation.
- Use stable operation IDs so retrying does not create uncontrolled duplicate logical files.
- Record confirmed Telegram message references as soon as they are available.
- Resume from the last verified chunk after process death or network loss.
- Detect duplicate chunk uploads and reconcile them without corrupting the logical file.
- Handle flood-wait and transient failures with bounded exponential backoff and server-provided retry timing where available.
- Limit concurrent transfers to protect battery, network, and Telegram account health.

---

## 6. Metadata and manifest design

The manifest is the source of truth for the virtual folder tree and logical file catalogue. It must be versioned, validated, and recoverable.

### 6.1 Core entities

**Folder**
- `folder_id`: globally unique stable ID.
- `parent_folder_id`: nullable for root.
- `name`.
- `created_at`, `updated_at`.
- `revision`.
- `deleted_at` / tombstone state where applicable.

**File**
- `file_id`: globally unique stable ID.
- `parent_folder_id`.
- `display_name`.
- `mime_type`.
- `size_bytes`.
- `modified_at` and Backgram creation/update timestamps.
- `whole_file_sha256`.
- `chunk_count`.
- `content_version`.
- `revision`.
- `encryption_metadata` when encryption is enabled.
- `deleted_at` / tombstone state where applicable.

**Chunk**
- `chunk_id`.
- `file_id`.
- `index`.
- `offset_bytes`.
- `size_bytes`.
- `sha256`.
- Telegram message and file reference metadata.
- Upload/verification state.

**Manifest**
- `schema_version`.
- `manifest_revision`.
- `parent_snapshot_revision`.
- `created_at`.
- `device_id` / writer metadata.
- `folders`, `files`, and relevant tombstones or journal references.
- Integrity checksum and optional signature/authentication metadata.

### 6.2 Snapshot and journal

Use periodic full manifest snapshots plus an append-only change journal (or equivalent versioned event records). A new device should load the latest complete valid snapshot and replay later journal entries.

Do not rely on a single mutable manifest message as the only copy. A partially uploaded or malformed update must not replace the last known-good state.

Manifest updates should use a commit protocol:

1. Write a candidate revision.
2. Validate schema, references, and integrity.
3. Confirm the candidate is fully stored.
4. Publish a commit marker/pointer to the new revision.
5. Retain the previous valid revision until the new one is verified and recoverable.

If Telegram does not provide transactional semantics for the chosen operations, Backgram must implement a safe application-level protocol.

### 6.3 Schema evolution

- Every persisted structure has an explicit schema version.
- Unknown optional fields should be safely ignored where possible.
- Breaking changes require migration logic and backward-compatibility tests.
- Old clients must not overwrite newer manifest formats without an explicit compatibility decision.
- Include test fixtures for migration from each supported schema version.

---

## 7. Two-way sync and conflict policy

### 7.1 Change detection

Use stable IDs and content hashes rather than relying only on filenames or timestamps. A rename is not a new file if the stable ID is unchanged. A file replacement creates a new content version.

### 7.2 Conflict cases

Examples include:
- Same file edited locally and remotely before sync.
- File renamed on one device and moved on another.
- Local deletion while a remote copy is modified.
- Two devices create different files with the same display name.
- A partially uploaded file is visible in an interrupted manifest revision.

### 7.3 Required behavior

- Never use blind last-writer-wins.
- Preserve conflicting versions rather than discarding bytes.
- Use tombstones for deletions so offline devices can learn about them.
- Distinguish a pending deletion from a confirmed deletion.
- Provide a clear conflict-resolution screen with file details and available actions.
- Log sync decisions for diagnosis without exposing file contents or secrets.

### 7.4 Deletion policy — open product decision

The final deletion semantics have not yet been selected. This is a critical decision because local deletion must not accidentally erase the only cloud copy.

Candidate policies:

1. **Cloud-retain default:** deleting a local file removes only the local copy; cloud copy remains.
2. **Mirrored deletion:** deleting on either side eventually deletes both copies, after explicit confirmation and tombstone propagation.
3. **Per-action choice:** user chooses local-only or everywhere when deleting.

Recommended safe initial behavior: cloud-retain by default, with a separate, explicit “Delete everywhere” action. Do not implement irreversible mirrored deletion until the user confirms the policy and recovery behavior.

---

## 8. Android application architecture

### 8.1 Preferred stack

- Language: Kotlin.
- UI: Jetpack Compose with Material 3 foundations and a distinct Backgram design system.
- Architecture: modular, layered, unidirectional UI state flow.
- Local persistence: Room.
- Background scheduling: WorkManager.
- File access: Storage Access Framework (SAF), MediaStore, and platform-supported APIs.
- Async/concurrency: Kotlin coroutines and Flow.
- Dependency injection: select and standardize one framework during project bootstrap.
- Serialization: versioned JSON or another well-supported format for cloud manifests.
- Logging: structured, redacted logs.

### 8.2 Suggested modules

| Module | Responsibility |
|---|---|
| `:app` | Application entry point, navigation, dependency wiring |
| `:core:common` | Shared result types, IDs, errors, utilities |
| `:core:database` | Room entities, DAOs, migrations |
| `:core:files` | SAF/MediaStore access and local file operations |
| `:core:telegram` | TDLib wrapper, authentication, group and media operations |
| `:core:crypto` | Encryption, key derivation, secure key handling |
| `:core:manifest` | Manifest schema, snapshots, journal, validation |
| `:core:transfer` | Chunk planning, upload/download, retry, checkpoints |
| `:core:sync` | Change detection, reconciliation, conflict resolution |
| `:feature:home` | Home/dashboard |
| `:feature:files` | Local and cloud file browsing |
| `:feature:categories` | Images, video, audio, documents, downloads, etc. |
| `:feature:search` | Local/cloud search |
| `:feature:preview` | File preview and open-with integration |
| `:feature:transfers` | Queue, progress, pause/resume, failures |
| `:feature:settings` | Account, storage, sync, security, diagnostics |

Start with a pragmatic modular structure; avoid premature module proliferation if it slows the first vertical slice.

### 8.3 Android storage access

Use SAF for user-selected directories and documents, and MediaStore for supported shared media collections. Persist URI permissions where Android allows it. Explain access limitations to users.

Do not promise unrestricted access to Android/data, Android/obb, or other protected locations. Root access must not be assumed as a baseline product requirement.

### 8.4 UI feature scope

Backgram is a full file manager. The planned user-facing areas are:

- Home / overview with local and cloud storage status.
- Local storage browser.
- Backgram cloud browser with virtual folders.
- Create folder, rename, move, copy, and supported delete actions.
- Category shortcuts: images, videos, audio, documents, archives, downloads, and other files.
- Search and sorting.
- Grid/list layouts and useful file metadata.
- File preview where supported.
- “Open with” handoff to installed Android apps.
- Transfer queue with progress, pause/resume, retry, and failure details.
- Sync activity and conflict resolution.
- Account, group, security, and storage settings.

UI must make local and cloud locations unmistakable. A file's presence in the cloud catalogue does not imply that its bytes are cached locally.

---

## 9. Transfer engine requirements

### 9.1 Upload pipeline

1. Open a content stream.
2. Read bounded buffers.
3. Split into configured chunk boundaries.
4. Compute each chunk hash while streaming.
5. Encrypt each chunk if encryption is enabled.
6. Upload through TDLib.
7. Persist the returned Telegram reference and checkpoint.
8. Validate all chunks and whole-file metadata.
9. Commit the new logical file version to the manifest.

### 9.2 Download pipeline

1. Resolve the logical file and chunk list.
2. Download each chunk to staging.
3. Verify chunk length and checksum.
4. Decrypt when applicable.
5. Assemble in index/offset order.
6. Verify final size and whole-file checksum.
7. Atomically publish the completed output where supported.

### 9.3 Performance and reliability

- Never buffer an entire large file in memory.
- Use bounded streams and temporary files.
- Support pause, cancellation, process death, and resume.
- Persist checkpoints frequently enough to avoid large retransfers.
- Avoid uncontrolled parallelism.
- Surface low-storage conditions before staging large downloads.
- Handle network changes and offline states.
- Clean orphaned temporary files after validating that no active transfer owns them.
- Verify behavior with large files and constrained devices, not only small test documents.

---

## 10. Security and privacy

### 10.1 Telegram privacy model

A private group is not a Secret Chat. Ordinary cloud chats and groups should not be described as end-to-end encrypted. Anyone with sufficient access to the group/account may be able to access its contents.

Backgram must explain this plainly during setup.

### 10.2 Client-side encryption

The intended architecture includes client-side encryption, but the exact cryptographic format and key-recovery UX remain open. Before release:

- Select established, maintained cryptographic primitives and libraries.
- Use authenticated encryption (AEAD) with unique nonces and sound key separation.
- Derive keys from a user secret using a modern password-based KDF with a per-user salt and calibrated cost.
- Never invent a custom cipher or home-grown key exchange.
- Keep secrets out of logs, crash reports, analytics, and manifest plaintext.
- Protect locally stored key material using Android Keystore where appropriate.
- Define how a user restores encrypted content on a new device.
- Version the encryption envelope so algorithms and parameters can evolve.

### 10.3 Recovery design — open product decision

Possible approaches include:
- User-held recovery phrase or recovery key.
- User passphrase with a carefully designed key-derivation and recovery flow.
- A combination of device-protected key material and user-held recovery material.

The app must warn that loss of the only decryption key can make encrypted cloud files permanently unrecoverable. Do not claim that Telegram login alone restores encryption keys.

### 10.4 Additional controls

- Validate Telegram identity and target group before destructive operations.
- Require confirmation for cloud-wide deletion and account unlinking.
- Redact tokens, phone numbers, file paths, and secrets from logs.
- Provide a clear logout and local-data cleanup flow.
- Avoid collecting unnecessary telemetry.
- Review Telegram API terms and applicable privacy requirements before public release.

---

## 11. Local database outline

Room should persist enough state to make the app responsive and transfers resumable without becoming the sole source of truth for cloud structure.

Suggested tables:

- `LocalFileRecord`
- `CloudFileRecord`
- `FolderRecord`
- `ChunkRecord`
- `TransferTask`
- `SyncCheckpoint`
- `ManifestRevision`
- `ConflictRecord`
- `TombstoneRecord`
- `AccountSessionMetadata` (never store raw credentials or secrets here)

Define explicit indices for stable IDs, parent IDs, transfer state, and search fields. Database migrations must be tested.

---

## 12. Error handling and observability

Every operation should return a typed result that distinguishes user action, retryable failure, permanent failure, and authorization/policy restriction.

Important states include:
- Telegram not connected / session expired.
- Group missing or inaccessible.
- Upload/download rate-limited.
- Network lost.
- Insufficient local storage.
- Chunk mismatch or missing chunk.
- Manifest invalid or unsupported.
- Encryption key unavailable.
- Conflict requires user action.
- Transfer paused, cancelled, or interrupted.

Provide a diagnostic export that excludes secrets and file contents. Error messages should tell the user what happened and what can be done next.

---

## 13. Testing strategy

### Unit tests
- Stable ID generation and mapping.
- Chunk boundary planning.
- SHA-256 calculation and verification.
- Manifest parsing, validation, and migration.
- Journal replay and snapshot selection.
- Conflict classification and tombstones.
- Retry/backoff and idempotency logic.
- Encryption envelope and key-derivation wrappers.

### Integration tests
- TDLib authentication and session restoration.
- Private group discovery and validation.
- Upload/download of single- and multi-chunk files.
- Interrupted transfer resume.
- Duplicate retry behavior.
- Manifest commit and recovery.
- Reinstall/new-device catalogue restoration.
- Encryption and recovery-key flow.

### Device and scenario tests
- Small files and files larger than one Telegram upload unit.
- Large files under constrained RAM.
- Weak, intermittent, and offline networks.
- Android process death and reboot during transfer.
- Battery optimization and OEM background restrictions.
- Low disk space during download.
- Duplicate names, rename/move, and concurrent edits on two devices.
- Missing Telegram messages and inaccessible group.
- App upgrade with old manifest and database versions.

No release should be considered ready based only on emulator tests or successful small-file uploads.

---

## 14. Delivery roadmap

### Phase 0 — Technical validation
- [ ] Confirm current Telegram API/TDLib terms and integration requirements.
- [ ] Build a minimal TDLib Android proof of concept.
- [ ] Authenticate a test account securely.
- [ ] Create/select and access the central private group.
- [ ] Upload and download a test file.
- [ ] Verify actual Free-account limits and flood-wait behavior.
- [ ] Test large-file chunking and resumability.
- [ ] Decide encryption and key recovery before production data is stored.

**Exit criterion:** a documented, reproducible technical proof that the selected Telegram integration supports the core use case within current policy and technical limits.

### Phase 1 — Project foundation
- [ ] Initialize Kotlin Android project and Gradle conventions.
- [ ] Establish Compose design system and navigation.
- [ ] Add Room database and migrations.
- [ ] Add typed error/result model and structured redacted logging.
- [ ] Add CI build and unit-test workflow.
- [ ] Add architecture and contribution documentation.

### Phase 2 — Telegram account and cloud container
- [ ] Implement TDLib lifecycle and native authentication-state handling.
- [ ] Implement preferred in-app Telegram verification-code delivery when Telegram returns that authentication type.
- [ ] Implement manual code entry, supported fallback/resend flow, 2-step verification, and flood-wait/error states.
- [ ] Implement secure session persistence and logout.
- [ ] Create/select and validate the central private group.
- [ ] Implement safe group identity storage and recovery.
- [ ] Implement Telegram media upload/download adapter.

### Phase 3 — Manifest and cloud browser
- [ ] Implement versioned manifest schema.
- [ ] Implement snapshot and journal protocol.
- [ ] Implement stable folder/file IDs.
- [ ] Implement cloud folder tree and browser.
- [ ] Implement reinstall/new-device manifest restoration.

### Phase 4 — Chunked transfer engine
- [ ] Implement configurable chunk planner.
- [ ] Implement streaming upload and bounded memory.
- [ ] Implement resumable checkpoints and idempotent retries.
- [ ] Implement streaming download and reassembly.
- [ ] Implement chunk and whole-file integrity verification.
- [ ] Implement transfer queue UI.

### Phase 5 — File manager and two-way sync
- [ ] Implement local browser through SAF/MediaStore.
- [ ] Implement local file/folder operations within Android access rules.
- [ ] Implement categories, search, sorting, and previews.
- [ ] Implement sync change detection and reconciliation.
- [ ] Implement tombstones and conflict-resolution UI.
- [ ] Finalize and test deletion policy.

### Phase 6 — Security, hardening, and release
- [ ] Implement selected client-side encryption and key recovery.
- [ ] Complete privacy disclosures and Telegram terms review.
- [ ] Complete large-file, multi-device, and process-death tests.
- [ ] Complete battery, storage, and network failure tests.
- [ ] Prepare signed release APK and release notes.
- [ ] Document backup, recovery, and known limitations.

### Future phase — Telegram Premium
- [ ] Add account-tier capability detection/configuration.
- [ ] Adjust chunk planning only after verifying current Premium limits.
- [ ] Preserve backward compatibility with existing file/chunk manifests.
- [ ] Test mixed-tier and account-change behavior.

---

## 15. Release acceptance criteria

The initial release must not be declared complete until all of the following are true:

1. A user can sign in through TDLib's native flow; when Telegram returns in-app code delivery, the code arrives in an already-authorized Telegram session and can be entered in Backgram. Supported fallback and 2-step verification states work, and credentials are never exposed in logs or to third parties.
2. Backgram can access the configured central private group and detect when it is unavailable.
3. A user can create a virtual folder tree and restore it after reinstall on another device.
4. A file larger than one Telegram upload unit can be uploaded as chunks and downloaded as the exact original bytes.
5. Chunk and whole-file integrity checks detect corruption or missing data.
6. Transfers resume after app process death and network interruption without creating incorrect logical duplicates.
7. Local and cloud changes synchronize with safe conflict handling.
8. Deletion behavior is explicit and cannot silently destroy the only copy.
9. Large-file operations use bounded memory and handle insufficient disk space.
10. Android storage limitations and background-transfer limitations are clearly disclosed.
11. Encryption and recovery behavior, if enabled, are tested end-to-end and documented.
12. No product copy promises unlimited storage, guaranteed permanence, or unrestricted background execution.

---

## 16. Risks and mitigations

| Risk | Why it matters | Mitigation |
|---|---|---|
| Telegram API or policy changes | Could break upload, download, or account workflows | Verify official docs regularly; isolate Telegram adapter; maintain a compatibility test |
| Free-tier upload constraints | Large files may need many chunks | Runtime/configurable chunk sizing with safety margin |
| Rate limits / flood waits | Transfers may slow or pause | Bounded concurrency, retry scheduling, clear queue status |
| Telegram group loss/access change | Cloud catalogue or file references may become unavailable | Validate group identity; document group ownership and recovery; preserve manifest snapshots |
| No transactional storage primitive | Manifest can point to incomplete content | Candidate revisions, commit markers, previous known-good snapshots |
| Encryption key loss | Data may become unrecoverable | Release-blocking recovery design and explicit user education |
| Android background restrictions | Transfers may pause or be killed | WorkManager/foreground-service policy compliance and honest UI |
| Scoped storage | Some directories cannot be accessed | SAF/MediaStore and clear access explanations |
| Concurrent edits | Data loss from blind overwrite | Three-way comparison, versioning, conflict preservation |
| Telegram is not object storage | Retention and behavior are outside Backgram's control | Avoid permanence claims; document limitations and consider future alternative backends |

---

## 17. Open decisions requiring product-owner confirmation

These decisions must be resolved before the affected feature is finalized:

1. **Deletion policy:** cloud-retain default, mirrored deletion, or per-action choice. Recommended: cloud-retain default with explicit “Delete everywhere.”
2. **Encryption and recovery:** recovery phrase, passphrase, or combined model. This must be decided before real user data is uploaded.
3. **Package ID:** not yet specified; do not copy package IDs from other projects.
4. **Minimum Android SDK:** choose after confirming the desired device coverage and TDLib compatibility.
5. **Visual identity:** final logo, color system, typography, and light/dark behavior.
6. **Cloud-container lifecycle:** exact ownership, group setup, and what happens if the group is deleted or migrated.
7. **Sync scope:** whether all user-selected folders sync automatically or each folder has independent sync controls.
8. **Release distribution and signing:** confirm signing-key and release-channel strategy before the first public build.

---

## 18. Engineering rules for contributors

- Keep Telegram-specific behavior behind a narrow adapter interface.
- Do not scatter Telegram size limits or account-tier assumptions through the app.
- Do not put file bytes, passwords, auth codes, encryption keys, or session secrets in logs.
- Do not commit signing keys, credentials, local config secrets, or private test data.
- Use stable IDs; never identify a cloud file by filename alone.
- Treat manifest writes as versioned commits, not arbitrary message edits.
- Do not mark a logical file complete until every required chunk is confirmed and verified.
- Never delete the only known copy as a side effect of ordinary local file management.
- All large-file paths must be streaming and bounded-memory.
- Add tests for every manifest schema or encryption-format change.
- Keep user-visible claims aligned with actual Telegram and Android capabilities.
- Update this document when a confirmed product decision or architecture contract changes.

---

## 19. Immediate next steps

1. Complete Phase 0 before building the full UI: Telegram integration feasibility is the largest external dependency.
2. Decide deletion semantics and encryption/key recovery before uploading valuable data.
3. Bootstrap the Kotlin project only after recording package ID and minimum SDK.
4. Build one vertical slice: authenticate → access private group → upload one chunk → download → verify → persist a minimal manifest → restore on a second install.
5. Expand into the complete file manager and two-way sync only after the vertical slice passes.

**Guiding rule:** prove the storage and recovery model first. A polished file-manager interface built on an unverified Telegram backend would create expensive rework and false confidence.


---

## 20. TDLib integration implementation update (2026-12-09)

The repository now contains the first Android TDLib integration slice:

- `app/build.gradle.kts` pins the community-maintained Android AAR distribution at `io.github.tdlib-android:core:0.1.1` (Maven Central release).
- `TdLibManager` initializes the JNI client and handles TDLib authorization updates for database parameters, database encryption key, phone number, login code, email, email code, two-step password, registration, other-device confirmation, Premium-required state, and authorized session.
- The Compose entry screen now presents the manual authentication steps and a logout action.
- A random TDLib database key is stored encrypted with Android Keystore AES-GCM. The TDLib database itself stays under app-private internal storage.
- Login codes and passwords are entered by the user. No SMS/notification-reading permission or OTP scraping is used.

**Not yet verified:** no Gradle build, APK build, or real-device Telegram login has been run. This integration does not yet create/find the central private group, upload/download Telegram media, or store manifest snapshots/journal in Telegram. The community AAR distribution packages TDLib's native JNI library; TDLib itself remains the official Telegram library. Before public release, review the pinned AAR's provenance, checksums, licenses, and update policy.

**Next technical sequence:** (1) build and fix compilation issues when explicitly requested, (2) validate login/session restore on a real device, (3) implement private group discovery/creation and permission checks, (4) implement Telegram-backed snapshot/journal persistence, and (5) implement chunk upload/download with resumable integrity checks.


## 21. Cloud-group discovery implementation update (2026-12-09)

The Android app now attempts to recover the existing cloud container when a Telegram session becomes ready and no local group ID is stored:

- Uses TDLib `SearchChatsOnServer("Backgram Cloud", 50)` to search chats known to the signed-in Telegram account.
- Fetches each returned chat and accepts only an exact-title, non-channel supergroup.
- Saves the discovered chat ID/title locally when exactly one match exists.
- Refuses to choose when multiple exact matches exist and asks the user to resolve the duplicate title.
- Shows a create option only after the search completes with no matching group; search failures offer a retry instead of silently creating a duplicate.

**Not yet verified:** the user has not yet tested a fresh install on a second device. Server-side chat search is an account-scoped discovery mechanism, not a substitute for testing group membership/access after reinstall. Telegram-backed manifest and file storage are still not implemented.


---

## 22. Telegram snapshot persistence implementation update (2026-12-09)

The first Telegram-backed catalogue snapshot path has been added:

- `TdLibSnapshotStore` implements the existing immutable `SnapshotStore` boundary using Backgram-prefixed Telegram text messages.
- Candidate JSON is Base64-encoded and split into conservative message-sized parts. Each part carries revision, index, count, and the full payload SHA-256.
- Snapshot commit markers are stored as separate messages. The existing coordinator verifies candidate read-back before publishing the marker and recovers the newest valid committed snapshot.
- The app now provides an explicit action to restore the cloud catalogue or initialize an empty revision-1 catalogue.

This is an initial implementation, not a verified release feature. It still needs a Gradle compile, real-group publish/read-back testing, and second-device restore testing. The journal is not yet persisted to Telegram, and no file content upload/download exists. Message history pagination and flood-wait behavior also need device validation before relying on this store for valuable data.


## 23. Telegram journal and virtual-folder integration update (2026-12-11)

The source now includes a Telegram-backed append-only journal adapter and a first end-to-end catalogue mutation path:

- Committed journal events are read and replayed over the newest valid snapshot during catalogue restore.
- The app can create top-level virtual folders. Each folder is represented by an immutable UPSERT_FOLDER event, published to Telegram and read back before the UI reports success.
- At 100 active events, the app checkpoints the replayed catalogue into a new snapshot, verifies snapshot recovery, then writes a compaction watermark. Old Telegram messages are retained.
- Multi-event compaction now rewrites the checkpoint parent to the previous committed snapshot revision; a regression test covers a two-event checkpoint lineage.

This remains source-level work only. It has not been Gradle-compiled or device-tested. Telegram does not offer an atomic compare-and-swap primitive for this message protocol, so simultaneous writes from multiple devices can race on a revision. Do not enable concurrent multi-device writes or rely on the cloud as the only copy of important data.

**Remaining critical milestones:** (1) compile and execute unit tests; (2) test group permissions and journal/snapshot operations on the user's Telegram account; (3) design safe multi-device write coordination or explicit single-writer mode; (4) implement SAF file selection and Telegram media upload/download with bounded-memory chunking, resumable checkpoints, and checksum verification; (5) integrate file records into journal events; (6) test restore on a fresh install/second device; (7) implement encryption and recovery-key UX; (8) complete conflict resolution, retention/deletion, and release validation.


## 24. Android SAF file intake milestone (2026-12-11)

Implemented the first local-file intake layer: the system Open Document picker selects a document, Backgram streams it into app-private staging with a 64 KiB buffer, calculates SHA-256 in the same pass, captures display name/MIME type/byte size, and leaves the original untouched. The UI displays the staged metadata and allows the temporary copy to be cleared.

This is not yet cloud upload. No Telegram message is created and no cloud manifest file record is published. The next transfer milestone is TDLib document upload with durable message/file references, followed by verified download/reconstruction. Chunk sizing must be based on a verified Telegram Free upload limit and retain bounded-memory streaming.


## 25. Full shared-storage access groundwork (2026-12-11)

Backgram's manifest now declares Android `MANAGE_EXTERNAL_STORAGE` plus legacy external-storage permissions for older releases. The UI provides an explicit user-triggered system Settings route for Android 11+ All files access and checks the grant on return. This is permission groundwork, not a completed file manager: directory browsing, copy/move/rename/delete, search, and media categorization still need implementation. Protected app-data locations remain restricted by Android. Google Play approval for broad storage access is policy-controlled.


## 26. Read-only device file browser milestone (2026-12-11)

The first actual local browser is now integrated into the app:

- Starts at primary shared storage and lists only the current directory's immediate children.
- Navigates into folders, returns to the parent, jumps to storage root, and refreshes.
- Filters the current directory by filename and displays basic file size/type information.
- Sorts directories before files and names alphabetically.
- Performs directory enumeration off the main thread and avoids recursive full-storage scans.
- Filters canonical-path escapes so symbolic-link entries cannot be used to browse outside the current directory.
- Uses All files access on Android 11+ and requests legacy external-storage permissions on older supported Android releases; API 29 scoped-storage restrictions still apply.

This is deliberately read-only. Next file-manager layers are safe file opening, multi-select, create folder, rename, copy/move, delete with confirmations/undo, sort options, media/category views, and external storage/SAF handling. Protected Android app-data folders are not accessible through this permission. The browser has not yet been device-tested.


## 27. Local multi-selection and folder creation (2026-12-11)

The device browser now supports long-press selection, tap-to-toggle additional items, Select all for the currently filtered list, and Clear selection. Users can create a folder in the current directory. Folder names are validated against path traversal and invalid separators/control characters; creation is restricted to a direct child of the current directory and does not overwrite existing entries.

Next: implement safe file opening and item details, then rename, copy/move, and delete with confirmation/undo. Multi-selection currently does not execute bulk operations.


---

## 28. Two-way sync action execution milestone (2026-12-14)

The initial sync planner is now connected to the existing durable Telegram transfer pipeline:

- Sync Center exposes an explicit action for local-only files (resumable upload) and cloud-only files (choose a destination, then resumable download).
- Local sync uploads stage the source into app-private storage first; the original file is never modified.
- Uploads preserve the local relative folder path by creating/reusing the corresponding virtual cloud folders before publishing the file record.
- Upload sessions continue to use the existing chunk journal, Telegram message verification, SHA-256 checks, retry, and background WorkManager recovery.
- A successful sync upload writes the last-common baseline only after the cloud file record is committed.
- Downloads still require the user to choose a destination through Android's document picker. A subsequent sync scan records the baseline only after local and cloud hashes match at the intended relative path.
- Existing-file update candidates, conflicts, and missing-side cases are deliberately not auto-executed. Versioned replacement and conflict resolution are not yet implemented.
- No sync action automatically deletes local or cloud content.

The new executor has unit tests for upload/download routing, missing payloads, and refusal to dispatch updates/conflicts. The implementation is source-level until the latest GitHub Actions run completes and still needs real-device tests for SAF destinations, large files, pause/resume, and second-device restore.

**Next:** complete versioned file replacement and explicit conflict-resolution actions, then validate single-writer manifest behavior before enabling automatic/background sync scheduling.
