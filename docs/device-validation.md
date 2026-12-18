# Flix device validation

The implementation and automated checks cover phases 5 and 6. The physical
acceptance targets require a user-performed wrist test. A physical Android 16
A059 phone was attached for the wrist/aim and screenshot-preview update; its gyro,
linear acceleration and rotation-vector sensors are available, and the update
was installed without clearing pairing. Physical flick recognition rates are
still unmeasured. Use the same phone, Mac, Wi-Fi and hand grip you use for screenshots.

## Automated evidence

- Swift 6 Mac app builds and passes strict code-sign verification.
- Local pinned HTTPS tests cover approval/denial, unauthorized sends, original
  size/SHA verification, interruption, cancellation, safe links, mixed items,
  aiming commit, revocation, duplicate prevention and persisted identity.
- Receiver crash/restart tests retain verified files and arrival IDs, delete
  abandoned partials, retry from byte zero, preserve dismissed IDs, exercise
  sleep/wake listener recovery, and expire originals using their original date.
- Placement tests cover horizontal aims, collision avoidance, overflow, compact
  displays and negative display coordinates.
- File promises preserve exact bytes after source dismissal, reject overwrites,
  and expose file URL fallback. Inbox cleanup covers mixed files and in-use files.
- Android unit tests cover TLS mismatch, unchanged original uploads, same-ID
  retry, commit before icon preview, draft restoration/tampering/expiry, safe
  links, synthetic deliberate/ordinary motion, one-shot sends and relative aim.
- Android 8/API 26 emulator tests share screenshot, PDF, MP4 and link through the
  real app and isolated Mac receiver, check all file bytes, exercise competing
  send triggers, render preview screens and recover a private draft. Separate force-stopped
  app processes also verify that reopening restores the same pending ID and bytes.
- Real-phone trace replay is skipped until labeled traces are supplied. Synthetic
  tests are fixtures, not a claim of 19/20 recognition or zero accidental sends
  on your phone.

## Phone motion, haptics and aim

1. Install the latest APK, pair on the usual Wi-Fi, and share a screenshot.
   Keep Wrist flick enabled. With the phone centered in portrait, hold still
   until the preview says **Flick ready**, then flick its top edge away from you. Check haptics and
   that only one Mac card appears. Tap/swipe remain available.
2. Repeat 20 deliberate flicks. Initial target: at least 19 recognized, with no
   duplicate sends. If a transfer is interrupted, retry explicitly.
3. Try 30 ordinary movements while a preview is armed: walking, turning to aim,
   repositioning the phone, and setting it down. Target: zero accidental sends.
4. Open pairing, settings or diagnostics; switch apps; lock the phone. Motion
   must not send. Return to preview and confirm it requires a new steady hold.
5. Point toward the Mac and choose **Center on Mac** with Aim left or right
   enabled. Watch the live marker, aim left/center/right and flick. Repeat with
   tap and swipe, including with Wrist flick disabled. The card should use the orientation before the impulse. Rotate the
   phone or change hands and check again; sensor/display remapping still needs
   this real-device check. Disable aiming for centered landing.
6. Record both screens if practical. Measure recognized-flick to first Mac motion
   on a ready screenshot. Target: median at most 250 ms on the usual Wi-Fi.
   There are no measured phone latency or haptic results yet.

To capture replayable portrait traces, record three seconds in Motion diagnostics:
hold steady for the first second, then perform exactly one movement. The recorder
does not send. Extract each trace and label it deliberately:

```sh
mkdir -p .build/phone-motion
adb shell run-as com.flix.sender ls files/motion-traces
adb exec-out run-as com.flix.sender cat files/motion-traces/trace-EXAMPLE.csv > .build/phone-motion/flick-01.csv
# Use ordinary-01.csv for a known ordinary movement.
```

The phone retains only the latest 20 traces, so extract as you go. After collecting
at least 20 `flick-*.csv` and 30 `ordinary-*.csv` files:

```sh
FLIX_FLICK_TRACE_DIR="$PWD/.build/phone-motion" ./android/gradlew -p android :app:testDebugUnitTest --tests '*MotionTraceReplayTest' --rerun-tasks --no-daemon
```

