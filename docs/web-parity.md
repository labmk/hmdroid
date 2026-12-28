# Android web parity

Each web journey and where the Android app offers it. `native` is drawn by the app, `web-view` opens
HMC's or the app's own page signed in, inside the app, and `native-only` has no web counterpart.
The journeys follow the iPhone inventory, which was taken from the deployed web
(hmobile web parity).

Settings and administration are HMC’s web pages only, see [settings pages](architecture.md).

## HMC

| Journey | Android | Entry point and evidence |
| --- | --- | --- |
| Home, apps, counts, order and links | native | Home. App artwork, waiting counts and the offline copy state per app. Scenario `launcher`. |
| Search every app, Info | web-view | Account menu → HMC on the web. |
| Account: email, passphrase, passkeys, profile | web-view | Account menu → Account. |
| Upload, receipts, receipt filters and Undo | native | Home → upload icon → Receipts. Scenarios `uploads`, `receipts`. |
| Routing Activity: presets and dates | web-view | Receipts → Routing Activity. |
| Attention: list, acknowledge, dismiss, recovery link | native | Home → status mark. Scenarios `attention`, `recovery`, `recovery-link`. |
| Photo sync settings and correction review | native | Uploads → Photo sync settings opens HMC’s policy page; corrections are native. Scenarios `sync-board`, `corrections`. |
| People, Settings, System, Files, Audit, AI tokens, routing rules | web-view | Home → Settings menu, for an administrator. |
| Apps, App Store, app settings, update and uninstall | web-view | Home → Settings menu → Apps; Home → Add an app opens the App Store. Scenario `catalogue`. |

## HMBI

| Journey | Android | Entry point and evidence |
| --- | --- | --- |
| Events, tasks and documents: list, search, create, edit, delete | native | HMBI → Tasks, Calendar and Search. |
| Calendar: day, 3 days, work week, week, month and year; create, move, edit, delete | native | Open HMBI. Scenario `calendar`. |
| Repeats and skipped days of events and tasks | native | An event's or a task's form; Delete offers only this date. Scenario `calendar`. |
| Review of proposals | web-view | HMBI → Review. |
| Reminders and rules; account | web-view | HMBI → Tools → Open on the web. |
| Send a schedule or a text passage | native | Share to HMC, review, send. Scenario `uploads`. |

## HMFoto and HMeme

| Journey | Android | Entry point and evidence |
| --- | --- | --- |
| Photos: headings, search, favourites, labels, places, viewer | native | Open HMFoto. Scenario `gallery`. |
| Albums and album change over time | native | HMFoto → Albums. Scenario `albums`. |
| Save, share, delete on the device, free up space | native | Viewer and Uploads. Scenarios `gallery`, `device-delete`, `sync-board`. |
| Memes and Random | native | Open HMeme. Scenario `gallery`. |
| Make a meme | native | Open HMeme → Tools. Scenario `gallery`. |
| People, archive import, translations | web-view | Tools → Open on the web. |

## HMTrip

| Journey | Android | Entry point and evidence |
| --- | --- | --- |
| Timeline, map and documents; switch, create and edit a trip, bookings, gaps, documents, notes, passes, map, import and export | native | Open HMTrip. Scenario `trip`. |
| Deals, personal account, My trips | web-view | HMTrip → Tools → Open on the web. |

## HMTree

| Journey | Android | Entry point and evidence |
| --- | --- | --- |
| Family canvas, map, timeline, people, families and places | native | Open HMTree. Scenario `offline` covers the canvas and edits without a connection. |
| Translations, logs, administration | web-view | HMTree → Tools → Open on the web, or Settings menu → Apps. |

## HMNews

| Journey | Android | Entry point and evidence |
| --- | --- | --- |
| Headlines, threads with new counts, article, digest, read mark, search | native | Open HMNews. Scenario `news`. |
| Follow: threads and rules, with their forms and live matches; Follow and Mute on a topic | native | HMNews → Follow, [app-sections.md](architecture.md). Needs HMNews 0.18.0. Scenario `follow`. |
| Feeds, Send to apps, import and export | web-view | HMNews → Follow → All feeds, Send to apps, or the plus. |
| Dashboard, About | web-view | HMNews → Tools. |

## HMArchive, HMFin, HMChatOps and HMCrunchy

| Journey | Android | Entry point and evidence |
| --- | --- | --- |
| Items an app declares: list, detail, search, its own actions | native | Open the app. Drawn from its declaration; no code for one app. |
| HMArchive folders and review: options, search, several at once, new folders, every answer | native | HMArchive → Folders, Review, [app-sections.md](architecture.md). Needs HMArchive 2.35.0. Scenario `archive`. |
| HMArchive operations, layout, migration | web-view | HMArchive → Tools → Operations. |
| HMFin Accounts and Invest: range, chips, charts, bookings, groups, trades, prices | native | Open HMFin. Scenario `finance`, [finance.md](architecture.md). |
| HMFin Plan and Papers with document review | web-view | HMFin → Plan, Papers. |
| HMFin Search, Tax return | web-view | HMFin → Search; HMFin → Tools → Open on the web. |
| HMChatOps landing, HMCrunchy reports | web-view | Open the app. |

## Only in the app

| Journey | Android | Entry point and evidence |
| --- | --- | --- |
| Reading and changing carried content without a connection | native-only | Any app that declares a copy. Scenario `offline`. |
| Media sync, share target, document scan | native-only | Uploads, the share sheet, the scan shortcut. Scenarios `uploads`, `scan`. |
| Today, Trip, Photo and News widgets; daily wallpaper | native-only | The widget picker; Account menu → Wallpaper. Scenario `widgets`. |

## Checked on

The Android 17 emulator (API 37, Medium Phone, arm64) with invented data on the pinned mock server, by the
scenarios named above (`scripts/test-emulator --scenario <name>`). The scenarios stand for the entry points and
their behaviour. Not checked: the deployed web pages behind each `web-view` row, a physical phone, and live HMC.

## Limits

- MediaStore names no album owner, so albums of the phone’s own gallery do not sync as on iPhone.
- A correction is not written over HEIC, a motion photo or a picture of another size; the app says so.
- Widgets stay off the lock screen, because a card can hold amounts and appointments.
- Push notifications wait for hmdroid#5.
