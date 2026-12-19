[![GitHub top language](https://img.shields.io/github/languages/top/al-ism/Android.Reactions.svg?style=for-the-badge&cacheSeconds=28800)](https://github.com/al-ism/Android.Reactions)
[![Issues](https://img.shields.io/github/issues/al-ism/Android.Reactions.svg?style=for-the-badge&cacheSeconds=28800)](https://github.com/al-ism/Android.Reactions/issues)
[![License](https://img.shields.io/github/license/al-ism/Android.Reactions.svg?style=for-the-badge&cacheSeconds=28800)](/LICENSE.md)
[![Commit activity](https://img.shields.io/github/commit-activity/m/al-ism/Android.Reactions.svg?style=for-the-badge&cacheSeconds=28800)](https://github.com/al-ism/Android.Reactions/commits/main)
[![Last commit](https://img.shields.io/github/last-commit/al-ism/Android.Reactions.svg?style=for-the-badge&cacheSeconds=28800)](https://github.com/al-ism/Android.Reactions/commits/main)
[![GitHub all releases](https://img.shields.io/github/downloads/al-ism/Android.Reactions/total?style=for-the-badge&cacheSeconds=28800)](https://github.com/al-ism/Android.Reactions/releases)

<!-- omit in toc -->
# Reaktions

**Reaktions** (`com.alism.reaktions`) is a lightweight, strictly offline Android reaction media keyboard and library manager for sharing custom stickers, animated GIFs, short video clips, and audio reactions across messaging apps. It is a fork of [Android.EweSticker](https://github.com/FredHappyface/Android.EweSticker).

- [Features](#features)
- [Installation](#installation)
  - [Obtainium (Recommended)](#obtainium-recommended)
  - [GitHub Releases](#github-releases)
- [Quick Setup & Folder Structure](#quick-setup--folder-structure)
- [Application Compatibility](#application-compatibility)
  - [Format & App Behavior](#format--app-behavior)
  - [Known Issues & Workarounds](#known-issues--workarounds)
- [Kotlin, SDK & Build Stack](#kotlin-sdk--build-stack)
- [Gradle Tasks](#gradle-tasks)
- [Building From Source](#building-from-source)
  - [Using the Command Line](#using-the-command-line)
  - [Using Android Studio](#using-android-studio)
- [License & Acknowledgments](#license--acknowledgments)

## Features

- **Multi-Format Reaction Library**: Organizes stickers, animated GIFs, short video clips, and audio files into dedicated `stickers/`, `audio/`, `gifs/`, and `video/` categories with support for custom nested subfolders.
- **Strictly Offline by Design**: Built with `INTERNET` and `ACCESS_NETWORK_STATE` permissions stripped at build time—no telemetry, no cloud sync, and no network access.
- **Share-to-Import & Offline WebP Conversion**: Share media from any app directly into Reaktions. Incoming `.webp` files are automatically inspected (static vs. animated) and can be converted offline to **PNG**, **GIF**, or **MP4** (when saving to `video/`) for reliable playback across chat apps, while leaving all other formats untouched.
- **Predefined Messages**: Put quotes, proverbs or any reusable text in `templates/`. Every `.json` file there is one list, just like a folder of stickers, and lists can sit in sub-folders. Open **Messages** in the app to add, edit or remove messages, or edit the files by hand (`{ "schemaVersion": 1, "messages": [ { "id": "k3f9a2", "label": "Optional title", "text": "What is sent" } ] }`). Tap a message in the keyboard's **Messages** section to send it. A broken file is skipped and explained in the warning panel without affecting anything else.
- **Sticker Checks**: Reloading only looks at new or changed files, so an unchanged library reloads almost instantly. Files in `stickers/` that are really videos, audio, damaged or not sticker formats are left out of the keyboard, and a small warning on the home screen lists each one and why it was skipped.
- **Add From Phone, Right In The Chat**: Tap the **+** button in the keyboard to pick a sticker, audio or video file from your phone. It is saved into the matching `stickers/`, `audio/`, `gifs/` or `video/` folder, and is then sent to the chat.
- **In-App Media Manager & Keyboard Actions**: Browse categories and subfolders, create new folders, and long-press any item in either the app or the keyboard to **Rename**, **Move**, or **Delete** with dual-sync to device storage.
- **On-Demand Live Previews**: Keeps the keyboard and library grids fast using static thumbnails, loading live video (`TextureView`) and audio playback only when you long-press or open a preview.
- **Portable Backups**: Automatically saves and restores keyboard preferences via `reaktions_settings.json` inside your root folder—copying that folder to another device carries over both your media and settings.
- **Customizable Keyboard Experience**: Supports horizontal or vertical scrolling, adjustable rows and tile sizes, folder-swipe gestures, built-in QWERTY filename/folder search, haptic feedback, a neutral quick-switch keyboard key, and automatic system light/dark themes.

## Installation

[![Get it on Obtainium](https://img.shields.io/badge/Get_it_on-Obtainium-8E44AD?style=for-the-badge&logo=android&logoColor=white)](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/al-ism/Android.Reactions)
[![Download from GitHub Releases](https://img.shields.io/badge/Download-GitHub_Releases-181717?style=for-the-badge&logo=github&logoColor=white)](https://github.com/al-ism/Android.Reactions/releases)

### Obtainium (Recommended)

1. Tap the **Get it on Obtainium** badge above, or open [Obtainium](https://github.com/ImranR98/Obtainium) and tap **Add App**.
2. Enter the repository URL:
   ```text
   https://github.com/al-ism/Android.Reactions
   ```
3. Tap **Add** to track and install signed in-place updates directly from GitHub Releases.

### GitHub Releases

Download the latest signed `.apk` from the [Releases](https://github.com/al-ism/Android.Reactions/releases) page and install it manually on your Android device.

## Quick Setup & Folder Structure

1. Open **Reaktions** and tap **Enable in system settings** to activate the keyboard.
2. Tap **Select root folder** and choose a folder on your device (for example, `Reaktions/`). Reaktions automatically creates the standard category folders:
   ```text
   Reaktions/
   ├── stickers/              # Static stickers (PNG, WebP, JPG) + custom subfolders
   ├── gifs/                  # Animated GIFs + custom subfolders
   ├── video/                 # Short video clips (MP4, WebM, 3GP, MOV) + custom subfolders
   ├── audio/                 # Audio reactions (MP3, OGG, Opus, M4A, WAV, AAC)
   └── reaktions_settings.json  # Auto-synced portable settings backup
   ```
3. Add media by copying files into these folders or sharing directly to **Reaktions** from your gallery, file manager, or messaging apps.
4. Switch to the **Reaktions** keyboard in any chat app to browse, search, preview, and send reactions.

## Application Compatibility

### Format & App Behavior

Third-party keyboard media handling varies by messaging app. Converting `.webp` stickers to **PNG** (static) or **GIF** (animated) during Share-to-Import provides the most consistent direct-send experience.

| App | Package ID | PNG / Static | Animated GIF | Animated WebP | Video / Audio |
| --- | --- | :---: | :---: | :---: | :---: |
| **WhatsApp** | `com.whatsapp` | ✔ | ✔ | ✖ *(use GIF/PNG)* | Share sheet |
| **Telegram** | `org.telegram.messenger` | ✔ | ✔ | ✖ *(flattened)* | Share sheet |
| **Signal** | `org.thoughtcrime.securesms` | ✔ | ✔ | ✖ *(flattened)* | Share sheet |
| **Discord** | `com.discord` | ✔ | ✔ | ✔ | Share sheet |
| **Google Messages** | `com.google.android.apps.messaging` | ✔ | ✔ | ✔ | Share sheet |
| **Element** | `im.vector.app` | ✔ | ✔ | ✔ | Share sheet |

### Known Issues & Workarounds

| Issue | Explanation / Workaround |
| --- | --- |
| **WhatsApp Audio Stickers** | WhatsApp does not include audio tracks in shared `.webp` sticker files. They are imported as standard stickers without audio. |
| **WhatsApp `.was` Stickers** | WhatsApp's Lottie vector sticker format (`.was`) is unsupported and skipped during library reloads. |
| **WhatsApp Chat GIFs Exporting as Static Images** | Sharing a GIF directly from a WhatsApp chat bubble may export only a static JPEG thumbnail. Open the GIF full-screen before sharing, or copy the looping `.mp4` from `Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Animated Gifs/`. |
| **Animated WebP Flattening in Signal / Telegram** | Use the built-in **Convert WebP As → GIF (Animated)** option on the Share-to-Import screen when importing animated `.webp` stickers. |
| **Apps Without Direct Keyboard Media Input** | Apps such as Gmail, Reddit, or Notion automatically fall back to Android's share sheet (`ACTION_SEND`). |

## Kotlin, SDK & Build Stack

- **Language**: Kotlin `2.1.10`
- **JDK**: 17 (Temurin)
- **Gradle / AGP**: Gradle `8.12.1` / Android Gradle Plugin `8.5.2`
- **Target & Compile SDK**: API 35 (Android 15)
- **Minimum SDK**: API 26 (Android 8.0 Oreo)

## Gradle Tasks

- `./gradlew assembleDebug` — Build a debug APK
- `./gradlew assembleRelease` — Build a release APK
- `./gradlew ktlintCheck` — Run `ktlint` style checks across the Kotlin codebase

## Building From Source

### Using the Command Line

1. Clone the repository:
   ```bash
   git clone https://github.com/al-ism/Android.Reactions.git
   cd Android.Reactions
   ```
2. Build the debug or release APK:
   ```bash
   ./gradlew assembleDebug
   # or
   ./gradlew assembleRelease
   ```
3. Find the generated APK in `app/build/outputs/apk/debug/` or `app/build/outputs/apk/release/`.

### Using Android Studio

1. Download and install [Android Studio](https://developer.android.com/studio/).
2. Clone or download this repository and open the project folder via **File → Open**.
3. Let Gradle sync with JDK 17 and run or build the `app` configuration.

## License & Acknowledgments

This project is licensed under the **MIT License** — see [LICENSE.md](/LICENSE.md) for details.

- Forked from [Android.EweSticker](https://github.com/FredHappyface/Android.EweSticker) © FredHappyface and Randy Zhou.
- Icons: [Material Symbols](https://github.com/google/material-design-icons) by Google, [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0).
