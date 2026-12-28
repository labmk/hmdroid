# Third-party notices

This project's own code is under the [MIT licence](LICENSE). What it carries or uses from others keeps
the licence named here.

## Libraries in the app

Unmodified, fetched by Gradle. The versions are in `app/build.gradle.kts` and `sdk/build.gradle.kts`.

| What | Licence | Source |
|---|---|---|
| Kotlin standard library, kotlinx.serialization, kotlinx.coroutines | Apache-2.0 | <https://github.com/Kotlin> |
| AndroidX: Core, Activity, WorkManager, Glance, ExifInterface, WebKit, Compose | Apache-2.0 | <https://developer.android.com/jetpack/androidx> |
| OkHttp, Okio | Apache-2.0 | <https://github.com/square/okhttp> |
| AndroidSVG | Apache-2.0 | <https://github.com/BigBadaboom/androidsvg> |
| ML Kit document scanner, through Google Play services | not open source: [ML Kit terms](https://developers.google.com/ml-kit/terms) and the [Android SDK licence](https://developer.android.com/studio/terms) | <https://developers.google.com/ml-kit/vision/doc-scanner> |

The document scanner is the one part that is not open source. Its library only opens the scanner that
Google Play services brings to the phone.

## Data

| What | Licence | Source |
|---|---|---|
| World outline of the overview map, made from `design/map-data.json` | public domain | Natural Earth, <https://www.naturalearthdata.com> |

## Only for building and testing

| What | Licence | Source |
|---|---|---|
| Gradle and its wrapper (`gradle/wrapper/`) | Apache-2.0 | <https://gradle.org> |
| JUnit 4 | EPL-1.0 | <https://junit.org> |
| JUnit 5 | EPL-2.0 | <https://junit.org> |
