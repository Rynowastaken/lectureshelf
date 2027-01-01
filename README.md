<img src="docs/screenshots/banner.png" alt="LectureShelf. Record the lecture. It files itself. Two phone screens show the Today timetable and a recording being played back.">

<p align="center">
<a href="https://github.com/Rynowastaken/lectureshelf/releases/latest"><img src="https://img.shields.io/github/v/release/Rynowastaken/lectureshelf?style=for-the-badge&label=Download&color=97B1F0&labelColor=0D1220" alt="Download the latest release"></a>
<img src="https://img.shields.io/badge/Android-10%2B-97B1F0?style=for-the-badge&labelColor=0D1220" alt="Android 10 or newer">
<img src="https://img.shields.io/badge/CPU-arm64%20%2B%20x86__64-97B1F0?style=for-the-badge&labelColor=0D1220" alt="ARM64 and x86-64">
</p>

# LectureShelf

You sit down, tap once, and listen. LectureShelf already knows which class you're in, so the recording gets the right name and lands in the right course folder. No more scrolling through `Recording (47).m4a` the night before an exam.

<table>
<tr>
<td width="33%" valign="top"><img src="docs/screenshots/schedule.png" alt="Today screen showing a sample weekly timetable and current class"><br><b>Your week, already loaded</b><br>Add your school timetable. Record any class directly from here.</td>
<td width="33%" valign="top"><img src="docs/screenshots/playback.png" alt="Playback screen with a waveform, speed control and lecture notes"><br><b>Find the part that matters</b><br>Waveform, 0.5× to 2× speed, timestamped notes and tags.</td>
<td width="33%" valign="top"><img src="docs/screenshots/settings.png" alt="Settings and appearance options"><br><b>Make it yours</b><br>Light or dark, six preset colors, wallpaper-based Monet colors, or your own background photo.</td>
</tr>
</table>

## Start in three steps

1. **Install or update it.** Download the universal APK (Android 10+, ARM64-v8a and x86_64) from [the latest release](https://github.com/Rynowastaken/lectureshelf/releases/latest). Updating? Install over the existing app; don't uninstall or clear app data. Allow microphone access and notifications when prompted.
2. **Add your timetable.** From **Today**, import a portal or share link, timetable file, or UniGent screenshot, or tap **Add class** to enter classes manually. [Supported sources](#timetable-sources). Successful imports replace all existing classes, including manual ones. Recordings, notes and tags are kept. **Settings → Timetable → Clear timetable** also removes only your timetable.
3. **Tap the record button.** LectureShelf matches your current class automatically. Choose a different course in the recorder, or tap **Record this class** from the timetable. Expand the recorder to see the waveform and add timestamped notes.

Recording continues with the screen off. Pause or stop from the notification. Depending on your lock-screen settings, the recording status and class name may be visible while the phone is locked.

## What else it does

| | |
|---|---|
| **Recovers interrupted recordings** | If the app is interrupted, it checks for recoverable recordings the next time it opens. |
| **Choose your microphone** | Select a built-in, wired, USB or Bluetooth mic. If it becomes unavailable, LectureShelf falls back to the system input when possible. Changing your choice while recording applies to the next take. |
| **Joins split lectures** | Select recordings and combine them into one file, in the order you choose. |
| **Exports cleanly** | Save one lecture as `.m4a`, or many as a `.zip`. |
| **Names files your way** | Reorder class, date, time, room, teacher, lesson number and period, with a live filename preview and custom templates. |
| **Live status** | Requests promoted recording status on supported Android 16 devices and retains Xiaomi HyperOS notifications. Falls back to a regular notification where promotion is unavailable. Android 16 and HyperOS behavior has not been independently tested on physical devices. |
| **App updates** | Check for and download signed updates from GitHub Releases in **Settings → App updates**, then install them. |

## Let an AI assistant help

LectureShelf runs a local Model Context Protocol (MCP) server on your phone, so an AI assistant on your network can look up your timetable, find recordings, edit notes, or start and stop a recording.

> [!WARNING]
> The server uses unencrypted HTTP, has no password and is enabled by default on first launch. Anyone who can reach your phone on the network can read your timetable, access recordings and notes, modify notes and tags, start or stop microphone recording, or replace the timetable. Turn it off in **Settings → AI assistants** if you don't use it or are on an untrusted network, including campus or public Wi-Fi. Your Off choice is remembered across app restarts.

```text
http://<phone-ip>:8765/mcp
```

To connect through USB instead, forward the port with ADB and use `http://localhost:8765/mcp`. This does not disable network access to the server.

```bash
adb forward tcp:8765 tcp:8765
```

<details>
<summary><b>All eight tools</b></summary>

| Tool | What it does |
|---|---|
| `get_schedule` | Reads your weekly timetable |
| `get_current_class` | Finds the class happening now, or starting within 15 minutes |
| `list_recordings` | Lists recordings, optionally for one course |
| `get_recording_details` | Gets notes, tags and the audio link for one recording |
| `update_recording_notes` | Writes notes or tags |
| `start_recording` | Starts recording, for the current class or one you name |
| `stop_recording` | Stops and saves |
| `sync_schedule` | Syncs and replaces the existing timetable |

</details>

<a name="timetable-links"></a>

## Timetable sources

LectureShelf was built for students at National Taichung University of Science and Technology (NUTC). It accepts:

- **A `uni-campus` share link or code.** Paste it as it is.
- **Your own [Personal-NUTC-Eportal](https://github.com/Rynowastaken/Personal-NUTC-Eportal) address**, such as `https://portal.example.com`. The portal needs an active ePortal session. If yours has expired, sign in on its dashboard first.
- **A timetable file.** Download the JSON from your portal at `/api/class-schedule?download=1`, then choose **Import timetable file**.
- **A UniGent screenshot.** Choose **Import UniGent screenshot** and select a full weekly timetable image. Text is recognized on your device; review and correct the detected classes before replacing your timetable.
- **Manual classes.** From **Today**, tap **Add class** and enter its weekday, time, name and optional room/teacher. Edit or delete manually added classes at any time.

If your portal is behind Cloudflare Access, choose **Sign in & sync** and use a sign-in option offered by your portal. **Sign in with browser** is available on portals configured for Managed OAuth. If your ePortal session has expired, sign in to the dashboard in LectureShelf. The app imports automatically once the timetable is available, or you can tap **Import timetable**.

No timetable? You can still record. Those lectures are saved as Uncategorized.

## Build it yourself

<details>
<summary><b>Requirements and commands</b></summary>

<br>

Needs JDK 17+, Android SDK 36, NDK r27+ (including wrapperless r29+ toolchains), and Rust with `aarch64-linux-android`. Also install the `x86_64-linux-android` Rust target for debug/emulator or universal release builds.

Run tests and build the universal APK locally:

```bash
cargo test --manifest-path rust-core/Cargo.toml
./scripts/build-rust-android.sh --with-x86_64

cd android-app
./gradlew :app:testClassrecorderTestDebugUnitTest :app:assembleClassrecorderRelease -PincludeX86_64=true -PallowDebugSigning=true
```

For an ARM64-only release, omit `--with-x86_64` and `-PincludeX86_64=true`.

Gradle verifies that `libclass_recorder_core.so` is present for every required ABI before packaging/assembling/bundling, while pure JVM unit tests (`test*UnitTest`) and `lint` can run without building the native libraries.

Release builds require `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD`, or `-PallowDebugSigning=true` for a locally debug-signed release build.

</details>

The app is Kotlin and Jetpack Compose. Storage, timetable sync and the MCP server are written in Rust, in [`rust-core`](rust-core).
