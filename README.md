# Backgram

**Your files. One connected space.**

Backgram is an Android-first file manager with a Telegram-backed cloud library. It is a standalone project and is not related to AUREON.

## Current status

The Android project foundation has been created. The current app is an initial Compose shell; Telegram authentication and cloud operations are not connected yet.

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

TDLib is the planned Telegram client layer. The app will follow TDLib's native authorization-state flow. When Telegram returns in-app code delivery, the user will manually enter that code in Backgram. Delivery options are controlled by Telegram; the app must not promise in-app delivery for every login.

TDLib's native Android libraries are not vendored in this repository yet. They require a reproducible native build and ABI packaging step. No fake login or simulated Telegram connection is included.

## Open decisions

- Final package ID
- Deletion policy (recommended: cloud-retain by default; explicit delete-everywhere)
- Client-side encryption and recovery-key design
- Central group lifecycle and ownership
- Final minimum Android SDK after TDLib/device compatibility testing
- Release signing and distribution

## Next engineering milestone

Build and validate a minimal TDLib Android integration: initialize TDLib, complete phone/code/password authorization, restore the session, and access a test private group. Only after this proof should chunked upload/download be treated as a working backend.

See docs/PROJECT_PLAN.md for the product and architecture contract.
