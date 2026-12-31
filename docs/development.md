# Developing the app

## What you need

- JDK 17 and the Android SDK: platform 37.1 for compilation, build-tools 36.0.0 and an API 37 emulator.
  Set `JAVA_HOME` and `ANDROID_HOME`. The SDK is never installed by the build.
- Python 3 and a checkout of [hmkit](https://github.com/labmk/hmkit) beside this repo (`../hmkit`) or `HMKIT=<path>`.
  It must contain the commit named in `contract/*/PIN`.
- No global Gradle: the checksum-pinned wrapper downloads its distribution on first use. The first build needs network.

## Layout

- `sdk/`: JVM SDK. `app/`: Compose app. `probe/`: emulator-only UI probe. `contract/`: pinned contract.
- `design/`: tokens and map data. `docs/fixtures/`: invented declarations used by tests. `scripts/`: gates and scenarios.

## Build and run

```sh
./scripts/test
./gradlew :app:assembleDebug
adb -e install -r app/build/outputs/apk/debug/app-debug.apk
adb -e shell am start -n com.arzumani.hmdroid/.MainActivity
```

- Install the debug APK only in an emulator. It is signed with the debug key and is not for distribution.
- Dependencies need network on the first build. Build compatibility follows the Android Gradle Plugin release notes.

## Tests and gates

- `scripts/test` checks that the vendored contract and design tokens match the pinned hmkit commit byte for byte, extracts
  `mock-hmc` from that commit into an ignored temporary directory, validates the shared manifest with its pinned checker,
  then runs Gradle `check`: Android lint, JVM regressions and every shared case through the real Kotlin SDK.
- Missing pins or mocks fail, never skip. Reports are under each module's `build/reports/`.
  `sdk/build/reports/sdk-conformance.json` records the hmkit commit, suite format, case ids and outcomes. Missing, failed,
  skipped or unrun cases fail the check, and a stale report cannot satisfy a new run.
- Each case starts a fresh loopback mock with its test-control interface. Only control, mint and request-count calls use raw
  HTTP; application behaviour goes through the public SDK. Never point tests at a live HMC.
- Cross-SDK parity needs the iPhone adapter to report the same case ids and pin.
- `scripts/ci-check main` is what the forge CI runs without the Android SDK: version moved, bundled files and pin
  well formed, `scripts/web-settings-check`.
- The shared suite covers what the demo declares. Registry, link tiles, Files, deleting view items and formless actions
  are outside its evidence.

## Emulator scenarios

`./scripts/test-emulator --scenario <name> [--output <new dir>]` needs the configured emulator running. It refuses
physical devices and other API levels, builds its own debug APK, extracts the pinned mock and installs a clean synthetic
container. The report records the source revision, APK hash, device, cases and non-secret request facts, and rejects a dirty
or changed source. It never contacts a live HMC.

- Scenarios include launcher, uploads, native-views, attention, gallery, trip, offline, scan, albums, catalogue, recovery,
  receipts, sync-board, corrections, news, follow, archive, calendar, cards, finance, storage and release.
- Use an emulator with an empty media library for `uploads`. Only fixture-created MediaStore entries are removed at teardown.
- Keep one UiAutomation connection open throughout the scenario so the probe can read the WebView
  accessibility tree after an authenticated reload.
- Test live-HMC use with a synthetic account and data, a clean app container, revoked media access and uploads off before
  sign-in. Use an invented GPS-bearing JPEG to test the document picker.

## Release APK

A release is a signed, non-debuggable APK. Never sign it with the debug key. The signing identity is a PKCS12 file kept
outside the repository, private to its user, with its password in the system keychain. Gradle gets the store path, alias and
password from `HMDROID_SIGNING_*` environment variables, and a build without them stops. Keep the same key for all updates:
losing it prevents installing updates over an existing app. Back it up with your other secrets.

- `scripts/package-release --output <new absolute dir>` refuses dirty sources or a missing identity, builds and signs,
  verifies the signature and the non-debuggable manifest, and writes the APK, a checksum and non-secret provenance.
- Publish with `gh release create v<VERSION> HMC.apk SHA256SUMS` from a clean `main`. The download link
  in HMC is the latest release's `HMC.apk`.
- Check both light and dark themes and large text before publishing. The emulator does not prove physical-phone behaviour.

## Making a change

1. Branch from `main`; one task per branch.
2. Move `VERSION` (x.yy.z): a fix moves z, a feature moves yy, a technology change moves x. Add a `CHANGELOG.md` line.
3. Update the docs in the same change. Use invented data only.
4. Run `./scripts/test` and open a pull request. CI must be green.

## Verify offline behaviour

Use the [offline guide](user.md#work-offline) to check what users can access.
Review [storage and sync](architecture.md) before changing how the client handles pending edits.
Test with fictional records. Disconnect after sync, restart, open a saved item and edit it.
Reconnect and check that the server applies the edit once. Repeat with a concurrent edit and
check that the user can resolve the conflict.

Run `./scripts/test-emulator --scenario offline` and `./scripts/test-emulator --scenario storage`.
The storage scenario checks that HMTree’s Account menu still lists a pending edit after its offline copy is removed and the app restarts.
Check background scheduling separately on a physical device.
