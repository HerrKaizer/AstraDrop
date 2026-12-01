# AstraDrop Project Rules

- **Version Bump on Every Build:** Before every recompile, release APK build, or `adb install -r` push to a phone, increment `versionCode` (+1) and bump `versionName` in `app/build.gradle.kts`. Vivo/OriginOS rejects package updates if `versionCode` is not incremented.
- **Single Release APK:** Build only `assembleRelease` (`gradle assembleRelease`) unless a debug APK is explicitly requested. `app/build.gradle.kts` signs APKs with the `CN=HerrKaizer` release keystore configured in `keystore.properties` (never commit `keystore.properties` or `*.jks`).
