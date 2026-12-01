# AstraDrop

Send photos, videos, files and text between an Android phone and an iPhone, with nothing installed on the iPhone. Hold the iPhone against the back of the Android phone and Safari opens a page that the phone serves itself. No cloud, no account and no website. Everything moves directly over local Wi-Fi or the phone's own hotspot, at full quality.

## Requirements
- Android 14 or newer (portrait UI, punch-hole display for the optional NFC status pill).

## Features
- **Tap, scan, or PIN.** The phone acts as an NFC tag that holds the link. You can also scan a QR code or set an optional 4–8 digit access PIN.
- **Both directions.** The iPhone or browser can save what you share, and send its own photos, videos, files and text back (with drag-and-drop, clipboard paste, chunked resumable uploads, and cancel/retry).
- **Saving on the iPhone.**
  - One tap saves everything to Photos or Files.
  - ♥ marks favourites, with a ♥ filter and full-screen pinch-to-zoom + EXIF info (`ⓘ`).
  - Big ZIP downloads resume if they get interrupted and preserve shared folder paths.
- **Photos & Videos.**
  - Configurable compression presets (High / Balanced / Compact) from the phone or web viewer, keeping date and location.
  - RAW (DNG) photos are converted to JPEG (toggleable in Settings).
  - HDR / AV1 video badges warn when an older device may prefer downloading to Files.
- **Network.**
  - Works on a shared Wi-Fi network, with a copyable URL and a built-in connection troubleshooter.
  - Without Wi-Fi, it can start its own network or turn on your hotspot, and shows a Wi-Fi QR code for the iPhone.
- **Several devices at once.** Each device picks Compress / Original for itself; compressing on one iPhone doesn't change what another gets. Compressing on the phone applies to everyone.
- **Device names.** Android phones show their model name (e.g. "Samsung Galaxy S25", "vivo X300 Ultra") from a bundled table of ~43,000 model codes. Safari never tells the model, so iPhones are named only where the screen size proves it (iPhone Pro Max, iPhone Air, iPhone Plus, iPhone Duo); otherwise just "iPhone". Tap a device's name to rename it.
- **Security & Trust.** Each tap or QR code lets in one device. You can require approval before a device joins, remember trusted devices, see live transfer speed/ETA, cancel active transfers, and remove devices.
- **History & Queue.** Persistent share queue (including folders), custom save folder name, and searchable received history with multi-select Share/Delete.
- **Automatic NFC (optional).** A small built-in helper, paired once over wireless debugging, turns NFC on while you share and off afterwards.
- **Other.** Light and dark themes, and 9 languages (English, Russian, German, Spanish, French, Italian, Portuguese, Polish, Chinese). The iPhone page can follow the iPhone's own language.

## Using it
1. Install the APK and open AstraDrop. Allow notifications, which keep sharing running in the background.
2. Add files in the app, or from any app use **Share → AstraDrop**.
3. Make sure both phones are on the same network, or let AstraDrop start one and scan its Wi-Fi QR code with the iPhone.
4. With AstraDrop open, hold the top of the iPhone against the back of the Android phone near the camera, then tap the banner. If the banner doesn't show, use the link QR code.

## Notes
- Both screens must be on. For background NFC reading, the iPhone's Camera and Wallet apps must be closed.
- Public or hotel Wi-Fi often blocks devices from seeing each other. Use your own network there.
- Speed: measured on a Wi-Fi 5 home network about 250 Mbps (both devices share the router's airtime); over the phone's hotspot about 650 Mbps, or about 840 Mbps with the phone's own Wi-Fi off (`tools/hotspot-speed.ps1` measures it).
- Saving to Photos holds each file in Safari's memory, so files over a per-iPhone limit (starts at 300 MB, learns from successes and crashes) go to Files instead.
- Saving straight to Photos needs the iPhone to be online once: the page switches to HTTPS using a public `local-ip.sh` certificate (fetched once and cached; you can disable **HTTPS for Photos** in Settings to stay 100% offline).

## Building & Release Signing
This is plain Gradle (AGP 8.7, Kotlin 2.0, no AndroidX). Its dependencies are ZXing core, libadb-android and Conscrypt.
```
gradle testReleaseUnitTest assembleRelease
```
The release APK output is `app/build/outputs/apk/release/app-release.apk` (or `app-release-unsigned.apk` / debug-signed fallback if no release keystore is configured).

For public GitHub releases, create a persistent release keystore once (so future releases can upgrade in place without uninstalling):
```
keytool -genkey -v -keystore astradrop-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias astradrop
```
Then create `keystore.properties` (git-ignored) at the project root:
```properties
storeFile=astradrop-release.jks
storePassword=your-store-password
keyAlias=astradrop
keyPassword=your-key-password
```
(Or pass `ASTRADROP_STORE_FILE`, `ASTRADROP_STORE_PASSWORD`, `ASTRADROP_KEY_ALIAS`, `ASTRADROP_KEY_PASSWORD` as environment variables in CI.)

The font is Google Sans Flex, under the SIL Open Font License (`app/src/main/assets/fonts/GoogleSansFlex-OFL.txt`).

The device-name table (`app/src/main/assets/devices.tsv`, rebuilt with `art/mkdb.js`) comes from Google Play's supported-devices list and from [MobileModels](https://github.com/KHwang9883/MobileModels) (CC BY-NC-SA 4.0); the table is shared under that same licence. See `app/src/main/assets/devices-NOTICE.txt`.
