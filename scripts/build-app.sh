#!/bin/bash
set -euo pipefail

repo_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
build_dir="$repo_dir/.build"
source_dir="$repo_dir/Sources/Flix"
app_path="$build_dir/Flix.app"

# File Provider adds Finder metadata to app bundles in synced workspaces.
# Keep the signed bundle local and link it from the checkout.
checkout_key="$(printf '%s' "$repo_dir" | shasum -a 256 | cut -c1-16)"
bundle_dir="$HOME/Library/Caches/dev.flix.mac/$checkout_key"
local_app="$bundle_dir/Flix.app"
mkdir -p "$bundle_dir" "$build_dir"
staging_dir="$(mktemp -d "$bundle_dir/flix.XXXXXXXX")"
trap 'rm -rf -- "$staging_dir"' EXIT
contents="$staging_dir/Flix.app/Contents"
mkdir -p "$contents/MacOS" "$contents/Resources"

cp -X "$source_dir/Info.plist" "$contents/Info.plist"
cp -X "$source_dir/Resources/"* "$contents/Resources/"
for arch in arm64 x86_64; do
    xcrun swiftc -swift-version 6 -O -module-name Flix \
        -target "$arch-apple-macosx14.0" \
        "$source_dir/"*.swift -o "$staging_dir/Flix-$arch"
done
xcrun lipo -create "$staging_dir/Flix-arm64" "$staging_dir/Flix-x86_64" -output "$contents/MacOS/Flix"
xcrun swift "$repo_dir/scripts/make-icon.swift" "$staging_dir/Flix.iconset"
iconutil -c icns "$staging_dir/Flix.iconset" -o "$contents/Resources/Flix.icns"
codesign --force --sign "${FLIX_SIGN_IDENTITY:--}" "$staging_dir/Flix.app"
codesign --verify --strict "$staging_dir/Flix.app"

if [[ -d "$local_app" ]]; then
    mv -- "$local_app" "$staging_dir/Previous.app"
fi
mv -- "$staging_dir/Flix.app" "$local_app"
if [[ -d "$app_path" && ! -L "$app_path" ]]; then
    mv -- "$app_path" "$staging_dir/Checkout.app"
fi
ln -sfn -- "$local_app" "$app_path"
printf '%s\n' "$app_path"
