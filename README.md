# HMC for Android

This is the Android app for [HMC](https://github.com/labmk/HMC). HMC is a control panel for a small home server that
installs, updates and backs up apps like photos, trips, a calendar or a family tree. This app puts those apps in one
place on your phone, and sends photos and files to your server. It is written in Kotlin with Jetpack Compose.

Your data stays on your own server. The app talks only to the HMC address you type in. The app is called **HMC** on the
phone; the project is named hmdroid.

## What you get

- One sign-in for every app on your HMC.
- Home with a tile for each app, count badges and an Attention list.
- Native screens for photos and memes, trips, family tree, calendar, news, cards, finances and archive. Other apps open as
  their web page inside the app.
- Photo and file upload to your server, only after you allow it, with review, a durable queue and receipts.
- Document scanning to PDF, sent to a chosen app.
- Offline use for trips, family trees and other apps that support it, with changes sent later.
- English, German and Russian, following your HMC account's language.

## Install

You need an HMC server first. The app has no Play Store release: you build it, or take the signed APK your HMC's own
page links to.

1. Install JDK 17 and the Android SDK (platform 37.1, build-tools 36.0.0). Set `JAVA_HOME` and `ANDROID_HOME`.
2. Clone this repository: `git clone https://github.com/labmk/hmdroid.git`
3. Build: `./gradlew :app:assembleDebug`. The APK is in `app/build/outputs/apk/debug/`.
4. Install on an Android 17 emulator: `adb -e install -r app/build/outputs/apk/debug/app-debug.apk`.
5. Open the app and type your HMC address, your username and passphrase.

The debug build is for emulators only. A signed release APK needs your own signing key: see
[Developing the app](docs/development.md).

## Limits

- It is a client: with no HMC server it has nothing to show.
- Settings and administration open HMC's own web pages. They are not native screens.
- The target and minimum is Android 17 (API 37).
- Behaviour on a real phone is not verified. The automated checks run on an emulator.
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
