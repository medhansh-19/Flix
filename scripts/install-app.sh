#!/bin/bash
set -euo pipefail
repo_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
destination="${1:-$HOME/Applications/Flix.app}"
if [[ "$destination" != *.app ]]; then
    printf 'Destination must end in .app\n' >&2
    exit 1
fi
if [[ -e "$destination" ]]; then
    identifier=$(/usr/libexec/PlistBuddy -c 'Print CFBundleIdentifier' "$destination/Contents/Info.plist")
    if [[ "$identifier" != dev.flix.mac ]]; then
        printf 'Destination is not an existing Flix app. Choose another location.\n' >&2
        exit 1
    fi
    if pgrep -f "^$destination/Contents/MacOS/Flix" >/dev/null; then
        printf 'Quit the installed Flix before replacing it. Pairings and arrivals will be preserved.\n' >&2
        exit 1
    fi
fi
"$repo_dir/scripts/build-app.sh"
parent="$(dirname -- "$destination")"
mkdir -p "$parent"
staging="$(mktemp -d "$parent/.flix-install.XXXXXXXX")"
trap 'rm -rf -- "$staging"' EXIT
ditto "$repo_dir/.build/Flix.app/" "$staging/Flix.app"
codesign --verify --strict "$staging/Flix.app"
if [[ -e "$destination" ]]; then
    mv -- "$destination" "$staging/Previous.app"
fi
if ! mv -- "$staging/Flix.app" "$destination"; then
    if [[ -e "$staging/Previous.app" ]]; then mv -- "$staging/Previous.app" "$destination"; fi
    exit 1
fi
printf 'Installed %s\nLaunch at Login is optional in the Flix menu.\n' "$destination"
