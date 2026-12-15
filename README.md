<div align="center">

  <img src="assets/brand/app_logo_wordmark.png" alt="Nuvio" width="300" />

  <p>
    A free, open-source media app for your phone, your desktop, and the TV you already own.
    <br />
    Bring your own sources. Nuvio turns them into a library with artwork, ratings, subtitles, and your place saved on every screen.
  </p>

  [Website](https://nuvio.tv) · [GitHub releases](https://github.com/NuvioMedia/NuvioTV/releases/latest) · [Support Nuvio](https://nuvio.tv/support)

</div>

## Usenet backup and restore · fork preview

**[Guide, screenshots and test build instructions](./usenet-backups/README.md)**

Open **Settings → Integrations → Usenet → Import and export**. Copy your search and
playback preferences without sharing your sources, or move your full Usenet setup
in a passphrase-encrypted file. Transfer it with a TV file picker or a phone.
Already editing from your phone? [Use the same session](./usenet-backups/README.md#already-editing-from-your-phone) to save or open a backup from phone storage.

[![Export Usenet settings: Settings only or Include credentials](./usenet-backups/screenshots/options.png)](./usenet-backups/README.md)

This feature is on `feat/usenet-settings-transfer` in this fork. The links and clone
command below are for the upstream app, not this test build.

## Get Nuvio TV

- [Android TV on Google Play](https://play.google.com/store/apps/details?id=com.nuvio.app)
- [Android TV APK](https://github.com/NuvioMedia/NuvioTV/releases/latest)

## Build from source

```bash
git clone https://github.com/NuvioMedia/NuvioTV.git
cd NuvioTV
./gradlew :app:assembleFullDebug
```

Nuvio TV is built with Kotlin, Jetpack Compose, TV Material 3, and Media3. Development requires Android Studio, a JDK, and the Android SDK.

## License

[GNU General Public License v3.0](./LICENSE)
