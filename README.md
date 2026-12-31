# 🏝️ Pixel Dynamic Island

A lightweight, privacy-first Dynamic Island for Google Pixel phones, with a pixel cat living inside it. 🐱

No ads. No trackers. No internet permission.

## ✨ Features

### Island
- **Music:** album art, animated beat bars, seek bar, play/pause and skip
- **Swipe:** left for next track, right for previous
- **Timer and stopwatch:** pause, resume, reset and stop from the island
- **Flashlight:** on/off and brightness slider
- **Charging, ringer mode and earbuds:** short animated pop-ups
- **Smart priority:** one pill at a time, most important first
- **Hides itself** into the camera cutout when nothing is happening

### Pixel Cat
- Vibes to your music
- Two styles: Male and Female (with a pink bow tie)
- Can be turned on or off in settings

### Charging Screen Saver
- Pixel cat playing with a ball, fish bowl and box
- Pure black OLED background
- Dimmed, slowly drifting layout to reduce burn-in risk
- Music controls while a song is playing

## 📱 Requirements
- Android 13 or newer (API 33+)
- Built for Pixel 8

## 🔐 Permissions

| Permission | Why |
|---|---|
| Accessibility service | Draws the island over the status bar |
| Notification access | Reads media sessions and the Clock timer |
| Microphone (`RECORD_AUDIO`) | Required by Android for the audio visualizer. Nothing is recorded or saved |

The app has no `INTERNET` permission, so it cannot send data anywhere.

## 🛠️ Build

```bash
git clone https://github.com/qaimhussain/pixel-dynamic-island.git
cd pixel-dynamic-island
./gradlew assembleRelease
```

The APK is created in `app/build/outputs/apk/release/`. Release signing needs your own keystore.

## 🚀 Setup
1. Install the APK.
2. If permissions are greyed out: **App info → ⋮ → Allow restricted settings**.
3. Enable the accessibility service and notification access.
4. Set battery usage to **Unrestricted**.
5. For the screen saver: **Settings → Display & touch → Screen saver**.

## ⚠️ Known Limits
- Android does not allow apps to draw while the screen is off.
- Force stopping the app disables the accessibility service.
- Some banking apps may object to active accessibility services.

## 🧰 Tech
Kotlin · Jetpack Compose · Android framework APIs

## 🙌 Credits
Built by [Qaim](https://github.com/qaimhussain) with help from AI coding tools.
