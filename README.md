# HMC for Android

**Use your [HMC](https://github.com/labmk/HMC) apps on Android.**

Browse photos, scan documents and upload files to your home server. You can read saved trips
and family trees offline. Supported edits sync when you reconnect. Large originals and live
services may require a connection.

**Requires Android 17 (API 37).** Use the signed APK linked from your HMC server when
available. The build instructions below produce an emulator APK. Physical device behaviour
has yet to be verified.

## Everyday tasks

- One sign-in for every app on your HMC.
- Home with a tile for each app, count badges and an Attention list.
- Native screens for photos and memes, trips, family tree, calendar, news, cards, finances and archive. Other apps open as
  their web page inside the app.
- Photo and file upload to your server, only after you allow it, with review, a durable queue and receipts.
- Document scanning to PDF, sent to a chosen app.
- Offline use for trips, family trees and other apps that support it, with changes sent later.
- English, German and Russian, following your HMC account's language.

## Build for the emulator

1. Install JDK 17 and the Android SDK (platform 37.1, build-tools 36.0.0). Set `JAVA_HOME` and `ANDROID_HOME`.
2. Clone this repository: `git clone https://github.com/labmk/hmdroid.git`
3. Run `cd hmdroid`, then `./gradlew :app:assembleDebug`. The APK is in `app/build/outputs/apk/debug/`.
4. Install on an Android 17 emulator: `adb -e install -r app/build/outputs/apk/debug/app-debug.apk`.
5. Open the app and type your HMC address, your username and passphrase.

The debug build is for emulators only. A signed release APK needs your own signing key: see
[Developing the app](docs/development.md).

## Limits

- Settings and administration open in embedded HMC web pages.
- Android's photo picker cannot send original files; use Choose files.
- There is no iPhone build here: see [hmobile](https://github.com/labmk/hmobile).

## Documentation

- [Using the app](docs/user.md)
- [How it is built](docs/architecture.md)
- [Developing it](docs/development.md)
- [Changes](CHANGELOG.md)
- [Security](SECURITY.md) and [contributing](CONTRIBUTING.md)

## Licence

MIT, see [LICENSE](LICENSE). Others' work: [third-party notices](THIRD-PARTY.md).

Made with AI, directed by a human: [AI declaration](AI-DECLARATION.md).
