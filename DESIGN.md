---
version: alpha
name: Flix
description: A native macOS paper preview for screenshots arriving over the desktop.
colors:
  paper: "#F9F8F3"
  paper-dark: "#252629"
typography:
  system:
    fontFamily: "system-ui, sans-serif"
rounded:
  card: "13px"
  screenshot: "6px"
spacing:
  card-inset: "14px"
  display-inset: "24px"
components:
  paper-card: {}
  action-button: {}
  status-menu: {}
---

# Flix design

## Overview

Flix presents each received screenshot like a photographic print placed on the edge of the desk. The screenshot fills the paper's visual center. The arrival motion gives the user a cue while they keep working in the app underneath. AppKit owns the controls and system menus. The current interface uses English, and AppKit supplies the Save dialog’s system localization.

`Sources/Flix/PaperPanel.swift` owns the runtime values for the paper surface, spacing, shape, and motion. AppKit supplies the system text colors, accent, and controls.

## Colors

Use the light or dark paper surface that matches the effective macOS appearance. Use system label colors for filenames and metadata, and reserve system red for an action that failed. The screenshot supplies its own color.

## Typography

Use the macOS system font. The filename uses 12-point semibold and the details use 11-point regular. Show the original filename with middle truncation if it exceeds the available width.

## Layout

Place the card 24 points from the screen’s usable top edge, defaulting to the right. Horizontal aim selects a position across that display. Keep a 14-point gap between cards and put overflow in Arrivals. Use up to 300 by 440 points within the available display. Fit images at their original aspect ratio and size each card around its content and controls. Links wrap to four lines and short notes use a compact card. Long notes scroll at the height limit. Inset the content and footer by 14 points.

## Elevation & Depth

Use the system window shadow so the paper reads clearly over any active app.

## Shapes

Round the paper corners by 13 points and the screenshot region by 6 points. Keep system shapes for controls.

## Components

- **Paper card.** Show the filename, the image, pixel dimensions, and file type. Keep a persistent Receiving, Ready or Interrupted line above the details. Reuse the details line for action outcomes without replacing readiness.
- **Actions.** Place Copy Image and Save As below the image. Use a labeled Dismiss control in the header and provide all three actions in the menu bar menu.
- **Motion.** Start with a small shape at the middle of the display. Unfold the paper along a curved funnel into its landing position over 420 milliseconds. With Reduce Motion enabled, show the paper at its final position. Preserve the active app’s keyboard focus during the arrival.

## Android sender

The phone is the sending desk. Use a neutral background (`#F5F5F0`), warm paper (`#FCFBF6`), near-black green ink (`#202C24`), and a deep green primary action (`#24533E`). Keep the serif Flix wordmark alongside the Mac destination and use Android's system font for functional labels. Two paper prints illustrate the empty state. The chosen screenshot fits fully in the preview.

The preview, its filename, and transfer status take priority. Keep the primary action near the thumb and offer a tap equivalent to the upward swipe. Both trigger the same send. The print settles into view when an item opens and lifts slightly when a transfer starts. A check on the paper appears after the Mac confirms receipt. Compose motion follows the Android animation scale. Pairing uses a Material dialog and the system camera permission. Selecting a screenshot uses Android's photo picker. `MainActivity.kt` owns the Android theme and layout, and `SenderModel.kt` owns the state transitions defined by the [receiver protocol](docs/receiver-protocol.md).

Flix Gallery uses the sender's paper palette and a compact grid of local PNG and JPEG images. A hold adds haptic feedback and lifts that print as the finger slides up. Release above the send threshold to send once to the paired Mac. A tap opens the existing preview and button. System photo access supports selected images, and the system photo picker stays available without library permission.

## Mac arrival behavior

`PaperPlacement.swift` owns card size, display inset and inter-card gap.
`PaperPanel.swift` owns the paper colors, typography, corner radii and arrival
motion. These files are the runtime token sources; no generated theme is used.
The Phase 4 change deliberately replaces the old overlapping cascade with a
horizontal row while preserving paper colors, system controls and nonactivating
windows.

`PaperState` is the single owner of Receiving, Ready and Interrupted behavior.
The card and menu share `AppDelegate` actions. Receiving includes byte progress
and verification, and Interrupted directs retry from the sender. Only Ready
exposes original-dependent actions. Save As and active drag sessions protect
the relevant card from dismissal and expiry. A file promise owns verified bytes
until the destination has consumed them.

