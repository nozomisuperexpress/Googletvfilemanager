# TV Files

A two-pane file manager for Google TV / Android TV, driven by a remote or a mouse.
For **Android 14 or later**, **armeabi-v7a**. Dark theme.

## Get the APK

1. Open the **Actions** tab and the latest **Build APK** run.
2. Download **TVFiles-apk** under *Artifacts* and unzip it.

Each push builds automatically. **Run workflow** builds on demand.

To build locally: install JDK 17 and the Android SDK, then run `./gradlew assembleRelease`.

## Install

    adb connect <TV-address>
    adb install -r TVFiles-1.0.N-armeabi-v7a.apk

Or copy the APK to the TV and open it. On first start, allow **All files access**.
If the TV has no settings screen for it:

    adb shell appops set app.tvfiles MANAGE_EXTERNAL_STORAGE allow

## Controls

| Action | Remote | Mouse |
|---|---|---|
| Open | OK | Double-click |
| Actions menu | Hold OK | Right-click |
| Select several | Play/Pause (or actions menu), then OK; Back clears | Ctrl-click, Shift-click, or drag a box from empty space |
| Copy / move | Actions menu, to the other pane | Drag to a pane, folder or tab (moves; Ctrl copies, Esc cancels) |
| Delete | Delete button, or actions menu | Delete button (right-click for permanent), or drag to Trash |
| Other pane | Left / Right at the edge | Click it |
| Tabs and toolbar | Up from the first row | Click; middle-click closes a tab |
| Icon size and view | Toolbar buttons | Toolbar buttons, or Ctrl + wheel |
| Transfer bar | Down from the last row | Click Cancel |

Keyboard: Tab, Backspace, Delete, F2, F5, Alt+Enter (properties), Ctrl+A, Ctrl+T, Ctrl+W,
Ctrl+E (compare), Ctrl+Q (quit).

## Features

- Tabs on each side, restored at the next start; each keeps its folder, view, icon size and sort.
- Icon and details views, image thumbnails, a full-screen image viewer.
- Background copy and move. Files are written to a temporary name and size-checked
  before they take their final name. A move deletes an original only after that.
  (Sizes are compared, not file contents.)
- Trash on each local volume. Deleting on a network share is permanent.
- Properties box with size, contents, dates, picture dimensions, and CRC32, MD5, SHA-1
  and SHA-256 checksums for checking BIOS and ROM files.
- Compare panes: marks what is missing, newer or different between the two folders, can
  select it or show only differences. Files are judged by name, size and date.
- Icons of chosen apps in the sidebar, and Quit.
- ZIP and 7z extraction, including passwords and split `.7z.001` sets.
- SMB 2/3 network shares, found on the network or typed in by server and share name.
- LocalSend (protocol v2): receive and send files and folders, optional PIN, manual IP.

## Limits

- No video preview. Videos open in another player app.
- Other apps' `Android/data` folders are blocked by Android.
- LocalSend can't carry empty folders. Received duplicates get a number and never overwrite.
- "Receive while closed" needs a PIN and does not restart by itself after a reboot.
- Archives with very large compression dictionaries may need more memory than a 32-bit app has.
- The 7-Zip library is based on version 16.02, which is old and has had security fixes since.
  The app only asks it to read ZIP and 7z; extract archives from sources you trust.

## Signing

`app/sideload.keystore` (password `android`) is committed so every build can install over
the previous one. Anyone with the repository can sign an update with it, so keep the
repository private, or replace the key before sharing builds.

## Third-party libraries

[smbj](https://github.com/hierynomus/smbj) (Apache 2.0) and
[7-Zip-JBinding-4Android](https://github.com/omicronapps/7-Zip-JBinding-4Android)
(LGPL, with the unRAR restriction).
