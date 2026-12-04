# Recents Grabber

LSPosed module that brings Pixel Launcher's recents **Select** to LineageOS (Launcher3 / Trebuchet), plus a customizable bottom bar with **Clear all** and **Pin**.

Cards are read the same way Pixel Launcher reads them: by **Android System Intelligence**, through Android's content suggestions service.

The Select flow (request format, timing, long-press area) was reverse engineered from the Pixel Launcher app.

> ⚠️ 100% vibe coded.

<p align="center">
  <img src="docs/long-press.png" width="200" alt="Long-press selects text in place">
  <img src="docs/select.png" width="200" alt="Select button highlights all text, X to back out">
  <img src="docs/image.png" width="200" alt="Long-press selects an image">
  <img src="docs/settings.png" width="200" alt="Settings">
</p>

## Features
**Select (like Pixel Launcher)**
- **Long-press** a card: selects the word, image or QR code under your finger, in place. Keep dragging to extend.
- **Smart selection**: long-press part of an address, phone number etc. to get all of it.
- **Select** button: zooms the card and highlights everything. Tap ✕ to back out.
- **Text**: Copy, Select all, Share, Search, Translate (Google Translate). Choose and reorder them.
- **Images**: Copy, Share, Save, Search (Google Lens if installed). Drag the crop corners.
- **QR codes**: Open, Copy, Share.
- Fast: the card is read halfway through the long-press, and the system takes the snapshot itself.
- **Languages**: whatever Android System Intelligence reads on your device, same as Pixel Launcher (Chinese isn't read on all devices).

**Recents bottom bar**
- Pick any of **Screenshot**, **Select**, **Pin** and **Clear all**, in any order, in evenly spaced slots.
- The Clear all at the end of the card list is removed.
- **Pin**: pinned apps stay in recents. Clear all skips them, their card springs back when swiped, and a pin shows next to their name.
- **Pin on cards** (optional): a pin button on each card's top right instead of in the bottom bar.

**App**
- Material 3 settings with a description for every option; changes apply instantly.
- Status checks: module running, Android System Intelligence ready, Google Translate installed (tap to install if missing).
- Updates load without a reboot (LSPosed hot reload).

## Requirements
- LineageOS 23/24 with its stock launcher (`com.android.launcher3`) as the recents provider
- Android System Intelligence (`com.google.android.as`) installed and set as the system's content suggestions service. Most GApps packages do this; if Pixel Launcher's Select works on your ROM, this does too.
- Magisk/KernelSU + LSPosed 2.0.3+ or Vector 2.2+ (libxposed API 102)

## Install
1. Install the APK from [Releases](../../releases).
2. Enable it in LSPosed (scope: System Launcher).
3. **Force stop the launcher once** (Settings → Apps → see all → Trebuchet / Launcher3 → Force stop) or reboot. Only needed the first time; later updates and settings changes apply on their own.

The app shows whether the launcher is running the current version and whether Android System Intelligence is ready.

## Settings
Changes apply right away, no launcher restart.
- Which buttons recents shows, their order, and where Pin goes
- Which popup actions show, and their order
- Status: module, Android System Intelligence, Google Translate

## Build
```
./gradlew assembleRelease
```

## How it works
- `Hook` hooks the launcher's recents views.
- `BottomBar` builds the bottom buttons; `Pins` keeps pinned apps in recents; `CardPin` puts Pin on the cards.
- `Settings` follows the app's settings, so changes apply right away.
- `LongPress` detects a long-press on a card. Like Pixel, it asks for the card's content halfway through the hold.
- `Asi` sends the request to Android System Intelligence (the system takes the snapshot itself) and turns the reply into words, boxes, images and codes.
- `SelectSession` / `SelectOverlayView` draw the selection and its popup.

## Credits
- Select icon: [Material Symbols](https://fonts.google.com/icons) "select", Apache-2.0.
- [libxposed API](https://github.com/libxposed/api), Apache-2.0.
- Earlier versions used [TextGrab](https://github.com/AhmetCanArslan/TextGrab) by Noah (notune) for on-device reading.

## License
Apache-2.0. Feel free to copy or reuse the code, just credit [znbaboy](https://github.com/znbaboy) with a link to this repo.
