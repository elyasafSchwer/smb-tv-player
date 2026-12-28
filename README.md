# SMB TV Player ("סדרות מהמחשב")

An Android TV app for watching movies and TV series straight from shared folders on a home PC,
over the local network (SMB / Windows file sharing). It was built for a MECOOL KM6 box, but it
should run on any Android TV or Google TV device running Android 7.0 or later.

The user interface is in Hebrew, laid out right to left, with large buttons that are easy to use
with a TV remote. Hebrew folder and file names and Hebrew subtitles are fully supported.

## Features

- **Connects to a Windows share** using the PC's IP address (or its computer name), a user name
  and a password. Uses SMB2/3 through [smbj](https://github.com/hierynomus/smbj).
- **Root folder:** on first run you pick a folder (for example `\\PC\sdarot`), and the home screen
  shows its contents. All other shares are still one click away.
- **Instant browsing:** listings are cached, so screens appear immediately and refresh from the PC
  in the background. The app also logs in to the PC while it starts up.
- **Playback with libVLC:** it plays almost any format (mkv, mp4, avi, …). Video is streamed
  through a small local HTTP proxy that reads from SMB and supports byte ranges, so seeking works.
- **Subtitles:** `.srt` / `.ass` / `.vtt` files next to the video are found automatically, and
  Hebrew-named ones come first. The text encoding is detected (UTF-8, UTF-16, windows-1255).
  You can change the subtitle size and timing, and pick the audio and subtitle tracks.
- **Remote-friendly seeking:**
  - LEFT / RIGHT skip back 10s or forward 30s.
  - Press UP to select the progress bar. Then LEFT / RIGHT move along it in steps that grow when
    you press quickly or hold the key (30s → 1m → 2m → 5m → 10m).
  - Digit keys 0–9 jump to 0%–90% of the video.
- **Continue watching:** the app remembers where you stopped in each video, offers to resume, and
  marks a video as watched once you pass 92% of it.
- **Series:** when an episode ends, it counts down and plays the next one automatically. You can
  also skip to the next or previous episode.

## Building

Requirements:
- JDK 17
- Android SDK with platform 36

```bash
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # app/build/outputs/apk/release/app-release.apk
```

### Release signing

Release builds are signed only if a `keystore.properties` file exists in the project root.
Copy `keystore.properties.example`, then point it at your keystore. Both files are git-ignored.

```bash
keytool -genkeypair -v -keystore release.keystore -alias release -keyalg RSA -keysize 2048 -validity 10000
cp keystore.properties.example keystore.properties   # then edit the passwords
```

Keep the keystore safe. Android only installs an update over an existing app if it is signed with
the same key.

### Installing on the TV

Copy the APK to the box, for example:
- with the "Downloader" app from a local web server,
- from a USB stick, or
- with `adb install`.

Then allow installing apps from unknown sources when the TV asks.

## PC setup (Windows)

1. Right-click the folder → Properties → Sharing → Advanced Sharing → share it.
2. Give the PC a fixed IP address in your router (recommended).
3. In the app, enter the IP address, your Windows user name and password.
   - If you sign in to Windows with a Microsoft account, use its email address and password.

## Project layout

| File | Purpose |
|---|---|
| `MainActivity.kt` | Home screen: continue-watching row and the root folder as large tiles |
| `BrowseActivity.kt` | Folder listing, the share list, and the root-folder picker |
| `SettingsActivity.kt` | Connection settings, root folder, subtitle size, auto-play next |
| `PlayerActivity.kt` | libVLC player, on-screen controls, seeking, subtitle and audio menus, next-episode panel |
| `Smb.kt` | SMB session handling, share enumeration, listings, reconnect logic, Hebrew error messages |
| `StreamServer.kt` | Local HTTP server that streams SMB files to libVLC and converts subtitles to UTF-8 |
| `Cache.kt` | Saves folder listings so screens can appear instantly |
| `NetBios.kt` | Finds the PC's address from its name (DNS, NetBIOS broadcast, mDNS) |
| `Prefs.kt` | Settings and playback progress |
| `Files.kt`, `Ui.kt` | Helpers: natural Hebrew sorting, name cleanup, large-button UI, dialogs |
| `tools/make_icons.py` | Generates the launcher icons and the TV banner |

## License

Personal project; no license specified.
