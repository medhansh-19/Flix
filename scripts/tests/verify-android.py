#!/usr/bin/env python3
"""Run the debug sender on an emulator against an isolated production Mac receiver.

Build :app:assembleDebug and :app:assembleDebugAndroidTest first. Does not pair
with, clear, or change a physical phone. Pass an emulator serial explicitly.
"""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import subprocess
import tempfile
import time

spec = importlib.util.spec_from_file_location("receiver_checks", Path(__file__).with_name("verify-receiver.py"))
checks = importlib.util.module_from_spec(spec)
spec.loader.exec_module(checks)
ROOT = checks.ROOT


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="An emulator serial, such as emulator-5554")
    parser.add_argument("--build-directory", type=Path, default=ROOT / "android/app/build")
    args = parser.parse_args()
    if not args.serial.startswith("emulator-"):
        parser.error("This test only changes the app's test state on an explicitly selected emulator.")

    def adb(*parts, **options):
        return subprocess.run(["adb", "-s", args.serial, *parts], check=True, **options)

    with tempfile.TemporaryDirectory(prefix="flix-android-test-") as temporary:
        directory = Path(temporary)
        executable = directory / "receiver"
        names = ["Arrival.swift", "ArrivalJournal.swift", "AndroidUpdates.swift", "PairingQR.swift", "FlixReceiver.swift", "ReceiverHTTP.swift",
                 "ReceiverIdentity.swift", "TemporaryInbox.swift"]
        subprocess.run(["xcrun", "swiftc", "-swift-version", "6", "-O",
                        *(checks.SOURCES / name for name in names),
                        Path(__file__).with_name("receiver-harness.swift"), "-o", executable], check=True)
        adb("install", "-r", str(args.build_directory / "outputs/apk/debug/app-debug.apk"))
        adb("install", "-r", str(args.build_directory / "outputs/apk/androidTest/debug/app-debug-androidTest.apk"))
        with checks.Harness(executable, directory) as harness:
            client, _ = checks.verify_pairing(harness, False)
            config = json.dumps({"host": "10.0.2.2", "port": client.port,
                                 "certificateSHA256": client.fingerprint, "token": client.token}).encode()
            adb("shell", "run-as", "com.flix.sender", "mkdir", "-p", "files")
            adb("shell", "run-as com.flix.sender sh -c 'cat > files/integration.json'", input=config)
            gallery_name = "Flix Gallery Fixture.png"
            gallery_path = f"/sdcard/Pictures/{gallery_name}"
            sdk = int(adb("shell", "getprop", "ro.build.version.sdk", capture_output=True, text=True).stdout)
            photos = "READ_MEDIA_IMAGES" if sdk >= 33 else "READ_EXTERNAL_STORAGE"
            adb("shell", "pm", "grant", "com.flix.sender", f"android.permission.{photos}")
            adb("shell", "mkdir", "-p", "/sdcard/Pictures")
            adb("push", str(checks.FIXTURE), gallery_path)
            try:
                result = adb("shell", "am", "instrument", "-w",
                    "-e", "class", "com.flix.sender.SharingIntegrationTest",
                    "com.flix.sender.test/androidx.test.runner.AndroidJUnitRunner",
                    capture_output=True, text=True, timeout=180)
            finally:
                adb("shell", "rm", "-f", f"'{gallery_path}'")
            print(result.stdout)
            checks.check("OK (4 tests)" in result.stdout, "Android integration test did not pass")
            for stage in ("seed", "recover"):
                adb("shell", "am", "force-stop", "com.flix.sender")
                restarted = adb("shell", "am", "instrument", "-w",
                    "-e", "class", "com.flix.sender.DraftRestartIntegrationTest",
                    "-e", "stage", stage, "com.flix.sender.test/androidx.test.runner.AndroidJUnitRunner",
                    capture_output=True, text=True, timeout=90)
                print(restarted.stdout)
                checks.check("OK (1 test)" in restarted.stdout, f"Android process recovery failed: {stage}")
            result = json.loads(adb("exec-out", "run-as", "com.flix.sender", "cat",
                                    "files/integration-result.json", capture_output=True).stdout)
            link_event = harness.wait("ready", checks.event_matches(result["linkId"]))
            texts = [(result["noteId"], result["note"]), (result["clipboardId"], result["clipboardText"])]
            ready_notes = [harness.wait("ready", checks.event_matches(transfer_id)) for transfer_id, _ in texts]
            clipboard_link_id = result["clipboardLinkId"].lower()
            clipboard_link = harness.wait("openClipboardLink", checks.event_matches(clipboard_link_id))
            checks.check(clipboard_link["url"] == result["clipboardLink"], "Clipboard URL changed")
            checks.check(harness.preview_count(clipboard_link_id) == 0, "Clipboard URL opened an arrival card")
            for (transfer_id, expected), ready in zip(texts, ready_notes):
                checks.check(ready["note"] == expected, "Android text changed on the Mac")
                checks.check(Path(ready["path"]).read_bytes() == expected.encode(),
                             "Android changed the original text bytes")
                checks.check(harness.preview_count(transfer_id) == 1, "Text created duplicate cards")
                preview = next(event for event in harness.events
                               if event["event"] == "preview" and checks.event_matches(transfer_id)(event))
                checks.check(preview["landingX"] == 0.5, "Text did not land in the center")
            fixture_names = ["Demo Screenshot.png", "Demo Document.pdf", "Demo Video.mp4"]
            for transfer_id, name in zip(result["ids"], fixture_names):
                event = next(event for event in harness.events
                             if event["event"] == "ready" and checks.event_matches(transfer_id)(event))
                checks.check(Path(event["path"]).read_bytes() == (checks.FIXTURE.parent / name).read_bytes(),
                             f"Android changed the shared original: {name}")
                checks.check(harness.preview_count(transfer_id) == 1, "Android send sources created duplicate cards")
                preview = next(event for event in harness.events
                               if event["event"] == "preview" and checks.event_matches(transfer_id)(event))
                checks.check(preview["landingX"] == 0.0, "Left flick did not land the batch on Mac left")
            checks.check(link_event["url"] == result["url"], "Android link destination changed")
            large = json.loads(adb("exec-out", "run-as", "com.flix.sender", "cat",
                                   "files/integration-large.json", capture_output=True).stdout)
            large_id = large["id"].lower()
            harness.preview_count(large_id)  # Drain remaining events from instrumentation.
            matches_large = checks.event_matches(large_id)
            large_ready = next(event for event in harness.events if event["event"] == "ready" and matches_large(event))
            large_path = Path(large_ready["path"])
            checks.check(large_path.stat().st_size == large["bytes"], "Large file size changed")
            with large_path.open("rb") as stream:
                checks.check(hashlib.file_digest(stream, "sha256").hexdigest() == large["sha256"],
                             "Large file bytes changed")
            progress = [event["receivedBytes"] for event in harness.events
                        if event["event"] == "progress" and matches_large(event)]
            checks.check(any(0 < count < large["bytes"] for count in progress),
                         "Large file did not report intermediate progress")
            checks.check(harness.preview_count(large_id) == 1, "Large file created duplicate cards")
            gallery = [event for event in harness.events
                       if event["event"] == "preview" and event["name"] == gallery_name]
            checks.check(len(gallery) == 1, "Gallery gesture created missing or duplicate arrivals")
            gallery_id = gallery[0]["id"].lower()
            gallery_ready = next(event for event in harness.events
                                 if event["event"] == "ready" and checks.event_matches(gallery_id)(event))
            checks.check(Path(gallery_ready["path"]).read_bytes() == checks.FIXTURE.read_bytes(),
                         "Gallery gesture changed the original")
            checks.check(gallery[0]["landingX"] == 0.5, "Gallery image did not land in the center")
            known_ids = {value.lower() for value in result["ids"] +
                         [result["linkId"], result["noteId"], result["clipboardId"], large_id, gallery_id]}
            is_extra = lambda event: event.get("id", "").lower() not in known_ids
            extra = next((event for event in harness.events if event["event"] == "ready" and is_extra(event)), None)
            if extra is None:
                extra = harness.wait("ready", is_extra)
            checks.check(Path(extra["path"]).read_bytes() == checks.FIXTURE.read_bytes(),
                         "Screenshot swipe-up changed the original")
            checks.check(harness.preview_count(extra["id"].lower()) == 1, "Screenshot swipe-up created duplicate cards")
            for transfer_id, expected in ((result["linkId"], 1.0), (extra["id"].lower(), 1.0)):
                preview = next(event for event in harness.events
                               if event["event"] == "preview" and checks.event_matches(transfer_id)(event))
                checks.check(preview["landingX"] == expected, "Preview flick did not preserve its landing side")
            for name in ("integration-preview.png", "integration-link.png", "integration-note.png", "integration-gallery.png"):
                captured = adb("exec-out", "run-as", "com.flix.sender", "cat", "files/" + name, capture_output=True)
                (ROOT / ".build" / name).write_bytes(captured.stdout)
            print("Android -> Mac: Gallery gesture, shared text, clipboard text, screenshot, PDF, MP4, link, 320 MiB file, landing aim, duplicate guard, exact bytes and private draft recovery passed.")
            # The fixture receiver and inbox disappear when this test exits.
            adb("shell", "run-as", "com.flix.sender", "rm", "-f", "files/integration.json")
            adb("shell", "am", "force-stop", "com.flix.sender")
            adb("shell", "run-as", "com.flix.sender", "rm", "-f", "shared_prefs/paired-mac.xml")


if __name__ == "__main__":
    main()
