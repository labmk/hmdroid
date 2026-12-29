# Architecture

The SDK exposes household-language labels, help and enum names for declared action inputs.
The original values remain available to the renderer and are used in action requests.

## Context

The app is a client of an HMC server. HMC is the single endpoint for the apps it manages: sign-in, uploads, native
access, search and sync go through it. The app is native Kotlin and Jetpack Compose, written from the text contract in
`contract/<x.y>/spec.md`, not ported from the iPhone code. It targets Android 17 (API 37) as minimum and target.

- The contract is pinned by version and hmkit commit in `contract/*/PIN`. Vendored files, shared test cases, the mock and the design tokens come from
  that commit as one set. Re-pin deliberately; never follow main.
- Business rules stay on the server. The client holds no passwords, no signing material and no server rules, and it keeps no mirror of family data
  beyond the declared carried copy.
- The SDK drops a view field type it does not know and ignores unknown manifest keys at a higher minor of the same major. Unsupported custom-only
  layouts open the mounted web page.
- Settings and administration are HMC's web pages; the app holds no native copy of People, Apps, Settings, System, the App Store or an app's settings.
  A copy drifts from the page it copies. Account, uploads, Attention and an app's own forms stay native. `scripts/web-settings-check` fails when a
  source calls the routes such a copy would need; change HMC's page instead of adding an exception. The shared SDK test cases administer HMC to set a
  case up; those calls live in tests only.
- The app and the iPhone app follow the same page grammar. Rules for the calendar strip and the trip days are shared with the web and the iPhone, so a
  change belongs in all three.

## Building blocks

| Block | Where |
|---|---|
| JVM SDK: `HmcClient`, `AppClient`, `AppContract`, `AccessTokenVerifier`, `ViewsDocument`, `ViewsClient`, `PersonApi` | `sdk/` |
| Carried copy and outbox, sync, upload and photo-sync logic, finance, news follow, archive folders, agenda | `sdk/` |
| Compose app: launcher, native views, calendar, trips, albums, uploads, scan, finance, archive | `app/` |
| Emulator-only UI probe (one UiAutomation connection); never in the release APK | `probe/` |
| Design tokens and the bundled country map data | `design/` |
| Gates and emulator scenarios | `scripts/` |

SDK calls block: Android callers use a worker dispatcher.

## Session and web view

- One SDK `SessionStore` per process. Foreground, share and WorkManager code share it; no second process holds the refresh credential, and WorkManager
  input never carries a secret. Refresh updates persist through an explicit callback before they are visible as a new grant.
- Refresh records are Android Keystore AES/GCM encrypted, authenticated to the origin, in no-backup storage. Passwords and access tokens are not
  persisted. A credential write failure fails closed without logging inputs.
- Transport sends no cookies, follows no redirects and does not replay failed exchanges. Connections close after each response. One protected request
  is retried once after a successful serialised refresh on 401. A refused refresh clears the session; server or transport errors keep the credential.
  A passphrase change replaces the session generation.
- App writes use a longer bounded timeout so model actions can finish; operation polling is interruptible with a budget. `HttpException.responseBody`
  keeps fresh state from a failed write; its message holds only the status. Reset passphrases and new tokens are `ShownSecret` values with no
  printable form.
- The mounted view receives only a short-lived HttpOnly host cookie, installed before the page loads and renewed natively before expiry. It waits for
  browser-data deletion (`WebStorageCompat`) before a new identity loads. Navigation and subresources are limited to the full HMC origin including
  port. No TLS bypass, file access, mixed content, privileged JS bridge or web refresh credential. Service workers are off.
- External user navigation opens the system browser without credentials. Dialogs, new windows and bounded downloads (through an app-private
  FileProvider cache) are handled natively. Explicit HTTP needs the manifest's cleartext permission, but every call stays origin-bound.
- The web page's shared bars are read with a script twice a second on the HMC origin only and hidden on the element (the content policy refuses a
  style sheet). The page gets no bridge. The User-Agent token is the pinned `HMobile` one until the text contract changes.
- WebView follows the phone's text size by itself; do not set `textZoom`. Browser JavaScript pauses off screen.

## Data

- Carried copy: a JVM-testable Kotlin file store in `sdk/`, no database dependency. Namespaced by canonical origin, verified account and app, with
  identity recorded inside every manifest. A publication is immutable and complete, with content-addressed SHA-256 blobs, written by temp file, fsync
  and rename. Network and 5xx errors keep the copy. Cold offline start needs the encrypted refresh record and a verified cached identity.
