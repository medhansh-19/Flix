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

Place the card 24 points from the screen’s top and right usable edges. Aim for a 300 by 472 point footprint. Inset the image and footer by 14 points. Fit the whole screenshot at its original aspect ratio; the horizontal controls stay below it.

## Elevation & Depth

Use the system window shadow so the paper reads clearly over any active app.

## Shapes

Round the paper corners by 13 points and the screenshot region by 6 points. Keep system shapes for controls.

## Components

- **Paper card.** Show the filename, the image, pixel dimensions, and file type. Reuse the details line for the outcome of Copy Image or Save As.
- **Actions.** Place Copy Image and Save As below the image. Use a labeled Dismiss control in the header and provide all three actions in the menu bar menu.
- **Motion.** Slide the paper in from the top right over 240 milliseconds. With Reduce Motion enabled, show the paper at its final position. Preserve the active app’s keyboard focus during the arrival.
