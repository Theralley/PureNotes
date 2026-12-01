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

## Limits

- Read only for now.
- Locked (password-protected) notes are listed but cannot be opened.
- Attachments and drawings are not shown. Only the text is.
- Advanced Data Protection must be off, or iCloud web access must be enabled. Otherwise
  icloud.com cannot read notes, and this app cannot either.

## Building

The app builds on GitHub Actions (`.github/workflows/tablet.yml`). Every push that touches
`tablet/` runs the unit tests and uploads `app-debug.apk` as an artifact. A stable signing key
comes from the repository secret `DEBUG_KEYSTORE_B64`, so a new build installs over the old one.

Locally: `cd tablet && gradle :app:assembleDebug` (Gradle 8.10, JDK 17, Android SDK 35).
