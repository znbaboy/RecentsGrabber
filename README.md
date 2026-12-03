# Recents Grabber

LSPosed module that brings Pixel Launcher's recents **Select** to LineageOS (Launcher3 / Trebuchet), with **Clear all** moved to the bottom bar.

Cards are read the same way Pixel Launcher reads them: by **Android System Intelligence**, through Android's content suggestions service.

The Select flow (request format, timing, long-press area) was reverse engineered from the Pixel Launcher app.

> ⚠️ 100% vibe coded.

<p align="center">
  <img src="docs/long-press.png" width="200" alt="Long-press selects text in place">
  <img src="docs/select.png" width="200" alt="Select button highlights all text">
  <img src="docs/image.png" width="200" alt="Long-press selects an image">
  <img src="docs/settings.png" width="200" alt="Settings">
</p>

## Features
- **Long-press** a card: selects the word, image or QR code under your finger, in place. Keep dragging to extend.
- **Smart selection**: long-press part of an address, phone number etc. to get all of it.
- **Select** button: zooms the card and highlights everything, like Pixel.
- **Text**: Copy, Select all, Share, Search, Translate (Google Translate).
- **Images**: Copy, Share, Save, Search (Google Lens if installed). Drag the crop corners.
- **QR codes**: Open, Copy, Share.
- **Clear all** in the bottom bar; the one at the end of the list is gone.

## Requirements
- LineageOS 23/24 with its stock launcher (`com.android.launcher3`) as the recents provider
- Android System Intelligence (`com.google.android.as`) installed and set as the system's content suggestions service. Most GApps packages do this; if Pixel Launcher's Select works on your ROM, this does too.
- Magisk/KernelSU + LSPosed 2.0.3+ or Vector 2.2+ (libxposed API 102)

## Install
1. Install the APK from [Releases](../../releases).
2. Enable it in LSPosed (scope: System Launcher).
3. Restart the launcher (or reboot) once. Later updates load on their own.

The app shows whether the launcher is running the current version and whether Android System Intelligence is ready.

## Settings
- Which popup actions show

## Build
```
./gradlew assembleRelease
```

## How it works
- `Hook` hooks the launcher's recents views and adds the buttons.
- `LongPress` detects a long-press on a card. Like Pixel, it asks for the card's content halfway through the hold.
- `Asi` sends the request to Android System Intelligence (the system takes the snapshot itself) and turns the reply into words, boxes, images and codes.
- `SelectSession` / `SelectOverlayView` draw the selection and its popup.

## Credits
- Select icon: [Material Symbols](https://fonts.google.com/icons) "select", Apache-2.0.
- [libxposed API](https://github.com/libxposed/api), Apache-2.0.
- Earlier versions used [TextGrab](https://github.com/AhmetCanArslan/TextGrab) by Noah (notune) for on-device reading.

## License
Apache-2.0