- Sync: one session owner serialises foreground and WorkManager work per account; periodic work is CONNECTED-constrained and coalesced. Every declared
  kind and unopened eligible app is walked page by page with stable `as_of`, scope and cursor uniqueness. A scope change or 410 restarts the snapshot
  and keeps the old copy until the new one is complete. After a snapshot there is an immediate delta; pull, drain the outbox, pull again.
- Outbox: each operation persists its UUID, action, target or local id, base revision, form, expected edited fields and attachment descriptors before
  it shows as pending. Picked bytes are copied at once. The exact wire request is stored before the first attempt; a lost answer retries the same
  UUID. 2xx reconciles `ETag` and `Location` and aliases local ids; 412 keeps current and draft values and offers explicit decisions. Foreign parent
  answer bodies are not inserted into the target kind.
- Uploads: App-private staged originals and SQLite delivery records survive process death, partitioned by origin and account. A queue never moves to
  another identity. Originals are hashed while staged; the upload index is refreshed and matching content claimed before transfer, and rechecked after
  an uncertain delivery. HMC's automatic destination mode owns routing. Streams use replayable multipart bodies with bounded buffers, progress and
  cancellation; a 401 retry reopens the file. Parts: announce, send fixed raw slices, inspect, complete, cancel; the threshold comes from the
  household setting and the start response splits; an uncertain completion is never replayed silently.
- MediaStore: reads need original-metadata consent, request unredacted originals and opt out of transcoding before hashing. The cache stamp includes
  MediaStore's version and each file's generation. Without consent photo sync pauses rather than sending changed bytes. Photo-picker URIs refuse
  `requireOriginal`, so manual selection uses the document picker; MediaProvider document URIs also need location-metadata consent. Pending consent
  purpose survives activity recreation so a file selection cannot become automatic-sync enablement. Visual-read, selected-visual and location
  permissions are requested together.
- Albums: members must be the declared item kind and resources must align; existing device images are matched by SHA-256 from the upload ledger first,
  otherwise hashed only under an existing READ_MEDIA_IMAGES grant. Remote originals are stored once in account-scoped private storage. Republish
  replaces membership and order; tombstones remove albums and unreferenced blobs.
- Document scan: one dynamic shortcut bound to account and origin is published only after a freshly verified app list has a scan destination, and
  cleared on sign-out, refusal or account replacement. The destination is re-verified before capture.
- Calendar: events are read by `from` and `to` when the list declares `range` (six periods each way ahead); otherwise paged back up to 62 days. Every
  repeat arrives as its own occurrence; the app never expands a rule. The hours stay still in a swipe; all-day rows change height only at rest.
- HMFin amounts are cents with sign, never converted; `accounts` is always sent (empty means none); gridlines and bars follow the web.
- Trip days, order and next journey follow the declared itinerary refs; clocks are server-computed and never re-sorted.

## Interfaces

- HMC client API: login, refresh, logout, passphrase rotation, apps, keys, search and URI resolve, ingest (multipart, parts, send, discard, undo),
  sources and receipts, sync and stage routes, views, person API (account, people, attention, settings, system, tokens, operations, audit). `api` and
  `AppClient.request` expose JSON endpoints with structured errors.
- Home and badge reads respect the server's contract version; badge snapshots are checked for consistency before exposure.
- Attention update dispatch keeps the declared action and starts nothing for an unknown one.
- `ViewsClient` reads typed lists and details, follows pages with cursor-loop protection, applies filters, histograms and choices, and runs declared
  actions, ask and refs. Known item values are checked without coercion; undeclared keys are dropped; `ViewsClient.write` returns revision conflicts,
  tombstones and stage refusals as structured answers.
- Third parties: AndroidSVG (Apache licence, shown on the About page) renders static SVG; no external resolver is registered. Natural Earth land data
  (public domain) draws a bundled country overview with no tile requests; its upstream commit and checksum are in `design/map-data.json` and the build
  gate rejects drift.

## Quality rules

- Native first, but never invent what the server did not declare: no private routes, scraped HTML or client-generated facts.
- Uploads never start from sign-in, a cancelled picker or a received share; they start only after explicit consent.
- Credentials and response bodies are never logged. Test credentials and media are invented.
- A failed request shows retry and the web alternative, not an empty success screen.
- Colours come from the pinned `design/tokens.css` roles. Declared English text is the final label fallback.
- Missing, failed, skipped or unrun conformance cases fail the check; a stale report cannot satisfy a new run.

## Deployment

The artefact is an APK. The debug build runs on an emulator. A release APK is signed with a private key kept outside the
repository (see development) and is not debuggable. `VERSION` is the artefact version and is shown before sign-in.
The forge CI checks the version and bundled files without the Android SDK; the full gate runs where the SDK is installed.

