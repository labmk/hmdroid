# Using HMC on Android

## Connect to your server

1. Open **HMC** and enter the server address you use in your browser. The app assumes HTTPS.
2. Enter your **Username** and passphrase. Hold the reveal button to check what you typed.
3. Tap **Sign in**. **Home** shows a tile for each app you can open.

- Plain `http://` works only if you type it. The app never falls back from HTTPS to HTTP, and TLS errors are never bypassed.
- Signing in asks for no media permission. Uploads stay off until you turn them on.
- The app uses the language of your HMC account (English, German or Russian), else the phone's language, else English.
- In native forms, field names, hints and choices appear in that language when the app provides translations.
- The refresh credential is stored encrypted with Android Keystore, tied to your server, and kept out of backups.
- In the **Account menu**, tap **Sign out** and confirm. Signing out removes that account's offline copy and drafts.

## Open an app and move around

- Press a tile to open an app. Back goes through the page's history, then Home.
- Home app names wrap between words. A word too wide for its tile shrinks first and may end in an ellipsis.
  Screen readers can read the full app name.
- Some apps are native screens; others are the server's own web page inside the app. A link to another site opens the
  phone's browser, with no app credentials.
- Pages can show dialogs, open same-site new windows and download small files. Larger downloads are not streamed.
- Web content needs a current Android System WebView. If it is too old, opening an app asks you to update it.
- Native apps stand under shared bars: sections, view options, Search and Tools.
- When the server cannot be reached, native pages show the offline copy and say so.

## See what needs attention

- The status mark on Home opens **Attention**. Items can be acknowledged or dismissed, and some offer a recovery link.
- Acknowledging says you have seen it. It does not fix the cause.
- Settings, People, Apps, System, files, audit, AI tokens, routing rules and the App Store are HMC's web pages.
  Press the cog, or **Add an app** on Home, to open them signed in. These pages follow the phone's text size.

## Send photos and files to HMC (uploads)

Uploads start **off**. Signing in, cancelling a picker or receiving a share never uploads anything.

1. Open **Uploads** from Home and choose to share media. Android asks for photo access, original metadata and location
   metadata together. You may grant limited access.
2. Turn automatic sync on. The app then queues new photos and videos in the access you granted.
3. Watch the queue in **Uploads**. **Receipts** lists what HMC did with each file; filter by app, method, status and name.
4. Press **Undo** on a delivered receipt to take it back.

- Without the metadata permission photo sync pauses. The app will not send a copy with its location removed.
- Delivery is durable: queued files survive the app being closed. Temporary failures retry. A permanent refusal stays
  visible until you retry or remove the failed copy; the original in your library is never deleted by that.
- Each server account has its own queue. Sign-out pauses its work.
- Large files go in parts when the server says so.
- The app checks HMC's upload index first, so a reinstall does not send the same picture twice.
- The photo picker cannot give original bytes. To send a file manually use **Choose files**.

## Share to HMC from another app

1. In any app press Share and choose HMC. Photos, videos, files and text work.
2. Review the files, choose the destination, then send. Cancel sends nothing.

- A share needs a signed-in account. Without one the app asks you to connect first, and queued items stay safe.
- A schedule or a text passage can be shared and sent the same way.

## Scan a document

The **Scan** shortcut captures pages as a PDF with Google's ML Kit scanner. Review shows the destination apps, the PDF's name
(suggestions Invoice, Receipt, Statement, or a dated Scan) and **Add**. The scan is copied into the upload queue only after Add.
The shortcut exists only when a destination app declares scanning.

## Photos (HMFoto and HMeme)

- HMFoto: headings, search, favorites, labels, places, people and a viewer. Open a person to find photographs they appear in. Albums show server collections in order with
  covers and counts.
- To make an album, tap **Select** in Photographs, choose at least one photo, then tap **New album** and enter a title.
- Save a picture to the phone, share a private original, delete on the device, or free up space.
- Albums reuse pictures already on the phone when their SHA-256 matches. Other originals are stored once in the
  app's private storage. The app only reads your library; it adds no media permission for albums.
- HMeme has Memes and Random, and **Tools › Make a meme**.
- Archive import and translations open as HMC's web page (**Tools › Open on the web**).

## Trips (HMTrip)

- Sections: Timeline, Map and Documents. Trips are tabs, next trip first; archived trips are under the options.
- Timeline shows connected cards by day. During a trip it opens at today with the next journey open and its pass.
- Warnings stand in their day with an answer and **Ignore**.
- Map: one numbered pin per place, in day order. The corner button brings all pins into view.
- Documents: passes, the PDF kit, the calendar file, files by booking, photos and notes. The app preserves the original files unchanged.
- Search in the open trip finds bookings, documents and notes.
- **Tools** adds a document, tells the AI (text becomes a note, a file becomes a document), and lists the server's
  own operations. Anything the server does not declare is left out.
