# Usenet backup and restore for Nuvio TV

Move your setup to another TV, or share your search and playback preferences without giving anyone access to your Usenet accounts.

**Settings → Integrations → Usenet → Import and export** · [Try it](#try-it) · [Already editing on your phone?](#already-editing-from-your-phone) · [Build this branch](#build-this-branch) · [Test results](#test-results)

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

## Already editing from your phone?

Open the **Import and export** tab in the phone browser you already paired with **Set up from phone**. You don’t need to scan a second QR code.

- **Export to your phone:** select **Settings only** or **Include credentials**, then tap **Request export on TV**. On the TV, approve the settings-only file or create a passphrase for the encrypted file. Back on the same phone page, tap **Download backup** to save it to your phone.
- **Import from your phone:** tap **Choose File** to open your phone’s file picker, then **Send backup to TV**. Enter any passphrase on the TV, choose what to restore and confirm there. Existing providers, indexers and credentials are only replaced if you explicitly select **Include credentials** and approve.

The linked editor stays open during the transfer. It handles one backup request at a time. A request or approved download expires after three minutes; each download works once. Closing the TV editor, leaving its settings screen or switching profiles ends the session. Use trusted Wi-Fi. The passphrase never goes to the phone.

| Existing phone editor | TV approval |
| --- | --- |
| <img src="screenshots/paired-phone-editor.png" alt="The same linked Usenet phone editor with an Import and export tab, two export choices, and a Choose File button" width="290" /> | ![The TV asks to approve a settings-only export requested by the paired phone; Cancel is focused](screenshots/paired-tv-approval.png) |
| <img src="screenshots/paired-phone-import.png" alt="Phone browser reports that the file is sent and asks you to review on the TV" width="290" /> | ![The TV shows an import review for one test provider and one test indexer with private network access still off](screenshots/paired-tv-review.png) |

[See the TV’s passphrase prompt for a paired encrypted export](screenshots/paired-tv-protect.png).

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

Install `app/build/outputs/apk/full/debug/app-full-universal-debug.apk` on an Android 7.0+ TV. The test package is `com.nuviodebug.com`, separate from the standard app. Signing in to an account is not part of this test build. If Android refuses to update a previously installed **Nuvio Debug** because the test signing key changed, export anything you want to keep from that debug app first. Then uninstall only **Nuvio Debug** and install the new APK. Your regular Nuvio TV install is separate.

## Test results

- [APK build and JVM checks](https://github.com/haaihond/NuvioTV/actions/runs/49593518708/job/152717132479): 418 selected JVM tests and 6 Python sidecar checks passed.
- [Android TV and paired Chromium verification](https://github.com/haaihond/NuvioTV/actions/runs/49598227032): 7 Android TV checks passed on a 1280 × 720 API 28 emulator using that exact signed build.
- The paired test used the TV’s actual D-pad dialogs and a 390 × 844 Chromium browser connected to that same emulator. It exported both file types, opened a file from browser storage, verified wrong-passphrase recovery and confirmed both restore scopes on the TV. The direct HTTP checks also verified that a download cannot be claimed twice.
- The screenshots are from the tests and use synthetic data. No physical TV, phone-to-TV Wi-Fi, USB picker or live provider was tested.

The TV build excludes the unrelated upstream `TrackingSettingsOverviewTest.kt` in the temporary runner because it omits a required `onSync` argument. That file and the fork’s original workflow are unchanged. [Earlier standalone transfer checks](https://github.com/haaihond/NuvioTV/actions/runs/49588255157) also passed.