Ready screenshots offer Copy Image and Save As. New verified links open in
Safari without requesting foreground focus. The card displays the complete
destination on hover and offers Copy Link and Open in Safari. Video offers Play Muted,
Pause and Save As, with no autoplay. Documents offer Save As. Ready file previews
share the same drag behavior; Save As supplies the non-drag alternative. All
arrival types use the same header, status and footer geometry. Quick Look
thumbnails have a type-icon fallback. Video and thumbnail rendering stays local.

The Mac interface remains English with system-localized AppKit dialogs.
Save As uses the modal-panel window level above floating arrival cards, including
cards received while choosing a destination. Cancelling keeps the arrival ready.
Native buttons retain accessibility labels and menu alternatives. Reduce Motion skips
the landing animation. Live visual QA covered the dark paper screenshot, PDF and
video cards; light appearance and Finder/Codex drops remain manual checks.

## Everyday sending and recovery

The Android theme in `MainActivity.kt` owns the paper, ink and green controls.
The preview shows the current-item count for a batch and the live landing guide
when aiming is enabled. The Send options dialog holds Wrist flick and Aim left
or right. Keep tap/swipe available and the send action at the thumb. The Android
preview shows the link destination, video thumbnail, or document label in the
same paper footprint as an image.

Motion is active only in the resumed Armed preview, with dialogs and an ongoing
swipe disarming it. A stable hold is required after returning from another app.
Recognition uses Android's standard haptics. Retry is deliberate and leaves
completed items out of the pending batch. The empty, preparing, connecting,
armed, sending, retry, closed and sent states use one existing status region.

The Mac menu owns Launch at Login and network readiness. Login registration is
opt-in and uses macOS's approval state. Sleep and temporary network loss do not
activate a window. Recovered cards use the same readiness/actions as new arrivals;
an absent or changed original must appear Interrupted.

API 26 emulator integration exercised mixed shares, image and link preview
rendering, tap plus competing send triggers, and draft recovery against the
production Mac receiver. Phone-specific motion accuracy, haptics, hotspot,
light/dark Mac appearance and cross-app drag acceptance require device checks.

## Clipboard text

Sharing plain text to Flix or choosing Use clipboard on Android opens the
existing send screen with a note sized to the visible text. Read text opens a
scrollable view for longer notes and pauses wrist sensing while it is open.

Verified text arrives as a paper note on Mac. Keep the existing card width and
let the note's height grow up to the standard paper height. Longer text scrolls
inside the note. Copy Text copies the full plain text and dismisses the card.
The note is temporary and offers the same drag, Save As and Dismiss actions
as other file arrivals.

## Pairing and app maintenance

Reopening an already paired Mac app does not open pairing; Pair a Device remains
available in the menu for adding another phone.
The pairing QR is a 336-point native image region with integer-size modules,
no image interpolation and a four-module white border. Its compact payload
carries the same certificate pin and expiring secret as copyable JSON.
The pairing panel grows to 416 by 484 points. New QR Code sits alongside the
copy and Done controls; a pending approval hides the QR to keep Review visible.

The Android scanner provides a full portrait/landscape CameraX preview with
hardware surface rendering, full-frame background QR analysis that keeps only
the latest frame, tap-to-focus, Light where supported, and Cancel. Decoding never
queues camera frames or blocks preview rendering. The camera follows the activity
lifecycle. The details form makes Pair via pairing details the green primary
action and Scan via QR the secondary action; returning from scanning retains
the typed details.
Camera failures return a specific pairing error. Scan from image is a
non-camera alternative using the same pairing validation.

Updates lives in the Android header's More options menu, alongside Screenshot
preview and Motion diagnostics. Its dialog shows installed/new versions,
release notes, download progress, verification results, Install update and Later.
Automatic prompts wait for a resumed screen without another dialog or an active
send; the updater never presents a window from the background. Android owns the
allow-installation screen and final package-install confirmation. Background
notifications are optional. Update controls share the sender's paper and green
theme.

### Camera positioning

Keep Send to Mac and the upward swipe available from the preview. Position with camera is available in Send options. The live view helps the user find the Mac marker, and the landing indicator shows the estimated position. A fresh reading enables the position send button. Send centered remains available if tracking is unavailable.
