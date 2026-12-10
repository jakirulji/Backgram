# Backgram

**Your files. One connected space.**

Backgram is an Android-first file manager with a Telegram-backed cloud library. It is a standalone project and is not related to AUREON.

## Current status

The Android project foundation, TDLib sign-in, private cloud-group setup/discovery, Telegram-backed snapshot and journal adapters, journal replay, and basic virtual-folder creation are implemented in source. Automatic snapshot checkpointing is wired at 100 active journal events. These paths still require compilation and real-device/second-device verification. Multi-device write serialization and file transfer are not implemented yet.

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

After the user requests a build, validate TDLib initialization and phone/code/password authorization on a real Android device. Then verify private storage-group discovery, Telegram-backed manifest snapshot recovery, and proceed to journal persistence and chunk upload/download. Do not treat cloud storage as operational until those end-to-end flows pass.

See docs/PROJECT_PLAN.md for the product and architecture contract.


## TDLib integration boundary

The current integration initializes the native TDLib client, configures its app-private database, handles the authorization state machine, submits user-entered authentication values, restores an existing TDLib session, and retrieves the signed-in user's profile. It does not yet create or select Backgram's private storage group, upload/download file chunks, or persist the cloud manifest to Telegram. Those are the next milestones after validating login on a real device.

The native TDLib package is a community-maintained Android binary distribution of TDLib; TDLib itself is the official Telegram client library. Review the pinned package's upstream provenance and licenses before a public release. The Telegram API ID/hash are compiled into the app through BuildConfig; although kept out of the Git repository as CI secrets, an app API hash is not a server-side secret and can be extracted from a distributed APK.


### Local file intake status

Backgram now includes an Android SAF document picker and bounded-memory local staging with SHA-256 calculation. This prepares a selected document without modifying the original. Telegram media upload/download and cloud file catalogue publication are still in development; selecting a file does not yet upload it.


Backgram declares Android All files access for its intended full file-manager workflow and includes a user-triggered Settings flow. Actual directory browsing and file-management operations are still under development; Android protected app-data areas remain restricted.
