# Flix

Flix is a macOS menu bar utility for receiving screenshots from Android. Phase one uses a bundled screenshot to exercise the Mac preview and export workflow locally. See the [implementation plan](docs/implementation-plan.md) for the later transfer phases.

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
