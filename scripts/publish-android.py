#!/usr/bin/env python3
"""Build and atomically publish a signed Flix APK to this Mac's local receiver."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SUPPORT = Path.home() / "Library/Application Support/Flix"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--notes", default="Flix improvements and fixes.")
    parser.add_argument("--version-code", type=int, help="Optional increasing code; otherwise increments automatically.")
    parser.add_argument("--version-name", help="Optional display version.")
    parser.add_argument("--build-directory", type=Path,
                        help="Keep generated Android files outside a synced checkout.")
    parser.add_argument("--directory", type=Path, default=SUPPORT / "android-updates",
                        help="Use a separate publication directory for integration tests.")
    args = parser.parse_args()
    if len(args.notes.encode()) > 8192:
        parser.error("Keep release notes under 8 KiB.")
    properties = dict(line.split("=", 1) for line in (ROOT / "android/version.properties").read_text().splitlines() if "=" in line)
    directory = args.directory.expanduser().resolve()
    directory.mkdir(parents=True, exist_ok=True, mode=0o700)
    previous = json.loads((directory / "latest.json").read_text()) if (directory / "latest.json").exists() else {}
    code = args.version_code or max(int(properties["versionCode"]), previous.get("versionCode", 0) + 1)
    if not 1 <= code <= 2_100_000_000 or code <= previous.get("versionCode", 0):
        parser.error("Version code must increase beyond the published version.")
    version = args.version_name or properties["versionName"]
    if not re.fullmatch(r"[0-9A-Za-z][0-9A-Za-z.+_-]{0,79}", version):
        parser.error("Use a short version name containing letters, digits, dots or hyphens.")

    # Preserve the certificate used by the first sideloaded debug APK. Android
    # verifies updates against that same signing identity; never regenerate it.
    signing = SUPPORT / "AndroidSigning"
    signing.mkdir(parents=True, exist_ok=True, mode=0o700)
    key = signing / "development.keystore"
    original = Path.home() / ".android/debug.keystore"
    if not key.exists():
        if not original.is_file():
            parser.error("Build the Android app once to create its initial signing key before publishing.")
        shutil.copyfile(original, key)
        key.chmod(0o600)

    env = os.environ.copy()
    if "JAVA_HOME" not in env:
        for prefix in ("/opt/homebrew", "/usr/local"):
            jdk = Path(prefix) / "opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
            if (jdk / "bin/java").is_file():
                env["JAVA_HOME"] = str(jdk)
                break
    env.setdefault("ANDROID_HOME", str(Path.home() / "Library/Android/sdk"))
    build_directory = args.build_directory.expanduser().resolve() if args.build_directory else ROOT / "android/app/build"
    build_options = ([f"-PflixBuildDirectory={build_directory}", "--project-cache-dir",
                      str(build_directory.parent / "project-cache")] if args.build_directory else [])
    subprocess.run([str(ROOT / "android/gradlew"), "-p", str(ROOT / "android"), *build_options,
                    ":app:assembleRelease", f"-PflixVersionCode={code}", f"-PflixVersionName={version}",
                    "--console=plain"], env=env, check=True)
    apk = build_directory / "outputs/apk/release/app-release.apk"
    sdk = Path(env["ANDROID_HOME"])
    build_tools = sorted((sdk / "build-tools").iterdir(), key=lambda path: tuple(int(n) for n in re.findall(r"\d+", path.name)))
    tools = next(path for path in reversed(build_tools) if (path / "apksigner").exists())
    signature = subprocess.check_output([str(tools / "apksigner"), "verify", "--print-certs", str(apk)], env=env, text=True)
    fingerprint = re.search(r"Signer #1 certificate SHA-256 digest: ([0-9a-f]+)", signature).group(1)
    pin_file = signing / "certificate.sha256"
    if pin_file.exists() and pin_file.read_text().strip() != fingerprint:
        parser.error("Signing identity changed. Refusing to publish an incompatible update.")
    if not pin_file.exists():
        # Check the existing 0.6.0 bootstrap if it is still present.
        bootstrap = ROOT / ".build/releases/Flix-0.6.0-android-debug.apk"
        if bootstrap.exists():
            old_signature = subprocess.check_output([str(tools / "apksigner"), "verify", "--print-certs", str(bootstrap)], env=env, text=True)
            if f"certificate SHA-256 digest: {fingerprint}" not in old_signature:
                parser.error("This key does not match the APK already sent to the phone.")
        pin_file.write_text(fingerprint + "\n")
        pin_file.chmod(0o600)

    badging = subprocess.check_output([str(tools / "aapt"), "dump", "badging", str(apk)], text=True)
    if not re.search(r"package: name='com.flix.sender' versionCode='" + str(code) + "'", badging):
        parser.error("Built APK has the wrong package or version.")
    data = apk.read_bytes()
    sha = hashlib.sha256(data).hexdigest()
    objects = directory / "objects"
    objects.mkdir(exist_ok=True, mode=0o700)
    destination = objects / f"{sha}.apk"
    if not destination.exists():
        with tempfile.NamedTemporaryFile(dir=objects, delete=False) as temporary:
            temporary.write(data)
            temporary_path = Path(temporary.name)
        temporary_path.replace(destination)
    elif hashlib.sha256(destination.read_bytes()).hexdigest() != sha:
        parser.error("An existing immutable APK object was modified.")

    manifest = {"packageName": "com.flix.sender", "versionCode": code, "versionName": version,
                "minSdk": int(re.search(r"sdkVersion:'(\d+)'", badging).group(1)),
                "byteCount": len(data), "sha256": sha, "notes": args.notes}
    with tempfile.NamedTemporaryFile(mode="w", dir=directory, delete=False) as temporary:
        json.dump(manifest, temporary, indent=2)
        temporary.write("\n")
        manifest_path = Path(temporary.name)
    manifest_path.replace(directory / "latest.json")
    artifact = ROOT / ".build/releases" / f"Flix-{version}-{code}.apk"
    artifact.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(destination, artifact)
    print(f"Published Flix {version} ({code}) on the local Mac receiver.")
    if directory == (SUPPORT / "android-updates").resolve():
        documents = Path.home() / "Documents/Flix-Android.apk"
        shutil.copyfile(destination, documents)
        print(f"APK for WhatsApp: {documents}")
    print(f"Archive: {artifact}")


if __name__ == "__main__":
    main()
