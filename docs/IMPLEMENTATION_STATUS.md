# Backgram implementation status

Last updated: 2026-12-09

APK builds are manual-only via the GitHub Actions `workflow_dispatch` trigger. Commits and pull requests do not start builds or create artifacts. Do not dispatch a build until the user explicitly requests an APK.

## Project foundation

- [x] Kotlin Android application module
- [x] Jetpack Compose entry screen
- [x] Android manifest and Internet permission
- [x] Gradle configuration and manual-only CI workflow
- [x] Telegram authorization state model
- [x] Telegram client interface boundary
- [x] Configurable, deterministic chunk-range planner
- [x] Bounded-memory per-chunk and whole-file SHA-256 hashing
- [x] Unit tests for chunk-planner boundaries, invalid input, and hash verification
- [x] Versioned cloud manifest data model (schema v1)
- [x] Structural manifest validation for folders, files, chunks, and Telegram references
- [x] Manifest validation unit tests
- [ ] Reproducible Gradle Wrapper scripts and wrapper JAR
- [ ] First verified APK build (run only when explicitly requested)

## Cloud manifest and recovery

- [x] Deterministic schema-v1 JSON encoding/decoding with strict field/type/integer validation and explicit unsupported-schema rejection
- [ ] Registered migration path for older schema versions (none exist yet)
- [x] Candidate-first snapshot publication with read-back verification and commit-marker-last protocol
- [x] Recovery validates committed candidates and falls back to the newest previous valid snapshot
- [ ] Telegram-backed snapshot discovery and retrieval
- [x] Incremental journal model and deterministic revision-ordered replay with idempotency, gap detection, and safe folder deletion rules
- [x] Deterministic strict journal JSON codec and append-only storage contract
- [x] File-backed durable journal adapter with fsynced staged writes, locking, corruption detection, and idempotent append
- [x] Compaction gate verifies the exact committed snapshot before deleting covered local journal entries
- [x] Durable journal storage unit tests authored (not yet executed)
- [ ] Telegram-backed journal discovery and cloud persistence

## Telegram proof of concept

- [ ] Obtain Backgram Telegram API application credentials from my.telegram.org
- [ ] Build TDLib native libraries for supported Android ABIs
- [ ] Package TDLib JNI classes and native libraries
- [ ] Initialize TDLib with an app-private database directory and a user-provided database encryption key
- [ ] Map updateAuthorizationState into TelegramAuthState
- [ ] Implement phone number, Telegram in-app code, supported fallback, and 2-step password screens
- [ ] Verify session restoration and logout
- [ ] Discover and validate the Backgram private supergroup

## Current development configuration

- Application ID: com.backgram.app (provisional; confirm before public release)
- minSdk: 26 (provisional; validate against TDLib/device requirements)
- compileSdk / targetSdk: 37
- Java toolchain: 17
- Android Gradle Plugin: 9.4.0
- Gradle distribution: 9.6.0
- Compose BOM: 2026.12.00

## Important implementation notes

TDLib is asynchronous and authorization is driven by updateAuthorizationState. The app must process TDLib updates in order and must not guess which verification-code delivery method Telegram has selected. The user manually enters the code in Backgram.

TDLib's Android native build is a separate engineering task; the current repository contains only the application-side interface contract, not a working Telegram client. No API credentials, authentication secrets, or signing keys belong in source control.

See PROJECT_PLAN.md for product decisions, sync design, chunking, recovery, and release criteria.
