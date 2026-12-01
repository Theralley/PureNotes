# PureNotes for tablets

A native Android (Kotlin, Jetpack Compose) version of PureNotes that runs entirely on the tablet.
No Mac, no iPhone backup and no file copying is needed.

## How it works

1. Tap **Logga in** and sign in to iCloud with your Apple ID, password and two-factor code. The
   sign-in is Apple's own page at www.icloud.com, shown inside the app.
2. The app reads your notes from iCloud and keeps a copy in its private storage, so they stay
   readable offline.
3. **Uppdatera** fetches them again.

The session never leaves the WebView. Each iCloud call is made by script inside the icloud.com
page, the same way the iCloud web app makes it, and only the answer comes back to the app. The
app reads three things from the page's own sign-in answer: the account id, the CloudKit host, and
the page's build numbers. It does not read cookies or tokens.

**Logga ut och rensa plattan** removes the session cookies and the local copy.

## Editing

Tap a checkbox to tick it, type in a note, press Enter for a new line (an empty checklist item
plus Enter ends the list), and use the checklist button to turn a line into a checklist item or
back. Changes are saved to iCloud a moment after you stop typing.

A save reads the note from iCloud first. If the note changed elsewhere since it was opened,
nothing is sent, the latest version is shown, and you redo the change. Otherwise one
`records/modify` goes out with the record's change tag, so iCloud refuses it if the note changed
in between. The text is edited with `NoteDoc`, a line-for-line port of the edit code in the
private ICLOUD-SDK: the edit history (a CRDT) is kept as Notes merges it, under this app's own
writer id. The unit tests replay vectors that the Python code made and compare the result byte
for byte (`app/src/test/resources/notedoc-vectors-gen.py`).

## Limits

- The title line cannot be changed, and new notes cannot be made yet.
- Notes with headings, bulleted or numbered lists, links, indents, tables or attachments are
  shown but not changed.
- Locked (password-protected) notes are listed but cannot be opened.
- Attachments and drawings are not shown. Only the text is.
- Advanced Data Protection must be off, or iCloud web access must be enabled. Otherwise
  icloud.com cannot read notes, and this app cannot either.

## Building

The app builds on GitHub Actions (`.github/workflows/tablet.yml`). Every push that touches
`tablet/` runs the unit tests and uploads `app-debug.apk` as an artifact. A stable signing key
comes from the repository secret `DEBUG_KEYSTORE_B64`, so a new build installs over the old one.

Locally: `cd tablet && gradle :app:assembleDebug` (Gradle 8.10, JDK 17, Android SDK 35).
