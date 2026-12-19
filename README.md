# Aurora Link Android

Companion Android APK for **[Aurora Shell (`mango-quickshell-dots`)](https://github.com/AIharthi/mango-quickshell-dots)** providing low-latency bidirectional audio streaming over local Wi-Fi.

## Features

- **PC Output → Android Speaker**: Stream your Linux desktop audio to your phone/headphones over local Wi-Fi (`48 kHz` stereo).
- **Android Mic → PC Virtual Microphone**: Use your Android phone's microphone as `Aurora Android Mic` in PipeWire (Discord, OBS, browsers) with optional Acoustic Echo Cancellation (AEC), Noise Suppression, and adjustable gain.
- **Android Audio → PC Speakers**: Stream Android media/game audio playback directly to your PC speakers (Android 10+ `AudioPlaybackCapture`).
- **Automatic mDNS Discovery**: Finds Aurora Shell PCs on the local Wi-Fi network (`_aurora-audio._tcp.`) with 6-digit PIN pairing and remembered trusted devices.

> **Note on File Sharing**: File & text transfers work natively with Android's built-in **Quick Share** (no extra app needed) via `aurora-link` in `mango-quickshell-dots`.

## Download & Install

1. Download **`aurora-link-android.apk`** from the [GitHub Releases](https://github.com/AIharthi/aurora-link-android/releases) page.
2. Install the APK on your Android phone (Android 8.0+ / API 26+).
3. On your Linux PC running Aurora Shell, open **Settings (`Super + S`) → Phone & Link → Wi-Fi Audio Bridge** (or press `Super + Alt + Q`).
4. Tap your PC in the app and enter the 6-digit pairing PIN shown in Aurora Settings.
