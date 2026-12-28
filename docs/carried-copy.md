# Carried copy and offline operations

The carried copy and durable typed outbox follow pinned contract §16 and hmobile#165.
The original implementation plan below records spec 13845 and plan comment 14588. The pin stays unchanged.

Store and schema:
- Use a JVM-testable Kotlin file store in `sdk/`, not a new database dependency. Namespace by canonical origin, verified account and app, with the identity recorded and checked inside every manifest. Android stores it under no-backup private storage.
- Keep an immutable complete publication (metadata, scope/as_of, URI→revision/item/resources) and content-addressed SHA-256 blobs. Atomic temp-write/fsync/rename publishes a generation only after every page and every required resource verifies. A separate durable walk journal retains the last accepted cursor and staged changes; interrupted/failed walks leave the previous complete publication usable.
- Cache the verified launcher, app contract and views alongside that account. Cold offline startup requires its encrypted refresh record and verified cached identity. Network/5xx preserves the copy; authentication refusal locks readers; explicit sign-out wipes that account's carried data and outbox. A new account never receives old readers, rendered state or resource URLs.

Sync loop:
- One session owner serializes foreground and WorkManager work per account. Schedule periodic work with CONNECTED constraints, trigger on foreground/reconnect/manual sync, and coalesce triggers arriving during a walk into one following pass.
- Walk every declared sync kind and unopened eligible app, page by page; resume a retained cursor, enforce stable as_of/scope and cursor uniqueness. A scope change or 410 restarts a snapshot while retaining the last complete copy. Keep explicit per-app refusal/error/progress/freshness; lock unauthorized rendered content without deleting its recovery data.
- Pull, drain the durable outbox, then pull again, including an immediate delta after snapshot publication. Publication invalidates current trip/list/detail/reference projections even when IDs are unchanged. Required documents, every preview page, passes, notes and itinerary data are core; optional HMTrip photo originals can remain online.

Outbox:
- Persist operation UUID, declared action/kind, target/local ID, base revision, form, expected edited fields and owned attachment descriptors before showing Pending. Copy picked bytes immediately. Operations expose queued/retry/authentication/failed/conflict/sent/discarded state, never a false server-confirmed save.
- Capture the item and conditional revision when an edit form or delete confirmation opens. A later publication or accepted edit cannot refresh that boundary silently; a changed edited field remains a visible conflict. New forms include accepted outbox revisions even before the next pull. Captures belong to their origin/account/app and target.
- Resolve local target/item/item-list dependencies and prior accepted revisions, then persist the exact wire request before its first attempt. A lost/malformed answer retries the same UUID, headers and body; never silently refresh its base revision. Stage files with stable UUIDs and original hashes; expired stages get new UUIDs while retaining original bytes. No private routes.
- 2xx reconciles ETag/Location and aliases local IDs. Foreign parent answer bodies are not inserted into the target kind. 412 retains current/draft and offers explicit conflict decisions; a self-caused field-equivalent conflict can rebase under a new UUID. 410 applies the tombstone and retains the draft for recreation/discard. Transient transport/429/5xx use durable capped backoff; terminal refusals stop visibly. Uncertain sends cannot be discarded as unsent drafts.

Offline screen/capability matrix:
- Launcher/app declaration: verified carried metadata; freshness, progress, missing-resource and storage/refusal status remain visible.
- HMTrip header, itinerary, booking/detail/disclosures, notes, passes, document originals/all previews and tool exports: complete local rows and verified resources, preserving selection/Back state and pending projections. Maps use bundled geography and carried coordinates/declared images.
- HMTree people/families, relationship navigation, lists/search and declared maps/resources: complete local rows. Choice filters use public membership fields only; no inferred private graph. Missing declared membership/text data is an owning-server dependency, not an invented empty result.
- Declared creates/edits/deletes, notes, manual bookings and attachment actions: durable local drafts/outbox with visible reconciliation. Typed item/items/lines/file inputs and local-ID references use the same reader.
- Local search: full carried declared fields and available declared text resources. The published HMTrip document declaration includes `text` (the server search text cache) in detail/sync items; carry that declared text and verify content-search parity in the offline scenario.
- AI/live feeds and non-carried photos: retain prior values and local drafts, explain/queue the remote dependency without disabling ordinary offline browsing/editing. Online-only secrets/bulk or undeclared actions stay explicitly identified.

