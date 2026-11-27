#!/usr/bin/env bash
# Build and publish a personal release to xinghelee/HGTV so the in-app updater can find it.
# Usage: scripts/release_personal.sh [notes]
# versionCode = upstream versionCode * 100 + HONGGUOTV_PATCH, so personal builds between
# upstream releases (HONGGUOTV_PATCH=1, 2, ...) never collide with the next upstream code.
set -euo pipefail
repo_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_dir"
REPOSITORY=xinghelee/HGTV
# Own update server (https://hg.xinghelee.com/hgtv/), served by Caddy from /opt/hgtv on liquid-tokyo.
SERVER_HOST=liquid-tokyo
SERVER_DIR=/opt/hgtv/hgtv
SSH="ssh -o PreferredAuthentications=publickey -o PasswordAuthentication=no -o ConnectTimeout=10"
notes="${1:-个人构建}"
# HONGGUOTV_REQUIRED=1 makes every older install prompt for this release; otherwise the previous
# floor is carried forward so a later optional release cannot hide an earlier required one.

[[ -z "$(git status --porcelain)" ]] || { echo "Working tree not clean" >&2; exit 1; }
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 17)}"

gradle_file=kotlin-tv/app/build.gradle.kts
patch="${HONGGUOTV_PATCH:-0}"
version="$(sed -n 's/.*versionName = .*?: "\([^"]*\)".*/\1/p' "$gradle_file")"
[[ "$patch" == 0 ]] || version="$version.$patch"
code=$(( $(sed -n 's/.*versionCode = .*?: \([0-9]*\).*/\1/p' "$gradle_file") * 100 + patch ))
tag="kotlin-v$version-xh"  # suffix keeps personal tags distinct from upstream tags
export HONGGUOTV_VERSION_NAME="$version" HONGGUOTV_VERSION_CODE="$code"

./kotlin-tv/gradlew -p kotlin-tv :core:test :app:testDebugUnitTest :app:assembleRelease --console=plain

out="$repo_dir/outputs/release-$tag"
rm -rf "$out" && mkdir -p "$out"
built=kotlin-tv/app/build/platform/outputs/apk/release
apk="hongguotv-kotlin-$version-android6.apk"
cp "$built/app-universal-release.apk" "$out/$apk"
cp "$built/app-armeabi-v7a-release.apk" "$out/hongguotv-kotlin-$version-android6-arm32-v7a.apk"
cp "$built/app-arm64-v8a-release.apk" "$out/hongguotv-kotlin-$version-android6-arm64-v8a.apk"

size=$(stat -f %z "$out/$apk")
sum=$(shasum -a 256 "$out/$apk" | cut -d' ' -f1)
NOTES="$notes" VERSION="$version" CODE="$code" TAG="$tag" APK="$apk" SIZE="$size" SUM="$sum" \
  COMMIT="$(git rev-parse HEAD)" REQUIRED="${HONGGUOTV_REQUIRED:-0}" \
  PREVIOUS="$(curl -fsS --max-time 15 https://hg.xinghelee.com/hgtv/update.json)" python3 - > "$out/update.json" <<'PY'
import json, os
e = os.environ
entry = dict(name=e['APK'], size=int(e['SIZE']), sha256=e['SUM'])
floor = int(e['CODE']) if e['REQUIRED'] == '1' else int(json.loads(e['PREVIOUS']).get('minVersionCode', 0))
print(json.dumps(dict(schema=1, packageName='com.hongguotv.nativeapp', versionCode=int(e['CODE']),
    versionName=e['VERSION'], minSdk=23, minVersionCode=floor, tag=e['TAG'], sourceCommit=e['COMMIT'],
    notes=e['NOTES'], apk=entry, platformApk=entry), ensure_ascii=False, indent=2))
PY
(cd "$out" && shasum -a 256 *.apk update.json > SHA256SUMS)

# APK goes up first so the server's update.json never points at a missing file.
$SSH "$SERVER_HOST" "mkdir -p $SERVER_DIR/$tag"
rsync -a -e "$SSH" "$out/$apk" "$SERVER_HOST:$SERVER_DIR/$tag/"
$SSH "$SERVER_HOST" "chmod -R a+rX $SERVER_DIR"

git tag "$tag"
git push origin HEAD "refs/tags/$tag"
gh release create "$tag" --repo "$REPOSITORY" --title "红果短剧 TV $version" --notes "$notes" --latest "$out"/*
rsync -a -e "$SSH" "$out/update.json" "$SERVER_HOST:$SERVER_DIR/update.json.tmp"
$SSH "$SERVER_HOST" "chmod a+r $SERVER_DIR/update.json.tmp && mv $SERVER_DIR/update.json.tmp $SERVER_DIR/update.json"
curl -fsS --resolve hg.xinghelee.com:443:45.76.53.2 https://hg.xinghelee.com/hgtv/update.json | grep -q "\"versionCode\": $code," \
  || { echo "Server update.json check failed" >&2; exit 1; }
echo "Published $tag ($code) to https://github.com/$REPOSITORY/releases/tag/$tag"
