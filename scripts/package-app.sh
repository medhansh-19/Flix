#!/bin/bash
set -euo pipefail
repo_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
"$repo_dir/scripts/build-app.sh"
output="$repo_dir/.build/releases"
mkdir -p "$output"
version=$(/usr/libexec/PlistBuddy -c 'Print CFBundleShortVersionString' "$repo_dir/.build/Flix.app/Contents/Info.plist")
archive="$output/Flix-$version-macOS-universal.zip"
ditto -c -k --sequesterRsrc --keepParent "$repo_dir/.build/Flix.app/" "$archive"
printf '%s\n' "$archive"
