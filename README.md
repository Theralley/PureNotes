# PureNotes

Your Apple Notes on Android. There are two ways in:

## 📱 PureNotes for tablets: straight from iCloud

**[tablet/](tablet/README.md)** signs in to iCloud right on the device. No Mac, no backup, no
file copying. Read your notes, and change them too:

- ✅ Tick off "mjölk" and it is ticked on your iPhone a few seconds later.
- ✍️ Type, press Enter, add checklist items. It saves itself.
- 🔠 Headings, lists, indents and quotes, from the **Aa** menu.
- **F** *K* <u>U</u> ~~S~~ and links on any text you select or type.
- 📎 Tables, photos, scans and drawings show up in the note.
- 🌙 Dark mode, split view, search, and offline reading.

Every save reads the note first and is checked against a few hundred edits made by a tested
reference implementation, so your Mac never ends up with a second copy of your shopping list.
[Read more](tablet/README.md).

## 💾 PureNotes classic: from a backup

The original app reads notes out of an iOS backup:

- use [AndroidRestore](https://github.com/Lrdsnow/AndroidRestore) to get your notes
- install PureNotes
- allow all file access perms
- enjoy!

# Skip Stuff

This is a [Skip](https://skip.tools) dual-platform app project.
It builds a native app for both iOS and Android.

## Building

This project is both a stand-alone Swift Package Manager module,
as well as an Xcode project that builds and transpiles the project
into a Kotlin Gradle project for Android using the Skip plugin.

Building the module requires that Skip be installed using
[Homebrew](https://brew.sh) with `brew install skiptools/skip/skip`.

This will also install the necessary transpiler prerequisites:
Kotlin, Gradle, and the Android build tools.

Installation prerequisites can be confirmed by running `skip checkup`.

## Testing

The module can be tested using the standard `swift test` command
or by running the test target for the macOS destination in Xcode,
which will run the Swift tests as well as the transpiled
Kotlin JUnit tests in the Robolectric Android simulation environment.

Parity testing can be performed with `skip test`,
which will output a table of the test results for both platforms.

## Running

Xcode and Android Studio must be downloaded and installed in order to
run the app in the iOS simulator / Android emulator.
An Android emulator must already be running, which can be launched from 
Android Studio's Device Manager.

To run both the Swift and Kotlin apps simultaneously, 
launch the PureNotesApp target from Xcode.
A build phases runs the "Launch Android APK" script that
will deploy the transpiled app a running Android emulator or connected device.
Logging output for the iOS app can be viewed in the Xcode console, and in
Android Studio's logcat tab for the transpiled Kotlin app.
