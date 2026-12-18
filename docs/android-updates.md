# Android pairing and local app updates

## Install or upgrade

Download the APK from [GitHub Releases](https://github.com/medhansh-19/Flix/releases) and open it on Android. Install over a previous build signed with the same key to preserve pairing and drafts.

Open the updated Mac app and choose **Pair a Device**. The QR is now larger,
has crisp integer-sized modules and a white quiet zone, and uses a compact
payload. In Android choose **Pair a Mac → Scan via QR**. The scanner uses
a direct CameraX preview and background QR analysis that keeps only the newest
frame, with no queued camera backlog. It scans the full image and supports tap
to focus. Camera frames stay on the phone. It reports permission and
camera failures instead of silently returning. **Scan from image** can read a
photo or screenshot of the Mac code without opening the camera. Copyable JSON
pairing details remain supported.

The Mac pairing window has **New QR Code** for expired codes. Opening Flix
again reveals pairing only when no devices are paired.

After choosing **Enter pairing details**, the green primary button becomes
**Pair via pairing details**, enabled when details are entered. **Scan via QR**
is the secondary action and opens the camera without discarding typed details.

## Publish the next Android version

From the Flix repository:

```sh
python3 scripts/publish-android.py --notes "Describe the changes"
```

For a synced checkout, pass `--build-directory` with a path under
`~/Library/Caches/Flix-Android/app-build` to keep generated build files local.
Direct Gradle builds accept the equivalent `-PflixBuildDirectory=/absolute/path`.

The command:

1. Builds a nondebuggable release APK signed with the certificate used by the
   initial sideloaded app.
2. Increments the version code beyond the last publication. The display version
   defaults to `android/version.properties`; `--version-name` can override it.
3. Verifies the package and signing certificate, then publishes an immutable APK
   and atomically replaces the local update manifest.
4. Saves the latest shareable APK as `~/Documents/Flix-Android.apk` and an
   archive under `.build/releases/`.

Keep the Mac Flix app open and both devices on the same reachable Wi-Fi. There
is no separate update server or public upload to configure.

The first publish preserves the original development signing key under
`~/Library/Application Support/Flix/AndroidSigning/`. Keep this private folder
and back it up when moving the development setup. A replacement key cannot update
an app signed by the previous key. The publisher refuses a certificate mismatch.

## On the phone

- While Flix is visible, it checks the paired Mac every 20 seconds and shows
  **Flix update available** for a newer version. Tap **Download update**, then
  **Install update**.
- Android may ask you once to allow installation from Flix. Its normal package
  installer still asks you to confirm each update; Flix does not silently install.
- **Later** suppresses the automatic prompt for that version. Open **Updates**
  to review it again or check manually.
- In Updates, **Notify me when Flix is closed** enables periodic background
  notices and requests Android's notification permission where required.
  Android schedules these checks at a minimum 15-minute interval and may delay
  them for power/network reasons. A background notice opens the update screen
  when tapped; no background window interrupts another app.
- Outside the local network, or while the Mac sleeps, automatic checks wait.
  The APK in Documents remains available for WhatsApp/manual installation.

Update prompts wait while a transfer is sending or another Flix dialog is open.
The update dialog disarms wrist sending.

## Verification and trust

Updates use the same exact TLS certificate pin and paired-device credential as
transfers. Both metadata and APK downloads require authorization. Redirects,
public mirrors and arbitrary download URLs are not accepted.

The phone verifies download size and SHA-256, package ID, increasing version,
supported Android version, and the installed app's signing certificate before
offering installation. It checks again before handing the file to Android.
A valid hash alone is insufficient; a differently signed APK is rejected.
Partial downloads are removed and old cached update files expire.

Tests cover a Mac-generated QR at several image sizes, QR-image pairing with TLS
pinning and Mac approval, camera preview startup, authenticated immutable APK
streaming, automatic update prompt, downloaded APK/signature verification,
tampered bytes, a different signing key, and native installer intent resolution.

Physical camera optics on the user's phone, the allow-installation settings
screen, installation confirmation, and Android background scheduling still need
a real-phone check. The emulator test does not claim those passed.

## Repeat the integration tests

Build Android debug and test APKs. Publish a higher version into an isolated
test directory, then run against an explicitly selected emulator:

```sh
./android/gradlew -p android :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
python3 scripts/publish-android.py --directory .build/update-test-publication --version-code 28 --notes "Test fixture"
python3 scripts/tests/verify-qr-updates.py --serial emulator-5554
python3 scripts/tests/verify-receiver.py --lan
```

If the isolated directory already contains version 28, omit `--version-code` to
increment it, or choose a higher code. The candidate must be newer than the
debug app being tested. Tests do not install over the running instrumentation;
they verify the standard installer handoff and update compatibility.
