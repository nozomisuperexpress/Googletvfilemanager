# TV Files

A two-pane or tabbed file manager for Google TV / Android TV, driven by a remote or a mouse,
with a page for managing the TV's files from a computer's web browser.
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
| Copy / move | Actions menu, to the other pane (or to a tab) | Drag to a pane, folder or tab (moves; Ctrl copies, Esc cancels) |
| Delete | Delete button, or actions menu | Delete button (right-click for permanent), or drag to Trash |
| Other pane | Left / Right at the edge | Click it |
| Tabs and toolbar | Up from the first row | Click; middle-click closes a tab |
| Tabs only / two panes | Toolbar button or Menu | Toolbar button |
| Icon size and view | Toolbar buttons | Toolbar buttons, or Ctrl + wheel |
| Transfer bar | Down from the last row | Click Cancel |

Keyboard: Tab, Backspace, Delete, F2, F5, Alt+Enter (properties), Ctrl+A, Ctrl+T, Ctrl+W,
Ctrl+D (tabs only), Ctrl+E (compare), Ctrl+Q (quit). Ctrl+Tab goes to the next tab; in the
tabs-only view Tab does too.

## Features

- Tabs-only view: one folder across the whole screen with every tab in one row. Drop files
  on a tab to move them, pause over a tab to open it, drop a folder on **+** for a new tab.
  Comparing shows two panes until it is turned off.
- Share to PC: manage internal storage and USB drives from a web browser (see below).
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
- Folder sizes (View menu or sidebar): icon and details views show how many items each folder
  holds, subfolders included, and their size. Sorting by size then ranks folders too.
- Storage usage: a ring chart and list of what is using a drive or folder, by folder or by kind
  of file, with the trash and free space. Open folders, show items among the files or bin them.
- Icons of chosen apps in the sidebar, and Quit.
- ZIP and 7z extraction, including passwords and split `.7z.001` sets.
- SMB 2/3 network shares, found on the network or typed in by server and share name.
- LocalSend (protocol v2): receive and send files and folders, optional PIN, manual IP.

## Share to PC

Choose **Share to PC** in the sidebar and **Turn on**. On the computer, open the address the TV
shows (for example `http://192.168.1.20:8080`) in Edge or Chrome and type the PIN. Nothing
needs installing. You can upload files and folders (buttons or drag and drop), download them
(several at once as a ZIP), make folders, rename, move, copy, extract and delete. The page has
details and icon views with thumbnails of pictures and videos, optional folder sizes and item
counts, and the storage chart.

It is off until you turn it on, makes a new PIN each time, and stops when you quit. Five wrong
PINs pause sign-in for a minute; thirty close it until sharing is restarted. The connection is
not encrypted, so use it on your home network only. It is a web page, not a drive letter: files
can't be edited in place or dragged from the page into a Windows folder.

## Limits

- No video preview. Videos open in another player app.
- Other apps' `Android/data` folders are blocked by Android.
- LocalSend can't carry empty folders. Received duplicates get a number and never overwrite.
- "Receive while closed" needs a PIN and does not restart by itself after a reboot.
- Archives with very large compression dictionaries may need more memory than a 32-bit app has.
- The 7-Zip library is based on version 16.02, which is old and has had security fixes since.
  The app only asks it to read ZIP and 7z; extract archives from sources you trust.

## Signing

Pushing a tag that starts with `v` builds an APK signed with the private release key, held in
GitHub secrets. Download it as **signed-apk** under *Artifacts* in that tag's **Build APK** run.
Other builds use a temporary debug key.

## Third-party libraries

[smbj](https://github.com/hierynomus/smbj) (Apache 2.0) and
[7-Zip-JBinding-4Android](https://github.com/omicronapps/7-Zip-JBinding-4Android)
(LGPL, with the unRAR restriction).
