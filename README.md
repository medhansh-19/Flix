# Flix

Flix is a macOS menu bar utility for receiving screenshots over the local network. The Mac receiver works with a command line test sender; the Android app is Phase 3. See the [implementation plan](docs/implementation-plan.md).

## Run the Mac preview

On macOS 14 or later with the Xcode Command Line Tools or Xcode installed, run these commands from the repository root.

```sh
./scripts/build-app.sh
open .build/Flix.app
```

The build stores the signed app in your local Library caches and links it from `.build/Flix.app`. This keeps macOS file-sync metadata off the app bundle when the checkout is in a synced folder.

Choose **Show Demo Screenshot** from the Flix menu bar icon. Use **Copy Image** to paste the screenshot into an app that accepts images, **Save As…** to export the original PNG to a location you choose, or **Dismiss** to remove the preview and its temporary copy.

To test an arrival while typing in another app, quit Flix from its menu, then run the command below and switch to a text editor before the timer fires. Keep typing as the preview lands.

```sh
open -g .build/Flix.app --args --demo-after 5
```

## Try local pairing and transfer

1. Open Flix on the Mac. Allow [local network access](https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy) if macOS prompts for it. Choose **Pair a Device…** from the Flix menu and click **Copy Pairing Details**. On a fresh launch, `open .build/Flix.app --args --pair` also opens the pairing window.
2. Run the command below in a terminal with Python 3.11 or later. Paste the copied details at the hidden prompt, then review and approve the named sender in Flix. Use **Devices → Forget …** in the Flix menu to revoke it. For a separate test device, transfer the short-lived pairing details privately, or supply them to the command on standard input with `--pairing-file -`.

   ```sh
   python3 scripts/test-sender.py pair
   ```

3. Send the bundled screenshot or another PNG/JPEG. Use the Mac's **Save As…** when the card is ready to export the original bytes.

   ```sh
   python3 scripts/test-sender.py send 'Sources/Flix/Resources/Demo Screenshot.png'
   ```

The sender pins the receiver certificate before sending a secret or device credential. It stores the credential locally with user-only permissions. Use `--host MAC_LAN_ADDRESS` before the subcommand if the Bonjour hostname does not resolve. If the listening port changes, use `--port PORT` with the port advertised by `_flix._tcp`. On a sender without macOS's `sips`, supply a small image with `send … --preview preview.jpg` if the original exceeds 512 KiB.

To try an interrupted upload, run `send … --interrupt-after 1024`, note the printed ID, wait for **Interrupted** on the same card, then run `send … --id THAT_ID` with the same original. The original cannot be copied or saved until the retry verifies. The device can be revoked in Flix.

Run `python3 scripts/tests/verify-receiver.py --lan` from the repository to verify the receiver using its LAN endpoint and isolated test storage. See the [receiver protocol](docs/receiver-protocol.md) for the Android sender contract.
