# Kiosk Player

A full-screen, swipeable vertical video feed for a trade show kiosk. It plays
the video files and shows the photos in one folder on the device, fully offline. Guests swipe
through videos; when nobody is touching the screen it advances by itself.

- Application ID: `com.platformrobotics.kiosk`
- Android 8.0 or newer (built for Android 11 signage panels)
- No network permission, no Google Play services needed

## Build

Requirements: JDK 17 and the Android SDK with platform 34 and build-tools
(Android Studio installs both). Internet access is needed for the first build
so Gradle can download its dependencies.

```
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

If Gradle cannot find the SDK, create a `local.properties` file in the project
root with one line, for example `sdk.dir=/home/you/Android/Sdk`.

Two GitHub Actions workflows are included:

- `.github/workflows/build.yml` builds the APK on every push. The newest
  main-branch build is attached to the repository's "Latest build" release as
  `kiosk-player.apk`.
- `.github/workflows/smoke-test.yml` installs the app on an Android 11
  emulator, plays generated test videos and checks swiping, wrap-around,
  skipping a corrupt file, the PIN pad, settings, persistence and attract
  mode (`ci/smoke_test.py`). Screenshots and logs go to the
  `smoke-test-output` branch.

Every build is signed with the debug key in `keystore/debug.keystore`, so a
newer build always installs over an older one.

## Install

**With adb (USB debugging enabled on the tablet):**

```
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

**From a USB drive:**

1. Copy `app-debug.apk` to a USB drive and plug it into the tablet.
2. Open the tablet's file manager, find the APK on the drive and tap it.
3. If Android asks, allow the file manager to install unknown apps, then tap
   Install.

## First launch

The app opens Android's "All files access" screen once. Turn the switch on for
Kiosk Player and go back. If you skip this, the app shows "No videos found"
with a **Grant storage access** button.

If the tablet's firmware has no such screen, the app falls back to the normal
storage permission dialog. Access can also be granted from a computer:

```
adb shell appops set com.platformrobotics.kiosk MANAGE_EXTERNAL_STORAGE allow
```

## Where to put videos and photos

Copy the video and photo files directly into this folder on the tablet (the app creates
it on first launch):

```
/sdcard/KioskVideos
```

- Videos: `.mp4`, `.m4v`, `.mov`, `.webm`, `.mkv`
- Photos: `.jpg`, `.jpeg`, `.png`, `.webp`, `.bmp`, `.gif` (first frame only),
  `.heic`, `.heif` (if the tablet can decode them)
- Videos and photos share one feed and one order. A photo stays up until it is
  swiped away; in attract mode it moves on after "Seconds per photo"
- Best results: 1080x1920 H.264 MP4 with AAC audio, and 1080x1920 portrait photos
- Order: by filename, so `1.mp4`, `2.mp4`, `10.mp4` play in that order
- Sub-folders and files whose names start with a dot are ignored
- A file the tablet cannot play is skipped. It is tried again when the file
  changes or when staff tap "Rescan now" in settings

With adb: `adb push myvideo.mp4 /sdcard/KioskVideos/`

A different folder, including one on an SD card or USB drive, can be chosen in
settings.

## Settings

Press and hold the **top-right corner** of the screen for **5 seconds**, then
enter the PIN. The default PIN is **1234**.

| Setting | Default |
|---|---|
| Media folder | `/sdcard/KioskVideos` |
| Idle timeout (seconds before the feed advances by itself; 0 = off) | 30 |
| Max seconds per video in attract mode (0 = play to the end) | 0 |
| Seconds per photo in attract mode | 8 |
| Shuffle | Off |
| Volume | 70% |
| Video and photo scaling (Fill crops, Fit letterboxes) | Fill |
| Orientation (Portrait, Reverse portrait, Landscape, Follow system) | Portrait |
| Admin PIN (4 to 8 digits) | 1234 |

Changes are saved immediately and apply when you return to the feed. If the
picture is upside down on a portrait-mounted panel, choose Reverse portrait.

Forgotten PIN: clear the app's data (Android settings > Apps > Kiosk Player >
Storage > Clear data, or `adb shell pm clear com.platformrobotics.kiosk`).
This resets every setting, and storage access has to be granted again.

## Running as a kiosk

- **Start on boot:** press the tablet's Home button, choose Kiosk Player and
  "Always". It is then the home app, starts after a reboot, and the Home
  button returns to it. To undo, open settings in the app, tap "Open Android
  settings" and change the default home app.
- **Lock guests in:** use Android's app pinning (Android settings > Security >
  App pinning), which needs nothing from the app.
- Back and the volume keys do nothing in the feed. Volume comes from the
  Volume setting.
- The screen stays on while the app is showing.

## Troubleshooting

- **"No videos or photos found":** check that storage access is granted and that the
  files are directly inside the folder shown on screen.
- **A video never appears:** the tablet could not decode it. Re-encode it as
  H.264 MP4. Skipped files are listed in `adb logcat -s Kiosk KioskPlayers KioskScan`.
- **Memory check for long runs:** `adb shell dumpsys meminfo com.platformrobotics.kiosk`
