# Usenet backup and restore for Nuvio TV

Move your setup to another TV, or share your search and playback preferences without giving anyone access to your Usenet accounts.

**Settings → Integrations → Usenet → Import and export** · [Try it](#try-it) · [Build this branch](#build-this-branch) · [Test results](#test-results)

![Export Usenet settings with Settings only selected and Include credentials below it](screenshots/options.png)

| Choose | What the file contains | What importing it changes |
| --- | --- | --- |
| **Settings only** (default) | Readable JSON with search, filters, ranking, custom rules and playback. No providers, indexers, logins or API keys. | Applies the preferences. Keeps existing sources, credentials, source-specific filters, custom labels, User-Agent overrides and the Usenet on/off switch. |
| **Include credentials** | An encrypted file with those preferences plus the active profile’s providers, indexers, URLs, order, logins, API keys and overrides. | After you unlock it, choose **Settings only** or **Include credentials**. The second choice **replaces** the profile’s saved sources and credentials rather than merging them. |

Both modes apply playback settings to the **whole TV**. Neither includes Nuvio sign-in details, other profiles, addon URLs, watch history, statistics or cache files. Check any free text you wrote in custom rules before sharing a readable file.

## Try it

In the test APK, open **Nuvio Debug** and choose **Continue without account**. Use a spare profile and made-up source details for testing. You don’t need a working provider to transfer a backup.

### 1. Export

Open **Import and export** in Usenet settings. Select **Export Usenet settings** with the remote and choose a mode. For **Include credentials**, enter the same 12–256 character passphrase twice on the TV. Keep it separate from the backup. A lost passphrase cannot be recovered.

| Find the actions | Protect a full backup |
| --- | --- |
| ![Usenet screen with Export Usenet settings focused above Import Usenet settings](screenshots/settings.png) | ![Protect your backup with blank passphrase and confirmation fields](screenshots/protect.png) |

### 2. Transfer the file

- **Files on this TV** opens the Android file picker. Pick local storage or a USB drive if your TV supports it.
- **Use a phone** works without a TV file manager. Connect both devices to the same **trusted Wi-Fi** and scan the TV’s QR code. Download the file on export, or choose it and tap **Send backup to TV** on import. The link allows one transfer and expires after three minutes or when you close the QR screen.

The phone connects directly to the TV over local HTTP, not a cloud service. Settings-only JSON travels in plain text. A protected backup stays encrypted. **Enter the passphrase only on your TV**, never on the phone page.

| TV: choose a destination | Phone: send a file back |
| --- | --- |
| ![Save Usenet backup with Files on this TV and Use a phone](screenshots/save.png) | <img src="screenshots/phone-upload.png" alt="Mobile browser with a file picker and Send backup to TV button; no password prompt" width="195" /> |

### 3. Review and restore

Select **Import Usenet settings** and open the file. Unlock an encrypted backup on the TV, then choose how much to restore. The confirmation shows which settings will change and, for full restores, how many sources will replace yours. Select **Cancel** to leave everything untouched or **Import** to apply it.

| Choose what to restore | Confirm the replacement |
| --- | --- |
| ![Import choices with Settings only focused so saved credentials are kept](screenshots/import-options.png) | ![Confirmation showing one test provider and one test indexer, optional private network access off, and Cancel focused](screenshots/review.png) |

A backup cannot silently grant access to private network addresses. Enable **Allow self-hosted servers** only for servers you trust. On a new profile, you may still need to turn on Built-in Usenet and accept the first-use notice.

**Quick check:** export a settings-only file, change a search filter, and import the file. The filter should return to its saved value without replacing any sources. Repeat with an encrypted file and a test source. A wrong passphrase should leave everything unchanged. After unlocking it, only **Include credentials** should restore the saved source.

### How the file is protected

Version 1 uses AES-256-GCM with a fresh nonce and a key derived from the passphrase using PBKDF2-HMAC-SHA256 (600,000 iterations and a random salt). The app validates the file before writing, rejects unsupported versions and files over 768 KiB, and checks that the destination profile and settings haven’t changed since review. It re-encrypts sources with the destination TV’s Android Keystore key and saves the replacement together with playback settings. See [format and scope](../BUILT_IN_USENET.md#import-and-export).

## Build this branch

This is a fork preview based on [NuvioMedia/NuvioTV `dev` at `0f7486f`](https://github.com/NuvioMedia/NuvioTV/commit/0f7486f96b62526954001336e74910a779c14e0e), not an official release. Use a fresh clone, Bash, JDK 17, Python 3, OpenSSL and an Android SDK with platform 36 and `ANDROID_HOME` set. These steps build a guest-only test APK using a temporary signing key.

```bash
set -eu
git clone --branch feat/usenet-settings-transfer --single-branch https://github.com/haaihond/NuvioTV.git
cd NuvioTV

# Test-only placeholders, no production account or API keys.
test ! -e local.dev.properties
printf '%s\n' 'NUVIO_SUPABASE_URL=https://nuvio-test.invalid' \
  'NUVIO_SUPABASE_ANON_KEY=synthetic-backup-test' > local.dev.properties

# fullDebug uses the release signing configuration. Point it at a throwaway key.
export NUVIO_RELEASE_STORE_FILE="$(mktemp -d)/tv-test.jks"
export NUVIO_RELEASE_KEY_ALIAS=androiddebugkey
export NUVIO_RELEASE_STORE_PASSWORD="$(openssl rand -hex 16)"
export NUVIO_RELEASE_KEY_PASSWORD="$NUVIO_RELEASE_STORE_PASSWORD"
keytool -genkeypair -storetype JKS -keyalg RSA -keysize 2048 -validity 3650 \
  -keystore "$NUVIO_RELEASE_STORE_FILE" -alias "$NUVIO_RELEASE_KEY_ALIAS" \
  -storepass:env NUVIO_RELEASE_STORE_PASSWORD -keypass:env NUVIO_RELEASE_KEY_PASSWORD \
  -dname "CN=Nuvio TV local test"

python3 native/usenet/scripts/fetch_prebuilts.py
python3 native/usenet/scripts/check_prebuilts.py
./gradlew :app:testFullDebugUnitTest --tests '*UsenetBackup*' :app:assembleFullDebug --max-workers=2
```

Install `app/build/outputs/apk/full/debug/app-full-universal-debug.apk` on an Android 7.0+ TV. The test package is `com.nuviodebug.com`, separate from the standard app. Signing in to an account is not part of this test build. A differently signed debug APK cannot update an existing copy of the same debug package.

## Test results

- [Build and selected JVM tests](https://github.com/haaihond/NuvioTV/actions/runs/49580580393): 411 tests passed, including 13 focused backup tests. Six Python checks passed and the bundled Usenet binaries matched all four pinned architecture digests.
- [Android TV checks](https://github.com/haaihond/NuvioTV/actions/runs/49588255157): eight passed on a 1280 × 720 Android TV emulator (API 28). Checks covered D-pad focus and cancellation, encrypted transfer, settings-only restore preserving credentials, private network consent and encrypted re-export. The TV screenshots above are from the running app with synthetic data.
- The QR test read the code in memory and transferred the file via emulator loopback. A separate mobile-sized Chromium test checked upload, download and rejection of a reused link. No physical TV, phone-to-TV Wi-Fi connection, USB picker or live provider was tested.

These are targeted checks, not the whole project suite. The temporary TV test runner excluded an unrelated upstream test, `TrackingSettingsOverviewTest.kt`, because it omits a required `onSync` argument. The application and that existing test are unchanged by this workaround. The fork’s original workflow was restored after verification.
