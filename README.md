# Backgram

**Your files. One connected space.**

Backgram is an Android-first file manager with a Telegram-backed cloud library. It is a standalone project and is not related to AUREON.

## Current status

The Android project foundation, TDLib sign-in, private cloud-group discovery, Telegram-backed snapshot/journal persistence, virtual folders, chunked resumable file transfers, Transfer Center, local file browser, and two-way sync analysis/action routing are implemented in source. The sync executor can queue new one-sided uploads and downloads through the existing transfer pipeline. Existing-file updates and conflicts remain protected from automatic overwrite. CI unit tests and real-device/second-device validation are still required; multi-device write serialization is not implemented.

## Technology baseline

- Kotlin
- Jetpack Compose + Material 3
- Android Gradle Plugin 9.4.0
- Gradle 9.6.0
- Kotlin 2.4.10
- Compose BOM 2026.12.00
- minSdk 26 (provisional)
- compileSdk / targetSdk 37

## Package ID

The current application ID is com.backgram.app as a provisional development identifier. Confirm before the first public release; changing it later changes Android app identity.

## Telegram integration

TDLib is integrated as the Telegram client layer using its generated Java/JNI API and a pinned Android AAR distribution (`io.github.tdlib-android:core:0.1.1`). The app handles TDLib authorization-state updates for phone number, login code, email, email code, two-step password, registration, QR/other-device confirmation, and logged-in state. Login codes and passwords are entered manually by the user; Backgram does not read SMS or notifications. Telegram controls which delivery methods are offered for each account.

TDLib stores its local database under app-private storage. Backgram generates a random database key and encrypts that key at rest with Android Keystore AES-GCM. The TDLib package includes native libraries for arm64-v8a, armeabi-v7a, x86_64, and x86. The app still needs an actual Android build and device login test before this integration can be considered runtime-verified.

## Open decisions

- Final package ID
- Deletion policy (recommended: cloud-retain by default; explicit delete-everywhere)
- Client-side encryption and recovery-key design
- Central group lifecycle and ownership
- Final minimum Android SDK after TDLib/device compatibility testing
- Release signing and distribution

## Next engineering milestone

Next validate the complete sync path on a real device and a second install: queue a local upload, verify nested virtual folders, download to a matching local path, re-scan and confirm baseline convergence, then test pause/resume and conflict preservation. Do not treat cloud storage as release-ready until these end-to-end flows and recovery behavior pass.

See docs/PROJECT_PLAN.md for the product and architecture contract.


## TDLib integration boundary

The current integration initializes the native TDLib client, configures its app-private database, handles the authorization state machine, submits user-entered authentication values, restores an existing TDLib session, discovers the private storage group, persists versioned snapshots/journal entries, and transfers chunked Telegram documents with durable resumable sessions. These paths remain subject to real-device and second-device verification.

The native TDLib package is a community-maintained Android binary distribution of TDLib; TDLib itself is the official Telegram client library. Review the pinned package's upstream provenance and licenses before a public release. The Telegram API ID/hash are compiled into the app through BuildConfig; although kept out of the Git repository as CI secrets, an app API hash is not a server-side secret and can be extracted from a distributed APK.


### Local file intake status

Backgram includes bounded-memory staging, SHA-256 validation, chunked Telegram upload/download, durable transfer sessions, retry/pause handling, and cloud catalogue publication. Sync Center routes new local-only/cloud-only files into these transfer flows. Downloads require the user to choose a destination; a subsequent scan confirms the local/cloud match before it becomes a common baseline.


Backgram declares Android All files access and includes a user-triggered Settings flow, a read-only shared-storage browser, search/selection, and folder creation. Android protected app-data areas remain restricted. Full rename/copy/move/delete and broad file-management coverage are still incomplete.
