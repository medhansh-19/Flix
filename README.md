# Flix

Send a screenshot from Android to your Mac with a wrist flick. It lands in a temporary preview while you keep typing.

## Install

Sign in to GitHub with an account that has access to this private repository.

| Device | Download | Install |
| --- | --- | --- |
| Mac · macOS 14+ · Intel or Apple silicon | [Mac ZIP](https://github.com/medhansh-19/Flix/releases/download/v0.7.0/Flix-0.7.0-macOS-universal.zip) | Unzip, move Flix to Applications and open it. |
| Android 8+ | [Android APK](https://github.com/medhansh-19/Flix/releases/download/v0.7.0/Flix-1.5.2-27.apk) | Open the file on your phone and tap **Install**. |

The Mac preview is unnotarized. If either device blocks installation, see the [installation and permissions guide](docs/user-guide.md#install).

## Send your first screenshot

1. **Pair once.** Connect both devices to the same Wi-Fi. In the Mac menu bar, choose **Flix → Pair a Device…**. On Android, tap **Pair a Mac → Scan via QR**, scan the code and approve the phone on your Mac.
2. **Send.** Take a screenshot and tap **Share → Flix**. When the preview is ready, hold still briefly and flick the top of your phone away from you. You can also tap **Send to Mac**.
3. **Keep or dismiss.** Once the Mac preview says **Ready**, drag it to Finder to save it, choose **Copy Image** to paste it, or dismiss it. Temporary previews expire after 24 hours.

Allow local network access on the Mac and camera access for QR scanning. Sharing a screenshot works without photo library, overlay or Accessibility permissions.

## More help

- [Troubleshoot pairing or transfers](docs/user-guide.md#troubleshooting)
- [Enable automatic screenshot previews](docs/user-guide.md#automatic-screenshot-preview-on-android)
- [Explore other ways to send files and text](docs/user-guide.md#send-a-photo-from-flix-gallery)
- [Build from source and run tests](docs/build.md)
