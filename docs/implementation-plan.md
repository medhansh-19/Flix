# Flix implementation plan

Flix is a native Mac utility with an Android sender. Open a screenshot on Android, choose Flix from the share sheet, flick your wrist, and watch a paper preview land over the Mac app you’re working in. From there you can use the screenshot in Codex or another app, save the original to a folder you choose, or dismiss it. Start with Android → Mac on the same Wi-Fi, with no account or cloud relay. [Flik reference and research](flik-research.md)

## Six phases

The plan has four Mac phases and two Android phases. A local test sender lets us build and verify the first two Mac phases. The first real phone transfer happens in phase 3, so the desktop and phone can be tuned together.

The [receiver protocol](receiver-protocol.md) specifies the pairing and screenshot exchange for phases 2 and 3. The [test sender instructions](../README.md#try-local-pairing-and-transfer) describe how to exercise it without an Android build.

| Phase | Build | Verify before moving on |
| --- | --- | --- |
| **1. Mac · Paper preview** | Build a Swift/AppKit menu bar app for the M4 Air. Use a local screenshot fixture to open a floating paper card with a short landing animation. Add Save As, Copy Image and Dismiss. Store the received image in an app-managed temporary inbox. | Trigger a preview while typing in another app. It lands without taking keyboard focus. Dismiss it and confirm the temporary copy is cleaned up. Save another copy to a folder you choose. Check that nothing was written to Downloads automatically. |
| **2. Mac · Pairing and transfer** | Advertise the receiver over Bonjour and host a local HTTPS service. Pair once with a QR code and Mac approval. Receive a screenshot, show an early preview, and stream the original into staging. Add progress, cancellation, retry and pairing revocation. | Use the test sender over the local network. A trusted transfer yields one card with a byte-for-byte match to the source. An untrusted sender cannot create a card. Interrupt and retry a transfer without creating a duplicate or offering a partial file for export. |
| **3. Android · Send a real screenshot** | Build the Kotlin/Compose app. Add device discovery and pairing, the Android share sheet target, a photo picker, and a preview with tap and swipe sending. Install via ADB after you enable USB debugging. Check which motion sensors your phone reports and capture a few short gesture traces. | Share a screenshot from your normal Android screenshot or gallery flow. See it land on your Mac, copy or save it, and verify the original bytes on an export. Repeat after restarting the phone app and with internet access off while the LAN stays up. |
| **4. Mac · Make arrivals usable** | Refine the paper animation over the active desktop, and give every item its own card. Support horizontal placement, multiple visible cards, and distinct Receiving, Ready and Interrupted states. Add drag to Finder or compatible apps, and Copy Link or Open Link for URLs. Use test fixtures to add muted video previews and document thumbnails or icons. | Receive several items while using your regular Mac apps. Confirm the card doesn't interrupt your work. Try dragging an image into Codex and copying then pasting it. Validate both handoffs where the app accepts them, with explicit Save As as the fallback. |
| **5. Android · Wrist flick and everyday sharing** | Tune the physical flick on your phone, add haptics and optional left/right aiming, and keep swipe and tap available. Extend the share target to links, then videos and documents. Let multi-item shares land as individual cards. | Try at least 20 deliberate flicks and 30 ordinary aiming or repositioning movements on your phone. Use 19 of 20 recognized flicks, zero accidental sends in those 30 movements, and no duplicate sends as initial targets. Record both screens if practical and aim for a median of 250 ms or less from a recognized flick to visible Mac motion on your usual Wi-Fi with a ready screenshot. Verify the Android share sheet sends each supported type. |
| **6. Mac · Everyday install and reliability** | Package a real Flix.app with optional launch at login. Polish reconnect, permission prompts, sleep/wake, cleanup and recovery. Test a phone hotspot as the first option away from home Wi-Fi. | Run both apps through your normal screenshot → Codex and link → browser workflows. Confirm the receiver reconnects after a restart or IP change, pending files survive a brief interruption correctly, stale files expire, and nothing exports without an action you take. Record hotspot support for your actual phone and Mac. |

## Phase 4 implementation status

The Mac arrival implementation now includes horizontal placement, independent
cards with overflow access through Arrivals, Receiving/Ready/Interrupted states,
verified-file dragging with Finder file promises, link actions, muted MP4 playback,
and PDF/TXT thumbnails with type-icon fallback. The existing Android screenshot
protocol remains compatible. See the [Phase 4 test commands](../README.md#phase-4-usable-mac-arrivals).

Build, LAN receiver regression, placement, exact-byte file promises and temporary
cleanup checks pass. Native checks confirmed image paste into TextEdit, PDF
thumbnail rendering and video playback. Live Finder/Codex drops, uninterrupted
typing during arrival, light appearance and Reduce Motion still need hands-on
acceptance checks on the usual desktop.

## Phases 5 and 6 implementation status

Phase 5 software now includes a lifecycle-gated one-shot wrist detector, standard
haptics, optional relative aim committed before preview, tap/swipe fallback,
HTTP/HTTPS links, MP4 videos, PDF/TXT documents, and multi-item batches with
independent IDs/cards. Synthetic motion replay and Android API 26 integration
pass; physical-phone calibration and the 20/30 movement targets are unverified.

Phase 6 software now includes a versioned app bundle and icon, install and zip
packaging scripts, opt-in Launch at Login, listener reconnect and sleep/wake
handling, a durable local arrival journal, original hash checks after restart,
private Android draft recovery, and 24-hour stale cleanup. Tests cover a killed
receiver, interrupted original retry under the same ID, retained Ready state,
dismissed IDs, wake and original-date expiry. Real Wi-Fi IP changes, OS permission
approval, Launch at Login, hotspot and Finder/Codex handoffs remain device
acceptance work. See [device validation](device-validation.md) for the exact
remaining checks; no physical-phone results have been inferred from an emulator.

## Paper cards and temporary files

- One incoming item gets one card. A small preview can start landing while the original transfers. The card shows progress until the file is ready, and actions that need the original become available after verification. A failed transfer can be retried or dismissed.
- Keep originals in the app’s temporary inbox. Start with a proposed **24-hour expiry** for unattended arrivals and remove dismissed files when they are no longer in use. Clean up abandoned partial transfers separately. Allow an active transfer or export to finish before removing its backing file. Clear stale entries at launch.
- **Save As** writes to a destination you choose. A Finder drop exports a copy because you chose a destination by dropping it there. **Copy Image** makes the screenshot available to paste into apps that accept images. For another app’s drag target, test whether it imports the image or retains a reference to the temporary file. Offer a Finder file promise where supported so Flix can materialize the file for the drop.
- Links show their destination and offer Copy Link and Open Link. Videos preview muted. Documents use a native thumbnail when available and a type icon otherwise. Grouping is a possible follow-up if several cards become hard to manage.

## Transfer and wrist gesture

The Mac advertises its endpoint with Bonjour and the Android app discovers it with Android NSD. During pairing, scan a QR with an expiring secret and the Mac’s TLS identity, verify that identity before sending the secret, and approve the phone on the Mac. The phone stores a revocable credential for future connections. If discovery fails but the two devices can reach each other, use the QR or a manual address. If the network isolates clients, try a different LAN or the phone hotspot.

The phone prepares the selected item before arming the flick. It sends enough metadata for the Mac to accept the offer. After the flick, it commits a transfer ID and landing position and sends the preview and original. The Mac lands the card as soon as it can show the preview, streams the original to disk, verifies its size and SHA-256, and then marks it Ready. Use transfer IDs to make retries safe without duplicate cards or exports. Keep upload limits, filename handling and partial cleanup in the receiver. [Android NSD](https://developer.android.com/develop/connectivity/wifi/use-nsd) · [Apple local network privacy](https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy) · [Android local network permission](https://developer.android.com/privacy-and-security/local-network-permission)

Arm motion detection only while the Android preview is visible, the item is ready, and a paired Mac has accepted the offer. Start with a short directional gyroscope impulse and use linear acceleration when available. Tune to your natural wrist movement and check cases such as walking, rotating the phone, bringing it into position, and setting it down. Each armed gesture can send once. For aiming, capture screen-center orientation, use relative rotation to map left/right across the Mac display, and take the aim sample just before the flick moves it. Center landing works without calibration. Tap and swipe use the same send action. [Android motion sensors](https://developer.android.com/develop/sensors-and-location/sensors/sensors_motion)

The first connection to verify is your usual Wi-Fi. A hotspot can use the same transport if both devices can communicate over it. Other router-free options can be tested once we know the phone model and how the hotspot behaves. Mac → Android is a later extension.

## Product rules to carry into AGENTS.md

- Make the wrist flick reliable and satisfying on the real phone. Keep one-handed use practical and prevent accidental or duplicate sends.
- Put the screenshot workflow first. A share from Android should lead directly into the preview and flick, with as few steps as pairing and readiness allow.
- Keep the paper arrival visible without stealing focus. Give each item its own preview and make it easy to drag, copy, save or dismiss.
- Treat arrivals as temporary by default. Durable export requires a deliberate action. Show transfer progress separately from readiness to use the original.
- Keep pairing and transfer local. Preserve byte-for-byte transfers for the content exposed by the Android source. Keep Android → Mac as the release priority.