Verification and delivery:
- Add store/outbox JVM tests for atomic previous-or-complete publication, interrupted resume, resource hashes/storage failures, scope/410 restart, account isolation, frozen lost-answer replay, local identities/dependencies, 412/410 and attachment staging. Continue every pinned `sync.*` conformance case.
- Add `scripts/test-emulator --scenario offline` with multi-page invented trip/tree data. Complete sync, stop the mock and disable Wi-Fi/data, force-stop/cold-start, open never-visited records, search, follow refs, open full documents/passes/maps/exports, make offline writes and restart again. Reconnect and assert exact headers/writes, conflict/tombstone behavior, scope changes, interrupted/corrupt resources, and sign-out/account isolation. Restore emulator network state at teardown.
- Move VERSION by yy, document the capability matrix and checks, pass `./scripts/test :app:assembleDebug` and the offline scenario, then open a PR and post ready for review. Merge remains after lead review. Signed release qualification/publication follows merge; real WorkManager execution on a physical device is unverified.

## Capability boundary

| Surface | Offline source | Reconciliation / dependency |
|---|---|---|
| Launcher and declarations | Verified account metadata | Refresh and retire removed apps on reconnect |
| Trip, bookings, notes, passes | Complete carried publication | Declared typed outbox actions |
| Documents, complete previews and exports | Required hash-verified resources | Publish only complete generations |
| Tree people, families, references and maps | Carried public items and resources | Public membership filters and typed item inputs |
| Local search | Declared public fields and declared text resources | HMTrip declares document `text`; verify coverage in the offline scenario |
| Picked attachments | Private immutable owned originals | Stable staging UUID then idempotent action |
| AI, live feeds and non-carried photos | Retained values and local drafts | Explicit remote dependency; ordinary reads/edits remain usable |

The normative wire remains the pinned contract. UI behavior follows HMobile’s carried
reader/library/outbox; the wire implementation follows the text and shared cases.

## Implementation and checks

`CarriedAccount`, `CarriedStore`, `CarriedReader` and `CarriedOutbox` live in the JVM SDK.
Account and app identities are checked inside each manifest. Required resources use immutable
hash-addressed files; a separate walk journal retains page boundaries and finished walks whose
resources are still incomplete. File contents and containing directories are synced before publication.
Android supplies directory fsync through `Os`, and stores the library under `noBackupFilesDir`.

`CarriedLibrary` uses the session executor for pull, outbox drain and subsequent pull, across all
declared apps, with an immediate delta after a snapshot. Foreground, reconnect and manual requests
coalesce into a following pass. Periodic WorkManager work requires a connection and uses that same
session executor. An app opens on a thread of its own, so a sync that waits for another app does not hold
it; while a sign-in, a sign-out or a change of the copies is under way it opens after that. Metadata refusals and walk failures remain scoped to their app. Access refusal
hides rendered content and previews until a complete authorized snapshot is published.

Native list/detail/reference reads, trip supporting content, declared fields and local text search
share the carried reader. Unsupported local membership filters use the public network read and
report its failure without presenting an invented empty result. Every required resource is verified
before publication and again on use. Image resources beyond the declared thumbnail are shown in
detail, allowing complete document previews. Exports use the ordinary granted-URI file boundary.
The current trip selection is scoped to the carried account, and resolved through create aliases.

Actions queue declared forms before displaying Pending. Picked files are copied immediately;
typed item/item-list references resolve through the durable create ledger. Conflicts retain the
draft and current values with explicit replacement or discard; tombstones retain the failed draft.
Requests already attempted without a definitive answer cannot be discarded. Staging retries retain
the original bytes and UUID; a definitive expired-stage answer allocates a new UUID and action key.
Discarded staged drafts have their stages removed on a later connected drain.

Run `./scripts/test :app:assembleDebug` for pin, lint, JVM and shared conformance checks.
Run `./scripts/test-emulator --scenario offline` on the API emulator for cold reads, full document
text search, resource hashes, exports, offline writes and restart, conditional delivery, conflicts,
tombstones, interrupted and stale/scope walks, resource corruption, refusal recovery and account
isolation. The fixture uses public trip declarations and the separately recorded tree declaration
in `docs/fixtures/hmtree-offline-provenance.json`; all items and resources are invented.
The scenario stops its loopback server, disables Wi-Fi and mobile data, and restores their prior
states during teardown. It also opens every carried document preview through native image
semantics, searches people locally, replays a committed lost answer across process restart,
and refreshes an already-open detail through an independent remote publication.
Pending item and item-list references use ordinary native navigation and replace their local
identities through the same durable ledger. Real-device WorkManager execution remains unverified.

