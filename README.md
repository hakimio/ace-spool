# ACE Spool

Android app that reads and writes the NFC tags on Anycubic ACE filament spools, and keeps a list of your spools.
It works offline. Needs Android 7 or newer and a phone with NFC.

<p>
  <img src="docs/screenshots/scan.png" width="200" alt="Scanned tag with filament details and chip information">
  <img src="docs/screenshots/write.png" width="200" alt="Form for writing a tag">
  <img src="docs/screenshots/spools.png" width="200" alt="List of saved spools">
  <img src="docs/screenshots/filament.png" width="200" alt="Filament details from the offline catalogue">
</p>

## Build

You need JDK 17 or newer (Gradle itself runs on Java 25 and downloads it if it is missing) and the Android SDK
(platform 37, build-tools 37.0.0). Put the SDK path in
`local.properties`, for example `sdk.dir=C:/Users/you/Android/Sdk`.

```
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Run the tests with `./gradlew testDebugUnitTest`.

## Install

**By file:** copy the APK to the phone, open it, and allow installs from that app when Android asks.

**By USB:** turn on USB debugging on the phone, connect it, and run:

```
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

`adb` is in the SDK's `platform-tools` folder.

## Use

- **Scan:** hold a tag to the back of the phone. You see the chip, UID, filament details and a full dump, which you can
  copy or share. If contact is lost early, it shows what it could read and marks the rest *Not read*. *Clone this tag* loads it into the write form, and *Open a copied dump* does the same from text.
- **Write:** fill in the form or pick something under *Start from*, tap *Write tag*, then hold the tag to the phone.
  The app reads everything back and tells you whether it matches.
- **Filaments:** your spools, and *Find filament* to search about 6,700 filaments offline.

Only pages 0x04–0x27 are ever written. The UID, lock and config pages are never touched. Locked and
password-protected tags are refused before anything is written.

**SKU:** the ACE seems to accept a tag only if it has a real Anycubic SKU, so for other brands the app suggests the
closest Anycubic one, going by colour first. Anycubic has few ABS, ASA and TPU colours, so there the SKU's colour can
differ. The filament's own colour is always written to the tag as well. This comes from
[one person's experiments](https://github.com/mrRobot62/anycubic_filament_sku_sniffer), not from Anycubic.

## 3D Filament Profiles account (optional)

Tap the person icon and paste an API key from [3dfilamentprofiles.com](https://3dfilamentprofiles.com/docs/api)
(a paid feature there). You can then search their database and sync spools. The key is stored encrypted on the phone.
Only spools added from their search can be synced. Others stay on the phone.

## Maintenance

- Refresh the offline catalogue: download [filaments.json](https://donkie.github.io/SpoolmanDB/filaments.json), then run
  `python tools/build_catalog.py filaments.json`.
- Build against another API server: add `-PapiBase=http://10.0.2.2:8099/api/v1`. An `http` address also allows
  unencrypted traffic, so use it only for testing.

## License

Copyright (C) 2026 Tomas Rimkus

[GNU General Public License v3.0](LICENSE) (GPL-3.0-only). In short (the license text is what counts):

- You may use, fork, change and share the app, also commercially.
- If you share the app or a changed version, you must do so under the same license and make the source code available.
- It comes without warranty, and the author is not liable for damages.

Third-party parts are listed in [NOTICE.md](NOTICE.md).
