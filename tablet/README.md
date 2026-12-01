# 📝 PureNotes for tablets

**Your Apple Notes, on an Android tablet, with no Mac in sight.**

You tick off "mjölk" on the tablet, and a few seconds later it is ticked on your iPhone too.
No export, no backup to copy over, no file permissions. Just sign in to iCloud and go.

## What it does

| | |
|---|---|
| ✅ **Checklists** | Round checkboxes, just like Notes. Tap to tick, tap again to untick. |
| ✍️ **Editing** | Type, press Enter, add items. It saves itself a moment after you stop. |
| 🔠 **Aa** | Make a line a heading, subheading, monospaced, or a bulleted, dashed, numbered or check list. Indent it, or make it a quote. |
| 🅱️ **F K U S Länk** | Bold, italic, underline, strikethrough and links on the text you select. With nothing selected, it applies to what you type next. Typed text carries on the format before it, as in Notes. |
| 🎨 **Looks like Notes** | Headings, bulleted, dashed and numbered lists, block quotes, monospaced text, **bold**, *italic*, underline, ~~strikethrough~~ and tappable links. |
| 📎 **Attachments** | Tables, photos, drawings and scanned documents (every page) show up in the note. Tap a picture to see it full screen. #Tags too. |
| 🔎 **Search** | Searches titles and text, across every note. |
| 🗂️ **Split view** | List on the left, note on the right, even in portrait. |
| 🌙 **Dark mode** | Follows the system. Notes gold in both, with readable contrast. |
| ✈️ **Offline** | A copy stays on the tablet, so your notes are there on a plane too. |

## Getting started

1. Install the APK (see [Building](#building)).
2. Tap **Logga in** and sign in on Apple's own iCloud page, two-factor code and all.
   Tick "keep me signed in" and you won't have to do it again.
3. Your notes appear. Pull down to fetch them again.

To leave, use **⋯ › Logga ut…**: the sign-in and the local copy are both wiped from the tablet.
Your notes in iCloud are not touched.

## How it talks to iCloud

The app never sees your password or your session. You sign in on icloud.com inside a WebView,
and every call to iCloud is made by a small script inside that page, exactly as the iCloud web
app makes it. Only the answer comes back to the app. From the sign-in it reads just three things:
your account id, which iCloud server holds your data, and the page's build numbers.

## Why your notes stay in one piece

A note in iCloud is not plain text. It carries its whole edit history, so your iPhone, your Mac
and this tablet can each change it and still agree in the end. Get that history wrong and a Mac
quietly keeps its own copy, and you end up with two notes called "Willys". 🛒🛒

So the app is careful:

- **One edit engine.** `NoteDoc` is a line-for-line port of a Python implementation that already
  writes real notes. The unit tests replay a few hundred edits made by the Python code and demand
  the same bytes back (`app/src/test/resources/notedoc-vectors-gen.py`).
- **Look before you write.** Every save first reads the note fresh. If someone changed it
  elsewhere in the meantime, nothing is sent; you see the latest version and redo your change.
- **One shot.** The change goes out once, tagged with the version it was based on, so iCloud
  itself refuses it if the note moved underneath.
- **Its own name.** The tablet signs its edits with its own writer id.
- **Formatting stays put.** Each character you didn't touch keeps its bold, link and font, byte
  for byte. Only the characters you formatted are rewritten. A heading or list round-tripped
  through the tablet reads back on a Mac exactly as it was.

## What it doesn't do (yet)

- 🔒 Locked notes are listed but stay closed.
- 🎙️ Voice recordings show up by name only: iCloud on the web doesn't hand out the sound.
- 📎 Notes with attachments (tables, pictures, scans, drawings, tags) look right but can only be
  read. The note says why.
- 🆕 The title line can't be changed, and there is no "new note" button yet.
- 🛡️ With Advanced Data Protection on, iCloud web access must be enabled, or icloud.com (and so
  this app) cannot read your notes.

## Building

GitHub Actions builds it (`.github/workflows/tablet.yml`): every push that touches `tablet/` runs
the unit tests and uploads `app-debug.apk`. A fixed signing key from the repository secret
`DEBUG_KEYSTORE_B64` lets each new build install over the last one.

Locally: `cd tablet && gradle :app:assembleDebug` (Gradle 8.10, JDK 17, Android SDK 35).
