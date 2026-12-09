# AirPods Connect

> **Note:** Development of this app continues inside [OpenNaNoor](https://github.com/jamesphilipmurphy1998-ship-it/OpenNaNoor) (Settings > AirPods). This standalone version is no longer updated.

Android app (Kotlin + Jetpack Compose) for using AirPods with a Pixel 9a.

## What it does

- Scans for Apple's BLE "proximity pairing" advertisements and shows **left / right / case battery**, charging state and signal strength.
- Lists paired AirPods and whether they're currently connected (A2DP).
- Shortcuts to the system Bluetooth settings for pairing / connecting.
- Finder: live warmer/colder signal meter, plus a loud locator tone (left / right / both) through connected AirPods. The case chime and Apple's real "Play Sound" go through Find My and can't be triggered from Android.
- Optional background service: when you open the case near the phone, an Apple-style card pops up over any app (needs notification + "Display over other apps" permissions).

## Limitations

- Android doesn't let third-party apps initiate an A2DP connection, so pairing and connecting happen in system Bluetooth settings; the app shows status.
- Apple's advertisement format is undocumented. The decoder follows community reverse engineering (OpenPods / LibrePods); left/right assignment is best effort. Ear detection, noise-control and other features need Apple's private L2CAP protocol and aren't implemented.
- AirPods only advertise battery when the case lid is open or the buds are in use.

## Build

Requires JDK 17+ (Android Studio's bundled JBR works) and the Android SDK.

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Min SDK 31 (Android 12). Runtime permissions: `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`.

## Ear detection (needs a native workaround)

The app opens Apple's private AirPods control channel (L2CAP PSM 0x1001) for live in-ear reports. Android hides the socket constructor from apps, so `app/src/main/cpp/hiddenapi.cpp` asks ART for a hidden-API exemption at load. This may stop working in a future Android update; if it does, ear-based features switch off and the rest of the app is unaffected.

- Either bud removed: pauses playing media. Both buds in: resumes what was paused (never during the loud beep), after applying the 25% volume cap if the AirPods connected in the last minute.
- The loud finder beep refuses to play while a bud is in an ear.