- Deals, your personal account and My trips are on the web.

## Calendar and tasks (HMbi)

- Sections Calendar, Tasks and Review. Review is a web page. Reminders and rules are on the web.
- Day, 3 days, work week and week are one strip: swipe over days, pinch to change width, pinch in far to open Month.
  The choice is kept on the phone. Today shows only when out of sight.
- In **Week** and **Work week**, event titles fit on one line. Open an event to read its full title.
- Hold an empty place to make an event in steps of 15 minutes. Hold a card to move it. Only a timed event without
  repeats moves.
- Edit and Delete act on the event behind an occurrence. Deleting one date of a series leaves the series;
  deleting the series says every repeat goes. Tasks repeat too, and a custom rule is asked for with Custom.
- While offline or waiting for sync, the app displays saved data. New events appear after HMbi receives them.

## Family tree (HMTree)

Sections Tree, Map and Timeline. People, families and places work offline, including edits. Translations, logs and
further administration are on the web.

- Open a person and tap **Person actions** to edit the person, change relationships or add other details.
- When attaching someone, the open tree's matches come first. The picker shows years and names of other trees when
  available. To remove a relationship, choose the relationship and then one of the relatives. **Clear selection**
  clears the chosen person before saving.
- Open **Tools** and choose **Trees** or **Families**. Tree rows show how many people they contain and whether they
  are archived. Open any tree, including an empty one, to manage it. **Archive** changes to **Unarchive** when the
  tree is archived. Back returns to the list.

## News, cards, finance and archive

- **HMNews**: News and Follow (threads and rules). Feeds, Send to apps and Import are web pages.
- **HMCards**: Cards and Scans. The camera is in the corner; **Choose** picks a photo the phone holds. No camera
  permission is asked: the phone's camera app takes the picture.
- **HMFin**: Accounts and Invest are native; Plan and Papers are web pages. Offline it shows carried lists.
- **HMArchive**: Folders, Newest, Review. Operations are on the web.
- **HMGames**: games fill the screen. Use **All games** or Android Back to return to the games list.

## Scan a card (HMCards)

1. Take or choose a photo of a card. It is sent upright and bounded, without the original's metadata.
2. The card and its price show. If the app is not sure, tap the card among up to three matches, or search by name or number.
   A photo of several cards opens a list of all of them with name and price. Tap one for its details; Back returns to the list.
3. Tap language or variant to change it; the price follows. **Another card** shows the other matches. **About this card** opens the facts.
4. Add the card to a child's collection. With one child it is added without asking.

- A refused photo shows the reason. The app refuses no photo for blur or angle: the server reads those.
- A camera photo carries the phone's place if permission allows, waited for two seconds at most. A library photo
  carries only the place in its own data. The Android photo picker leaves that out. A scan without a place still goes.
- Scans are live only and never carried. A parent sees every child; a child sees only their own.

## HMFin figures

- Range: in the view options, ten ready ranges or From and To (at most 30 years). Earlier and Later move by the range.
- Chips choose accounts and are kept by HMFin for you, shared with the web.
- Charts: tap or slide for a line and a box; In and Out open those bookings. Bars per month up to 24 months, per quarter
  up to 60, per year beyond. Invest shows value, held, awards, statements, per year and trades.
- Amounts are never converted. Charts draw euro lines only. Figures are live and not carried.
- Needs HMFin with the figure routes; older ones keep the lists they had. Taxes, Search and document review are on the web.

## Work offline

HMTrip, HMTree and other supported apps save data on your device for your account.
Before you disconnect, check the sync status on **Home** and open the files you’ll need.

- Open, read and search with no network. Large optional originals can be absent.
- Edits, new items, deletes and attachments wait in a durable outbox, shown as pending, and are sent when the server
  is back. A lost answer is retried with the same identity, so nothing doubles.
- If the server's copy changed, you see both and choose. Home shows each app's sync state.
- Weather, AI and live feeds need a network. Street-level maps need internet; a bundled country overview needs none.
- Sync runs in the foreground and as periodic background work when connected.

## Limits

- Settings and administration are web pages, not native.
- Android 17 (API 37) is the minimum and the target.
- Behaviour on a real phone is not yet verified; the automated checks run on an emulator.
- Android's photo picker cannot be used for original files.
- Passkeys and account profile open as HMC's web pages.
