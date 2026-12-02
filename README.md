# AstraDrop

**Tap your iPhone to your Android. Your photos are already there.**

Hold an *iPhone* against the back of your *Android* and Safari opens your photos, videos and files, ready to save. Full quality, both directions, up to **850 Mbps**.

*Nothing to install on the iPhone. No cloud. No account. No cables.*

**[⬇ Download the latest version](https://github.com/HerrKaizer/AstraDrop/releases/latest)** (the `.apk` file under *Assets*)

> Made and tested on a vivo X300 Ultra with OriginOS 7. AstraDrop is built for any Android 14+ phone, but other brands haven't been tested yet. If something doesn't work on yours, see [Something doesn't work](#something-doesnt-work).

## Why AstraDrop

- **Just tap.** Hold the phones together and the iPhone opens the page by itself. No NFC? Scan the QR code instead.
- **Really fast.** Over the phone's hotspot the two phones talk directly: **~650 Mbps**, and up to **850 Mbps**. A 1 GB video takes **seconds**, not minutes.
- **Full quality.** Originals, with date and location. Want smaller files? **Compress** per device, and RAW photos arrive as JPEG.
- **Both ways.** The iPhone sends photos, videos, files and text back with one tap.
- **Straight to Photos.** *All to Photos* saves everything in one go. Or swipe through the photos and videos, ♥ the ones you want and save just those.
- **Several devices at once,** each with its own progress and shown by model name where the browser tells it (*Galaxy S25*, *vivo X300 Ultra*). New devices can wait for your OK, and the ones you trust come straight in.
- **Private by design.** Your files go from phone to phone over your own network. Nothing is uploaded anywhere.

## Autopilot: less tapping

Optional, and **powered by SolEngine**. A one-time, two-minute setup, no root and no computer:

- **Auto NFC.** NFC turns on when you open AstraDrop and off when you close it.
- **Auto hotspot.** One tap on *Hotspot* turns your hotspot on and shows a code the other device scans once. It goes off again when sharing stops.
- **Fast hotspot** *(beta)*. Some phones put their hotspot on slow 2.4 GHz while on Wi-Fi. AstraDrop moves it to 5 GHz for you.
- **Auto permissions.** Notifications, background running and the NFC pill are allowed for you, and Autopilot comes back by itself after a restart.

Each part has its own switch in Settings → Autopilot.

## Install

1. **Download** the `.apk` from the [latest release](https://github.com/HerrKaizer/AstraDrop/releases/latest).
2. **Open it** and allow installing from this source when your phone asks. On vivo, keep the screen unlocked while it installs, or it gets rejected.
3. **Open AstraDrop.** A short tour shows how tapping works.
4. **Optional:** Settings → Autopilot → **Set up**. AstraDrop walks you through it with steps for your phone's brand.

## How to share

1. **Add** photos, videos, files or text in AstraDrop, or use **Share → AstraDrop** from any app.
2. **Connect** the iPhone to the same Wi-Fi, or to your phone's hotspot (tap *Hotspot* for a code it can scan).
3. **Tap** the iPhone against the back of the phone near the camera, or let it scan the QR code.

## Updating

AstraDrop checks for new versions twice a day and tells you when one is out. Download it and install it over the one you have; **don't uninstall first**, or your settings are gone.

## Speed

Measured with 1 GB transfers:

| Connection | Speed |
|---|---|
| Home Wi-Fi (Wi-Fi 5) | ~250 Mbps |
| Phone hotspot | ~650 Mbps |
| Phone hotspot, phone's Wi-Fi off | up to 850 Mbps |

On home Wi-Fi every byte passes through the router twice. The hotspot connects the two phones directly, which is why it's so much faster.

## Good to know

- **Both screens must be on** when you tap, and AstraDrop must be open. On the iPhone, close the Camera and Wallet apps first.
- **Public and hotel Wi-Fi** often stop devices from seeing each other. Use the hotspot there.
- **Saving straight to Photos** needs the iPhone to be online once, to switch the page to HTTPS. Over a hotspot with mobile data that just works. To stay fully offline, turn off *HTTPS for Photos* in Settings.
- **Very large files** go to Files instead of Photos. Safari has to hold a file in memory to save it to Photos, and the limit depends on the iPhone.

## Questions

### What do I need?

An Android 14+ phone, ideally with NFC (without it, use the QR code), and any iPhone with Safari.

### Is Autopilot safe?

SolEngine runs over *Wireless debugging*, a switch built into Android. It only connects AstraDrop to your own phone, nothing goes over the internet, and your phone isn't rooted. To undo it, turn off *Developer options* in Settings.

### Something doesn't work

Settings → **Copy diagnostics**, then [open an issue](https://github.com/HerrKaizer/AstraDrop/issues/new) and paste it in. It says which phone and Android version you have and what the engine did. It contains no files, links, network names or passwords.

## Privacy

AstraDrop collects no data: no accounts, analytics, ads or tracking. Files never leave your network. It goes online for two things only:

- **Update check:** asks GitHub for the latest release, twice a day.
- **HTTPS for Photos:** downloads a free certificate from [local-ip.sh](https://local-ip.sh) every couple of months, and the iPhone looks up the phone's address there. Turn *HTTPS for Photos* off and AstraDrop never goes online for this.

## For techies

### How a tap works

- The phone runs its own **HTTP server** (and an HTTPS one when available) and serves a page with a random link.
- **NFC:** AstraDrop emulates an NFC Forum Type 4 tag (host card emulation, AID `D2760000850101`) that holds the link. The iPhone reads it like any NFC tag and opens Safari. AstraDrop asks to be the preferred service only while it's on screen, so it never fights payment apps.
- **HTTPS:** [local-ip.sh](https://local-ip.sh) maps names like `192-168-0-103.local-ip.sh` to local addresses and publishes a matching Let's Encrypt certificate. With it, Safari treats the page as secure and lets it save straight to Photos.

### SolEngine

Normal apps can't switch NFC, start the hotspot or grant themselves permissions. The **shell user** (uid 2000, what `adb shell` runs as) can, and SolEngine gets there without root or a computer:

1. During setup, AstraDrop pairs with the phone's **own** `adbd` over Wireless debugging (ADB over TLS), found over mDNS on `127.0.0.1`. The key stays in AstraDrop's private storage.
2. Over that connection it starts `AstraDaemon` from AstraDrop's own APK with `app_process`, as uid 2000. The daemon listens on `127.0.0.1:47331` and only answers AstraDrop (HMAC handshake).
3. **NFC** goes through the NFC service, the **hotspot** through the tethering service, and **Fast hotspot** changes the hotspot band only while it runs. The user's band is kept on disk and put back, even after a reboot.
4. After a reboot a background job restarts the engine as soon as the phone is on Wi-Fi (Android only allows Wireless debugging there). After an update the engine restarts itself from the new APK.

Android skins differ in where things are. `Skin.kt` keeps each brand's setup steps and settings pages in one place: vivo, Xiaomi, Samsung, Oppo/OnePlus/Realme, Honor, Huawei, Tecno/Infinix/itel, Motorola and Nothing. Each one falls back to the standard Android page.

### Building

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

## Credits

- Font: **Google Sans Flex**, SIL Open Font License (`app/src/main/assets/fonts/GoogleSansFlex-OFL.txt`)
- Libraries: ZXing core, [libadb-android](https://github.com/MuntashirAkon/libadb-android), Conscrypt
- Device names: Google Play's supported-devices list and [MobileModels](https://github.com/KHwang9883/MobileModels) (CC BY-NC-SA 4.0). The table built from them is shared under the same licence; see `app/src/main/assets/devices-NOTICE.txt`.
