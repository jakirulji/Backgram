# Third-party notices

## Telegram Database Library (TDLib)

Backgram uses TDLib, the official cross-platform Telegram client library, through the Android JNI API.

- Upstream project: https://github.com/tdlib/td
- Official documentation: https://core.telegram.org/tdlib/docs/
- Official Android build instructions: https://github.com/tdlib/td/tree/master/example/android
- Upstream license: Boost Software License 1.0
- License text: https://www.boost.org/LICENSE_1_0.txt

## Android binary distribution

The Android AAR is distributed by the community-maintained project:

- Project: https://github.com/AkashPriyadarshii/tdlib-android
- Maven coordinate: `io.github.tdlib-android:core:0.1.1`
- Artifact: prebuilt TDLib JNI native libraries and generated Java API for Android ABIs
- Distribution license: Boost Software License 1.0 for the TDLib core and Java bindings.

Backgram consumes the core artifact only; it does not use the optional coroutine wrapper artifact. The distribution is not an official Telegram release. Before publishing Backgram, retain the relevant license and provenance records, verify the resolved AAR checksum, and review updates to the upstream TDLib version and Android binaries.

## Telegram API credentials

The Telegram API ID and API hash belong to the Backgram application registration at https://my.telegram.org. They are supplied to Gradle through GitHub Actions secrets or a local build environment and compiled into the client as required by TDLib. The API hash is an application identifier credential, not a server-side secret; it can be extracted from a distributed APK. Never put user phone numbers, login codes, two-step verification passwords, or TDLib session/database keys in source control or logs.
