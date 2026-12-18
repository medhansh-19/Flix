# Flix

Send screenshots, photos, videos, documents, links and text from Android to a Mac over the local network. Each item lands in its own temporary preview. You can keep typing while it arrives.

## Install

Download both files from [GitHub Releases](https://github.com/medhansh-19/Flix/releases). Sign in with an account that has repository access. The ZIP labeled **Source code** is for developers.

1. **Mac running macOS 14 or later** — Download the universal macOS ZIP for Apple silicon or Intel. Double-click it, move Flix.app to Applications, then open it. Look for Flix in the menu bar. Quit any older copy first.
2. **Mac permissions** — Allow local network access and incoming connections if prompted. If you declined, check System Settings → Privacy & Security → Local Network and Network → Firewall → Options. Launch at Login is optional.
3. **Android 8 or later** — Download the APK on your phone, open it from Downloads and choose Install. If prompted, allow the browser or file manager to install unknown apps. You can turn that permission off after installation. Open Flix.

The Mac preview is ad-hoc signed and unnotarized. If macOS blocks it, verify the download against the release checksums before deciding whether to use **System Settings → Privacy & Security → Open Anyway**. If your organization restricts installation, ask its administrator.

## Pair and send your first screenshot

1. Put the phone and Mac on the same local network. Keep the Mac awake. In its Flix menu, choose **Pair a Device…**.
2. On Android, tap **Pair a Mac → Scan via QR**. Allow camera access and scan the Mac screen. Alternatively, use **Scan from image** or choose **Copy Pairing Details** on the Mac and paste the details privately into **Enter pairing details** on Android. Approve the named phone on the Mac.
3. Take a screenshot and choose **Share → Flix** from Android’s screenshot toolbar or gallery. Sharing an individual item works without granting library, overlay or Accessibility access.
4. Wait for the preview to be ready. Hold still briefly, then flick the phone’s top edge away from you once. You can also swipe up or tap **Send to Mac**. A gyroscope enables wrist flick. A rotation sensor enables directional aim. Try **Motion diagnostics** to practice without sending.
5. On the Mac, wait for **Ready**. At 100% the receiver may still be verifying the original. Drag the preview to Finder or choose **Save As…** for a permanent copy. Use **Copy Image** to paste or **Dismiss** to discard. Copying or saving closes the card. Temporary items expire after 24 hours.

Flix accepts PNG, JPEG, MP4, PDF, TXT, plain text and HTTP/HTTPS links. Verified links open in Safari. A batch can contain up to 16 items, 2 GiB per file and 4 GiB total. Allow space on both devices. Flix transfers the bytes supplied by the sharing app, which may differ from the camera original.

## Troubleshooting

- **Mac missing** — Check the receiver status in the menu bar. Guest Wi-Fi can isolate devices. Try a shared private network, enter the Mac’s LAN IP under **Enter pairing details**, then scan a fresh code with **New QR Code**. Revoke old pairings under **Devices → Forget**.
- **Interrupted** — Reconnect and choose **Retry transfer**. The failed file restarts from byte zero using the same card. Completed items are skipped. Open **Arrivals** to find cards that no longer fit on screen.
- **Screenshot overlay missing** — Open Flix after a reboot or force stop. Some manufacturers use different screenshot filenames or restrict overlays. Use **Share → Flix** for those captures.
- **Update rejected** — Android requires a matching signing certificate and a compatible version code. Use the same distribution source. Removing the app clears its private drafts and pairing.

## Updates

Quit Flix and replace the Mac app with the new ZIP’s contents. On Android open the newer release APK over the installed app. For a self-hosted build, the paired Mac can also offer a signed APK under **Updates** on the same LAN. Background update alerts use notification permission. Android asks for installation approval.

## Automatic screenshot preview on Android

Open **Screenshot preview** in Flix. Allow photo access (all photos, so future
screenshots are accessible), allow display over other apps, then choose **Enable
preview**. If Android says **App was denied access**, open **Flix app info → ⋮ →
Allow restricted settings**, complete Android’s fingerprint/PIN confirmation,
then return to enable **Display over other apps**. The setup dialog has an
**Open Flix app info** shortcut and **Permission blocked?** help. This approval is
per app; Flix cannot approve it itself. Its floating preview is hidden throughout
permission setup so it cannot cover Android’s controls.

Flix runs a user-started foreground service with an ongoing notification.
It observes new screenshot entries in Android’s media library while enabled.

A small Flix preview appears on the left for 20 seconds after a screenshot is
saved. Swipe **up** from its starting spot to send to the Mac’s left. Drag the
preview into the phone’s middle or right third and release to send to that spot
on the Mac. Swipe **down** to dismiss.
Tap to crop and mark up the screenshot. The editor supports colored
freehand drawing, undo/redo, original preview, Save, Share, Delete (with Android’s
confirmation), Send to Mac, and **Preview & wrist flick**. Crops and marks export
a new PNG; an unedited send preserves the source bytes and the original is not
overwritten. Save uses Android’s document picker. Pairing and connection errors stay in the normal Flix screen; a
failed readiness check discards the send gesture. No image is sent just because
it was captured, and no original is modified or automatically exported on Mac.

To dismiss Android’s duplicate screenshot card, turn on **Hide Android preview**
and enable **Flix screenshot preview replacement** in Android Accessibility
settings. Android may require App info → Allow restricted settings and owner
authentication for this sideloaded helper. It only receives System UI events and
clicks the exact screenshot Dismiss control; it does not inspect other apps or
send screenshots. The system card may briefly appear before dismissal. Disable
the helper in the Flix setup or Android Accessibility at any time. Without this
optional helper, Android keeps its own card. Detection uses screenshot filenames or the Screenshots/Screen
captures media folder; vendor naming, secure/unsaved captures and apps which hide
overlays can limit it. Locked-screen captures are skipped. Stop from the Flix
notification or setup dialog. After reboot or force stop, open Flix to resume.
Sharing explicitly to Flix still works without these optional permissions.

## Position a send using the rear camera

Choose **Show Phone Position Marker** in the Mac menu bar. On Android, open a Flix
send preview and tap **Position with camera**. Keep the full marker visible
while moving the phone sideways, then tap **Send at this position**. This is an
approximate physical estimate. The marker must be visible each time you choose
camera positioning. Keep the pointer on the marker's display in a multi-display
setup. Camera frames are processed on the phone during this screen only.

**Send to Mac** and swipe up retain the regular send path. If the marker goes
out of view, reacquire it or explicitly choose **Send centered**.

## Send a photo from Flix Gallery

On Android, open **Flix → Gallery** and allow access to all or selected photos. With a Mac paired, hold a PNG or JPEG until you feel it lift, slide up, and release. Flix sends the original to the middle of your Mac screen without a second confirmation. Tap a photo to open the regular preview and send with the button. **Use photo picker** works with Android’s per-item access. From other photo apps, use **Share → Flix** to open the preview.

## Send copied text to your Mac

After copying text on Android, choose **Share → Flix** from the system clipboard
preview when it offers Share. You can also open Flix and tap **Use clipboard**.
Flix opens a text preview. Swipe left, right or up, use the wrist flick, or tap
**Send to Mac**. For a long note, **Read text** opens the full preview.

On your Mac, short notes take up less space and long notes scroll. Once the
card says **Ready**, choose **Copy Text**, then paste into your current app.
You can also drag the note as a text file, use **Save As…**, or dismiss it.
The original stays temporary until you explicitly export it.

## Send from mobile data or a different Wi-Fi network

Pair on the same local network first. Internet transfer is optional and works
while the Mac is awake and Flix is open.

1. Install Tailscale on [Android](https://tailscale.com/docs/install/android)
   and [Mac](https://tailscale.com/docs/install/mac). Connect both devices to the
   same private Tailscale network and allow incoming Tailscale connections on
   the Mac.
2. On the Mac, enable **Internet Transfer** in the Flix menu and run this command
   in Terminal. If your Tailscale installation does not provide `tailscale` on
   your PATH, use its [Mac CLI instructions](https://tailscale.com/docs/reference/tailscale-cli).

   ```sh
   tailscale serve --bg --tcp=45839 tcp://127.0.0.1:45839
   ```

   Use [Tailscale Serve](https://tailscale.com/docs/reference/tailscale-cli/serve)
   for private access from your tailnet.
3. Copy the Mac’s Tailscale **IPv4** address from the Tailscale menu. On Android,
   tap the paired Mac’s name in Flix, enter that address, and tap **Save**.
4. Share and flick as usual. Flix first tries a reachable local route when the
   phone has a local network connection. Otherwise it uses Tailscale, which
   attempts a direct connection and can forward encrypted traffic through a
   relay. Run `tailscale status` during a transfer to see which path Tailscale is
   using. An interrupted upload can be retried after switching networks, using
   the same arrival and original bytes.

To disable internet transfer, turn it off in the Mac menu and clear the saved
address in Android. Remove the forwarding rule with
`tailscale serve --tcp=45839 off`. Pairing and Android updater downloads use
the LAN listener.

## Build from source

On macOS 14 or newer install Xcode or Command Line Tools with Swift 6, Git, Python 3.11+, JDK 17 and Android Studio. In SDK Manager install Android SDK Platform 36, Build Tools 36 and Platform Tools. Use an account with repository access.

```sh
git clone https://github.com/medhansh-19/Flix.git
cd Flix
./scripts/install-app.sh
open ~/Applications/Flix.app
```

Set the paths below to your JDK and Android SDK. Enable Developer options and USB debugging on the phone, connect a data cable and approve the computer. USB is only needed for this installation method.

```sh
export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
export ANDROID_HOME="$HOME/Library/Android/sdk"
export PATH="$ANDROID_HOME/platform-tools:$PATH"
android/gradlew -p android :app:assembleDebug
adb devices -l
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

Follow the pairing steps above. A locally generated debug key produces a different signing identity from GitHub builds. Keep the original key private and backed up for future updates.

## Test and package

Run these commands from the repository root. The receiver test uses isolated storage. For the Android integration test, start a disposable emulator in Android Studio and substitute its serial from `adb devices`.

```sh
python3 scripts/tests/verify-receiver.py
android/gradlew -p android :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
python3 scripts/tests/verify-android.py --serial emulator-5554
```

If a synced folder creates duplicate Gradle resources, use a local cache for generated files. Pass the same build directory to the publisher.

```sh
cache="$HOME/Library/Caches/FlixBuild"
android/gradlew -p android --project-cache-dir "$cache/project-cache" -PflixBuildDirectory="$cache/app" :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
python3 scripts/tests/verify-android.py --serial emulator-5554 --build-directory "$cache/app"
```

Build the universal ZIP and publish an APK to this Mac’s local updater after building the debug app once. The publisher reuses the development signing key and increments the version code. Both artifacts appear in `.build/releases/`.

```sh
./scripts/package-app.sh
python3 scripts/publish-android.py --build-directory "$HOME/Library/Caches/FlixBuild/app" --notes "Describe the changes"
```

See [device validation](docs/device-validation.md), [receiver protocol](docs/receiver-protocol.md) and [Android updates](docs/android-updates.md).
