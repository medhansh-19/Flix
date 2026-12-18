#!/usr/bin/env python3
"""Exercise Mac-rendered pairing QR and a signed local APK update on an emulator."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

spec = importlib.util.spec_from_file_location("receiver_checks", Path(__file__).with_name("verify-receiver.py"))
checks = importlib.util.module_from_spec(spec)
spec.loader.exec_module(checks)
ROOT = checks.ROOT


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--publication", type=Path, default=ROOT / ".build/update-test-publication")
    parser.add_argument("--apk-directory", type=Path, default=ROOT / "android/app/build/outputs/apk")
    args = parser.parse_args()
    if not args.serial.startswith("emulator-"):
        parser.error("Select an emulator explicitly. This test does not alter a physical phone.")
    publication = args.publication.resolve()
    manifest = json.loads((publication / "latest.json").read_text())

    def adb(*parts, **options):
        return subprocess.run(["adb", "-s", args.serial, *parts], check=True, **options)

    def private_file(path, data):
        adb("shell", f"run-as com.flix.sender sh -c 'cat > {path}'", input=data)

    def instrument(name, count):
        completed = adb("shell", "am", "instrument", "-w", "-e", "class", "com.flix.sender." + name,
                        "com.flix.sender.test/androidx.test.runner.AndroidJUnitRunner",
                        capture_output=True, text=True, timeout=150)
        print(completed.stdout, flush=True)
        checks.check(f"OK ({count} test" in completed.stdout, f"{name} failed")

    with tempfile.TemporaryDirectory(prefix="flix-qr-update-test-") as temporary:
        directory = Path(temporary)
        executable = directory / "receiver"
        names = ["Arrival.swift", "ArrivalJournal.swift", "AndroidUpdates.swift", "PairingQR.swift",
                 "FlixReceiver.swift", "ReceiverHTTP.swift", "ReceiverIdentity.swift", "TemporaryInbox.swift"]
        subprocess.run(["xcrun", "swiftc", "-swift-version", "6", "-O", *(checks.SOURCES / name for name in names),
                        Path(__file__).with_name("receiver-harness.swift"), "-o", executable], check=True)
        env = os.environ.copy()
        env["JAVA_HOME"] = "/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
        tools = Path.home() / "Library/Android/sdk/build-tools/35.0.0"
        candidate = publication / "objects" / (manifest["sha256"] + ".apk")
        key = directory / "wrong-signing-key.p12"
        subprocess.run([env["JAVA_HOME"] + "/bin/keytool", "-genkeypair", "-alias", "fixture", "-keyalg", "RSA",
            "-keystore", key, "-storepass", "test-only", "-keypass", "test-only",
            "-dname", "CN=Isolated test fixture", "-validity", "1"], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        wrong = directory / "wrong.apk"
        subprocess.run([str(tools / "apksigner"), "sign", "--ks", key, "--ks-key-alias", "fixture",
            "--ks-pass", "pass:test-only", "--key-pass", "pass:test-only", "--out", wrong, candidate], env=env, check=True)
        target = directory / "settings/android-updates"
        shutil.copytree(publication, target)
        adb("install", "-r", str(args.apk_directory / "debug/app-debug.apk"))
        adb("install", "-r", str(args.apk_directory / "androidTest/debug/app-debug-androidTest.apk"))
        adb("shell", "pm", "grant", "com.flix.sender", "android.permission.CAMERA")
        adb("shell", "run-as", "com.flix.sender", "mkdir", "-p", "files/test-fixtures")
        private_file("files/test-fixtures/WrongSignature.apk", wrong.read_bytes())
        with checks.Harness(executable, directory) as harness:
            client, _ = checks.verify_pairing(harness, False)
            config = json.dumps({"host": "10.0.2.2", "port": client.port,
                                 "certificateSHA256": client.fingerprint, "token": client.token}).encode()
            private_file("files/integration.json", config)
            qr = directory / "pairing.png"
            harness.command("qr " + str(qr))
            code = harness.wait("qr")
            private_file("files/qr-config.json", json.dumps(code).encode())
            private_file("files/test-fixtures/Pairing.png", qr.read_bytes())

            def approve():
                request = harness.wait("pairingRequest", timeout=60)
                harness.command("approve " + request["id"])

            with ThreadPoolExecutor(max_workers=1) as executor:
                future = executor.submit(approve)
                instrument("PairingQrIntegrationTest", 4)
                future.result(timeout=5)
            camera = adb("exec-out", "run-as", "com.flix.sender", "cat", "files/integration-scanner.png", capture_output=True).stdout
            (ROOT / ".build/integration-scanner.png").write_bytes(camera)
            print("Mac-generated compact QR decoded and paired with TLS pin + Mac approval; camera preview started.", flush=True)

            instrument("UpdateIntegrationTest", 1)
            png = adb("exec-out", "run-as", "com.flix.sender", "cat", "files/integration-update.png", capture_output=True).stdout
            (ROOT / ".build/integration-update.png").write_bytes(png)
            print(f"Published APK {manifest['versionCode']} prompted, streamed, verified its installed signing identity, and exposed the native installer.", flush=True)
            adb("shell", "am", "force-stop", "com.flix.sender")
            adb("shell", "run-as", "com.flix.sender", "rm", "-f", "files/integration.json", "files/qr-config.json",
                "shared_prefs/paired-mac.xml")


if __name__ == "__main__":
    main()
