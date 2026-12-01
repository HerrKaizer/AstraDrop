# AstraDrop

**Tap-to-share between Android and iPhone, with nothing to install on the iPhone.**

![Up to 850 Mbps](https://img.shields.io/badge/speed-up%20to%20850%20Mbps-e0a84c) ![Android 14+](https://img.shields.io/badge/Android-14%2B-3ddc84) ![iPhone: nothing to install](https://img.shields.io/badge/iPhone-nothing%20to%20install-555555)

Hold the iPhone against the back of your Android phone. Safari opens a page served by the phone itself, and you send photos, videos, files and text in both directions over your own Wi-Fi or the phone's hotspot. No cloud, no account, full quality.

---

## How it works

1. **Add** photos, videos, files or text in AstraDrop, or use **Share → AstraDrop** from any app.
2. **Connect** the iPhone to the same Wi-Fi, or to the hotspot AstraDrop turns on for you.
3. **Tap** the iPhone against the back of the phone near the camera, or scan the QR code.

The iPhone gets a page where it can save everything to Photos or Files, and send its own files back.

---

## Features

**Sharing**
- Tap (NFC), QR code or an optional PIN to connect
- Both directions: the iPhone can send photos, videos, files and text back
- Several devices at once, each with its own progress

**On the iPhone**
- Save everything to Photos or Files in one tap
- Swipe through photos and videos, ♥ the ones you want
- Large downloads resume if they get interrupted

**Photos and videos**
- Optional compression that keeps date and location
- Each device chooses compressed or original for itself
- RAW (DNG) photos converted to JPEG

**Devices**
- Shows who's connected by model name, e.g. *Samsung Galaxy S25* or *vivo X300 Ultra*
- Each tap or scan lets in one device; optional approval and trusted devices
- Remove a device at any time

**Everything else**
- Light and dark themes
- 9 languages: English, Russian, German, Spanish, French, Italian, Portuguese, Polish, Chinese
- Optional Automatic NFC, which turns NFC on while sharing and off afterwards

---

## Speed

Measured with 1 GB transfers:

| Connection | Speed |
|---|---|
| Home Wi-Fi (Wi-Fi 5) | ~250 Mbps |
| Phone hotspot | ~650 Mbps |
| Phone hotspot, phone's Wi-Fi off | ~840 Mbps |

On home Wi-Fi every byte passes through the router twice. The hotspot connects the two phones directly, which is why it's much faster.

---

## Requirements

- Android 14 or newer
- Any iPhone with Safari; nothing to install
- NFC for tapping; without it, use the QR code

---

## Good to know

- **Both screens must be on** when you tap. On the iPhone, close the Camera and Wallet apps first.
- **Public and hotel Wi-Fi** often stop devices from seeing each other. Use the hotspot there.
- **Saving straight to Photos** needs the iPhone to be online once, to switch the page to HTTPS. You can turn this off in Settings to stay fully offline.
- **Very large files** go to Files instead of Photos. Safari has to hold a file in memory to save it to Photos, and the limit depends on the iPhone.

---

## Building

Plain Gradle: AGP 8.7, Kotlin 2.0, no AndroidX.

```
gradle testReleaseUnitTest assembleRelease
```

The APK lands in `app/build/outputs/apk/release/`.

<details>
<summary>Release signing</summary>

Create a release keystore once, so later versions install over earlier ones:

```
keytool -genkey -v -keystore astradrop-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias astradrop
```

Then add `keystore.properties` (git-ignored) next to `settings.gradle.kts`:

```properties
storeFile=astradrop-release.jks
storePassword=your-store-password
keyAlias=astradrop
keyPassword=your-key-password
```

In CI, set `ASTRADROP_STORE_FILE`, `ASTRADROP_STORE_PASSWORD`, `ASTRADROP_KEY_ALIAS` and `ASTRADROP_KEY_PASSWORD` instead.
</details>

<details>
<summary>Tools</summary>

- `tools/hotspot-speed.ps1`: measures the hotspot's top speed with a PC connected to it
- `art/mkdb.js`: rebuilds the device-name table
</details>

---

## Credits

- Font: **Google Sans Flex**, SIL Open Font License (`app/src/main/assets/fonts/GoogleSansFlex-OFL.txt`)
- Libraries: ZXing core, libadb-android, Conscrypt
- Device names: Google Play's supported-devices list and [MobileModels](https://github.com/KHwang9883/MobileModels) (CC BY-NC-SA 4.0). The table built from them is shared under the same licence; see `app/src/main/assets/devices-NOTICE.txt`.