Replay enforces 95% deliberate recognition, no accidental sends, and no duplicate
send in one arm. It uses the production detector with portrait top-edge-away
mapping. Landscape, aiming, lifecycle and haptics still need live testing.
Change detector thresholds only against labeled positive and negative traces.

## Everyday sharing and recovery

- Share a screenshot using the screenshot toolbar, a browser link, an MP4, a PDF,
  a TXT and a mixed batch. Verify one card per item and exact exported file hashes.
- Interrupt Wi-Fi during a batch and retry. Completed items must not repeat.
  Force-stop Android, reopen it, and retry remaining items with their original IDs.
- Quit/reopen Flix on Mac. Ready arrivals should remain usable, interrupted ones
  should stay nonexportable, and dismissed arrivals should not reappear.
- Put the Mac to sleep during an upload, wake it and retry. Change Wi-Fi or DHCP
  address and check Bonjour reconnect. Verify with internet access off and LAN up.
- Use the phone's hotspot with the Mac connected. Record the phone model, OS
  versions, whether Bonjour works, and whether manual IP pairing is needed.
  Hotspot reachability is phone/network-specific and currently unverified.
- Deny then allow macOS Local Network permission through system settings. Confirm
  the menu reports readiness again without changing the TLS identity.
- From the installed app, enable Launch at Login, approve in macOS if asked, then
  log out/in. Disable it afterward if undesired. Registration is off by default.
- Receive several items while typing in another app. Test Finder drag, Codex
  drop and image paste where accepted. Save As remains the explicit fallback.
- Check Mac light appearance, Reduce Motion, multiple displays and a fullscreen
  app. Confirm the card controls stay accessible without taking keyboard focus.

## Distribution limits

The built Mac app is locally ad-hoc signed. The latest Android release APK is
nondebuggable and retains the initial development signing certificate for update compatibility.
They are suitable for this local development setup. Developer ID notarization and
Android store signing need the owner's credentials; no public release was made.

## QR scanner and updater checks

The Mac-generated compact QR now decodes at multiple sizes, and QR-image pairing
completes with the exact TLS pin and explicit test Mac approval. Android API 26
camera preview startup, expanded framing and continuous-focus configuration pass
the emulator check. Actual phone optics must still be tried with the larger QR.

The signed local-update fixture prompts in the app, downloads exact bytes,
verifies the installed signer, rejects tampered bytes and a different signing
key, and resolves the native installer intent. The actual installation and the
allow-from-this-source permission are left to the phone's normal confirmation.
Background notification timing remains subject to Android scheduling.

Install the latest Documents/Flix-Android.apk once, use New QR Code on Mac,
then try Scan QR code in the phone app. See [Android updates](android-updates.md)
for future publishing and notification setup.

## Wrist/aim and screenshot companion update (0.8.0)

The sender now exposes a quiet-hold ready state and a no-send practice counter.
Flick thresholds accept gentler pitch impulses and use linear acceleration as
an impact veto, allowing nearly pure wrist rotation. Synthetic fixtures retain
slow-reposition, sideways, opposite-direction, spike, impact and duplicate guards.
Heading projects the top edge minus screen normal into the horizontal plane,
avoiding the old upright-phone Euler-azimuth singularity. Pure matrix checks cover
flat through upright pitch and rightward heading. Tap/swipe share the last calm
aim, and touch pauses preserve calibration while suppressing motion sending.
These checks do not substitute for labeled positive and negative phone traces.

The API 26 emulator detects a freshly scanned screenshot, displays its separate
nonfocusable Flix overlay and dismisses it on a right swipe. The production Mac
receiver integration accepts a one-use explicit screenshot send request through
preparation/readiness, verifies the unchanged original, and creates one card.
Forged and reused screenshot request capabilities are rejected. Existing mixed
shares and force-stop draft recovery continue to pass. System screenshot-toolbar
gestures remain controlled by Android. The helper requires optional photo and
overlay permissions and is stopped from its ongoing notification or setup dialog.