## Carried reference labels

Outcome for hmdroid#42: same-app references to declared carried kinds display the
target's declared title, including unvisited records and pending/confirmed local identities.
The URI remains the navigation identity. Resolve only inside the authorized carried
namespace; missing, locked, undeclared and cross-app targets retain a truthful fallback
without starting HTTP. Match HMobile's declared-reference title behavior.

Verification: exercise ordinary, pending/aliased and refused reader boundaries in the
SDK regressions. The cold offline scenario must show the related person's title, follow
that reference to its detail, and capture the visible title with the mock stopped.

## Conflict field differences

Outcome for hmdroid#43: conflict panels show only draft fields whose typed values
differ from the returned current item. Keep the complete durable form/current objects,
attachments and explicit send/discard actions. Other pending states still show the form.

Compare JSON values by type and content, with numeric representations compared by value,
object key order ignored and array order preserved. An absent current field and JSON null
both mean no value; an empty string remains a string, so clearing it to null is visible.
Equally empty values are omitted. If no field values differ, explain that the draft is kept
and leave the explicit decisions available; never silently discard or send it.

Verification: focused comparison regressions; the offline scenario must hide unchanged
and equally empty fields in its note conflict, retain both differing values and the complete
draft, and exercise discard plus send from an equivalent-value revision conflict. Inspect
screenshots for both the changed-fields and no-differences states before the review PR.

## Completion time in the device zone

Outcome for hmdroid#48, spec comment 14809: the app's Last complete copy status
shows its persisted completion instant in the device's current time zone on Home
and native carried screens. The stored instant and server-declared datetime
rendering retain their current semantics. Lead evidence: hmdroid#21 comment 14802.

Implementation plan: add a completion-specific formatter beside EuropeanFormats'
existing date/time helpers and use it at both completion-status call sites. Resolve
the device zone when formatting, preserve European day-first and 24-hour output,
and retain the original text if a stored value cannot be parsed. Keep this separate
from declared datetime values, whose recorded offset remains meaningful.

Verification: JVM cases for winter/summer offsets, date rollover, daylight-saving
boundaries and a non-European/current device zone. Extend the complete offline
scenario to select Europe/Berlin, stop the mock, capture the stored UTC completion
instant, cold-start, and compare Home/native labels against the expected local
time. Assert the stored instant remains unchanged and capture both status screens.
Restore the device's original time zone alongside the existing network/display
cleanup. Pass `./scripts/test :app:assembleDebug` and the full offline scenario,
then open a PR with screenshots and `ready for review:`. Merge waits for lead review.

## Storage on this phone

Outcome of hmdroid#107, twin of hmobile#467. Reached from the account menu and from Uploads,
under "Free up space". `StorageScreen.kt` draws it, `CarriedStore.removeCopy` does the work.

- Android keeps no lists or pictures per app outside the offline copy, so one app's page offers the
  copy only. Home's app pictures, scanned cards and files opened in another app are one row.
- The system browser records its files by server and all apps share one: web pages are one row.
  Clearing leaves its cookies and what a page stored itself. Its empty index files are not counted.
- Removing erases `complete.json`, `walk.json` and `blobs`. The queue with its files, the
  declaration (it says where a waiting file is staged) and the access state stay and are not counted.
- `removed.json` is written before anything is erased. A removal cut short is finished when the
  library next opens. A damaged copy is erased without being read.
- While the mark is there the app declares no carried kinds: reads and writes go to the server, and
  a sync sends what waits and downloads nothing. "Keep an offline copy" deletes the mark.
- The removal runs on the sync's own thread after `CarriedLibrary.halt`, which also stops a file
  between two bytes. A request without a file is waited for, at most its 40 seconds.
- There are no file limits on Android: it downloads what HMC offers.
- Albums need the offline copy; without it HMFoto shows its photo list.

`scripts/test-emulator --scenario storage` walks all of it on the emulator.
