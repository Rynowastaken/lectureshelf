<img src="docs/screenshots/banner.png" alt="LectureShelf. Record the lecture. It files itself. Two phone screens show the Today timetable and a recording being played back.">

<p align="center">
<a href="https://github.com/Rynowastaken/lectureshelf/releases/latest"><img src="https://img.shields.io/github/v/release/Rynowastaken/lectureshelf?style=for-the-badge&label=Download&color=97B1F0&labelColor=0D1220" alt="Download the latest release"></a>
<img src="https://img.shields.io/badge/Android-10%2B-97B1F0?style=for-the-badge&labelColor=0D1220" alt="Android 10 or newer">
<img src="https://img.shields.io/badge/CPU-arm64-97B1F0?style=for-the-badge&labelColor=0D1220" alt="64-bit ARM">
</p>

# LectureShelf

You sit down, tap once, and listen. LectureShelf already knows which class you're in, so the recording gets the right name and lands in the right course folder. No more scrolling through `Recording (47).m4a` the night before an exam.

<table>
<tr>
<td width="33%" valign="top"><img src="docs/screenshots/schedule.png" alt="Today screen showing a synthetic weekly timetable and current class"><br><b>Your week, already loaded</b><br>Sync your school timetable once. Every class can be recorded from here.</td>
<td width="33%" valign="top"><img src="docs/screenshots/playback.png" alt="Playback screen with a waveform, speed control and lecture notes"><br><b>Find the part that matters</b><br>Waveform, 0.5× to 2× speed, notes and tags on every lecture.</td>
<td width="33%" valign="top"><img src="docs/screenshots/settings.png" alt="Settings and appearance options"><br><b>Make it yours</b><br>Light or dark, six colors, your wallpaper's color, or your own photo.</td>
</tr>
</table>

## Start in three steps

1. **Install it.** Download the APK from [the latest release](https://github.com/Rynowastaken/lectureshelf/releases/latest), then allow the microphone and notifications.
2. **Add your timetable.** From **Today**, tap the timetable button to sync or import a link or JSON file, or add your classes manually. [Which link?](#timetable-links) Successful imports replace the entire timetable; Settings → Timetable → Clear timetable removes classes without deleting recordings.
3. **Tap the record button.** LectureShelf matches your current class automatically. You can also choose a class and tap **Record this class**.

It keeps recording with the screen off, and you can pause or stop from the notification.

## What else it does

| | |
|---|---|
| **Recovers interrupted recordings** | If the app is interrupted, it checks for recoverable recordings the next time it opens. |
| **Any microphone** | Built-in, wired, USB or Bluetooth. If one disconnects, recording falls back to another. |
| **Joins split lectures** | Select recordings and combine them into one file, in the order you choose. |
| **Exports cleanly** | Save one lecture as `.m4a`, or many as a `.zip`. |
| **Names files your way** | Mix `{class}` `{date}` `{time}` `{room}` `{teacher}` `{lesson number}` and see the result as you type. |
| **Live status** | Shows recording progress in Android 16 live updates and the Xiaomi HyperOS island. |
| **Updates itself** | Checks GitHub Releases from Settings. |

## Let an AI assistant help

LectureShelf runs an MCP server on your phone, so an assistant on the same Wi-Fi can look up your timetable, find a lecture, write notes on it, or start and stop a recording.

```text
http://<phone-ip>:8765/mcp
```

On USB, run this first and use `http://localhost:8765/mcp`:

```bash
adb forward tcp:8765 tcp:8765
```

> [!WARNING]
> The server has no password and is enabled by default on first launch. Anyone on the same network can read your recordings and notes, or start a recording. On campus or public Wi-Fi, turn it off in **Settings → AI assistants**. Your Off choice is remembered across app restarts.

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
| `sync_schedule` | Refreshes the timetable |

</details>

## Timetable links

LectureShelf was built for students at National Taichung University of Science and Technology (NUTC). It accepts:

- **A `uni-campus` share link or code.** Paste it as it is.
- **Your own [Personal-NUTC-Eportal](https://github.com/Rynowastaken/Personal-NUTC-Eportal) address**, such as `https://portal.example.com`. The portal needs an active ePortal session. If yours has expired, sign in on its dashboard first.
- **A timetable file.** Download it from your portal at `/api/class-schedule?download=1`, then choose **Import schedule JSON**.
- **Manual classes.** Add a class directly from Today, including its weekday, time, name and optional room/teacher. Edit or delete your manual classes at any time.

If your portal is behind Cloudflare Access, choose **Sign in & sync** and use the email code. The `ep.rynowastaken.me` portal also accepts Discord and osu! sign-in. Your session is reused the next time you refresh. If the portal server session has expired, open the dashboard in LectureShelf and sign in; the app imports automatically once the timetable is available, or you can tap **Import timetable**.

No timetable? You can still record. Those lectures are saved as Uncategorized.

## Build it yourself

<details>
<summary><b>Requirements and commands</b></summary>

<br>

Needs JDK 17+, Android SDK 36, NDK r27+ (including r29+), and Rust with `aarch64-linux-android` (plus `x86_64-linux-android` for debug/emulator builds).

```bash
cargo test --manifest-path rust-core/Cargo.toml
./scripts/build-rust-android.sh            # arm64-v8a (release)
# or: ./scripts/build-rust-android.sh --with-x86_64  # arm64-v8a + x86_64 (debug / -PincludeX86_64=true)

cd android-app
./gradlew :app:testClassrecorderTestDebugUnitTest :app:assembleClassrecorderRelease -PallowDebugSigning=true
```

Gradle verifies that `libclass_recorder_core.so` is present for every required ABI before packaging/assembling/bundling, while pure JVM unit tests (`test*UnitTest`) and `lint` can run without building the native libraries.

Release builds require `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD`, or `-PallowDebugSigning=true` for a locally debug-signed release build.

</details>

The app is Kotlin and Jetpack Compose. Storage, timetable sync and the MCP server are written in Rust, in [`rust-core`](rust-core).