Final local verification: 20 Android unit tests, zero failures, one skipped
physical-trace replay; Android lint and release build pass. The API 26 Mac/sender
integration passes mixed shares, one-use screenshot sends, byte preservation,
duplicate prevention and draft restart recovery. Mac placement checks pass.
Version 0.8.0 (8) is installed on the attached A059 without clearing pairing.
Photo, overlay and notification permissions were allowed through authorized USB
setup. The screenshot companion remains off until **Enable preview** is chosen;
physical companion testing was deferred when the user switched to another app.
The requested five-flick practice result has not yet been supplied.

## Mirrored aim and restricted-settings recovery (0.8.1)

The phone-holder’s right now maps to Mac left, and left to Mac right. Center,
angle wraparound and edge clamping are retained. The landing marker, wrist,
tap and swipe share this mapping. Android unit tests: 21 tests, zero failures,
one skipped physical-trace replay. Debug/release builds and Android lint pass.

The attached Android 16 A059 retained ACCESS_RESTRICTED_SETTINGS ignored even
while SYSTEM_ALERT_WINDOW was allowed. The native restricted-settings recovery
path reaches a fingerprint/PIN prompt, but this extra approval is not needed
when Android’s public canDrawOverlays API already grants overlay access. Setup
preserves that grant, offers App info recovery only when overlay access is
missing, refreshes on return, and hides Flix’s own card while permissions are
being configured. No system-only enhanced confirmation APIs are used.

Version 0.8.1 (10) was installed without clearing pairing. On the physical A059,
setup enabled the screenshot companion with the existing overlay grant. A newly
saved known PNG displayed the Flix floating card; swiping up sent it and the
phone reported Ready on your Mac. Exactly one receiver journal entry matched
the test name and source SHA-256; the arrival was subsequently dismissed.
A second test screenshot displayed a new card and swiping right dismissed it.
The helper remains enabled and SYSTEM_ALERT_WINDOW remains allowed. Real-user
wrist recognition rates are still unmeasured.

## Screenshot editor and export dismissal (0.9.0)

Flix’s overlay moves to the physical left edge and taps open an internal editor
with crop handles, colored drawing, undo/redo, original preview, document-picker
save, Android-confirmed original deletion, system sharing and Mac send/preview.
Unedited exports preserve the exact source bytes; edited exports render a new
PNG at source resolution without modifying the original. Temporary shared edit
copies expire from the app cache after 24 hours. Device rendering/export tests
cover crop/ink pixels, original preservation and undo/redo.

An optional AccessibilityService is restricted to com.android.systemui events.
It verifies screenshot_preview and invokes the exact screenshot_dismiss_button
accessibility action, with bounded retries during the screenshot animation.
It acts only while the companion and Hide Android preview are enabled. Android
retains the user’s native accessibility approval and any restricted-setting
owner authentication. It cannot prevent the initial system animation.

Production-controller action checks verify that successful image copy and save
remove their cards; eager clipboard bytes survive removal of the temporary
original; cancellation, unreadable originals and failed saves retain cards.
The receiver LAN regression suite passes original hashes, deduplication,
dismissals, restart persistence, transfer retry and local pairing security.

Physical follow-up: the left overlay was observed at x=42 on the A059, and its
tap opened ScreenshotEditorActivity with the expected crop handles and toolbars.
All three physical editor tests pass: crop/ink rendering, unchanged source plus
undo/redo, and restoring screenshot detection when the editor is stopped. Mac
controller tests and the full receiver LAN regression suite pass. Both updates
are installed; Android is 0.9.0 build 14. The owner completed restricted-settings
authentication and enabled the accessibility helper through Android’s prompt.

A real SystemUI screenshot capture on the physical phone briefly showed the
system screenshot window, which then disappeared while the Flix overlay stayed
visible on the left. The resulting native accessibility tree contained no
SystemUI screenshot_preview node. Both the screenshot watcher and replacement
helper remained bound. The helper only dismisses SystemUI while the watcher is
actually running, so an enabled accessibility service alone cannot remove the
only preview after a reboot or watcher shutdown. Android’s initial animation
can still be visible briefly before the dismissal action.
