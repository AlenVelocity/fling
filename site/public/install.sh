#!/bin/sh
# Installs the latest stable or a requested version of Fling for macOS into /Applications and opens it.
#
#   curl -fsSL https://fling.alen.is/install.sh | sh
#
# Append -s -- X.Y.Z to sh to request a particular release.
#
# Fling is not notarised, so a disk image downloaded in a browser is stopped
# by Gatekeeper ("Apple could not verify..."). Gatekeeper only checks files a
# browser has marked as downloaded; curl does not mark them, so a copy
# installed this way opens straight away. Read this file before running it:
# it downloads the release from GitHub, copies Fling.app and does nothing else.

set -eu

APP="Fling"
REPO="AlenVelocity/fling"

say() { printf '%s\n' "$*"; }
fail() { printf 'Install failed: %s\n' "$*" >&2; exit 1; }

# Everything runs from here, so a download cut off halfway runs nothing.
main() {
  [ "$(uname -s)" = "Darwin" ] || fail "this installs the Mac app. On Windows and Android, download from https://github.com/$REPO/releases/latest"

  if [ "$#" -eq 0 ]; then
    tag_url=$(curl -fsSLI -o /dev/null -w '%{url_effective}' "https://github.com/$REPO/releases/latest") ||
      fail "could not reach GitHub"
    tag=${tag_url##*/}
    version=${tag#v}
  else
    [ "$#" -eq 1 ] || fail "expected one version"
    version=$1
    tag=v$version
  fi
  case "$version" in *[!0-9.]*|'') fail "invalid version" ;; esac
  printf '%s\n' "$version" | grep -Eq '^[0-9]+[.][0-9]+[.][0-9]+$' || fail "expected X.Y.Z"

  dmg="${APP}_${version}_universal.dmg"
  work=$(mktemp -d)
  mount="$work/mount"
  trap 'hdiutil detach -quiet "$mount" 2>/dev/null || true; rm -rf "$work"' EXIT INT TERM

  say "Downloading $APP $version..."
  curl -fL --progress-bar -o "$work/$dmg" "https://github.com/$REPO/releases/download/$tag/$dmg" ||
    fail "could not download $dmg"

  mkdir "$mount"
  hdiutil attach -quiet -nobrowse -readonly -noautoopen -mountpoint "$mount" "$work/$dmg" ||
    fail "could not open the disk image"
  [ -d "$mount/$APP.app" ] || fail "the disk image has no $APP.app"

  # /Applications when this account can write there, otherwise ~/Applications.
  dest="/Applications"
  if [ ! -w "$dest" ]; then
    dest="$HOME/Applications"
    mkdir -p "$dest"
  fi

  # An older copy that is running would keep its files open.
  if pgrep -xq "$APP"; then
    say "Quitting the running $APP..."
    pkill -x "$APP" || true
    i=0
    while pgrep -xq "$APP" && [ "$i" -lt 20 ]; do sleep 0.25; i=$((i + 1)); done
  fi

  say "Installing to $dest/$APP.app..."
  rm -rf "$dest/$APP.app"
  ditto "$mount/$APP.app" "$dest/$APP.app"
  # Not needed for a copy curl fetched, but harmless if anything marked it.
  xattr -dr com.apple.quarantine "$dest/$APP.app" 2>/dev/null || true

  open "$dest/$APP.app"
  say "$APP $version is installed and open. Its icon is in the menu bar."
  say "Updating? macOS ties Screen Recording and Accessibility to the exact build. If grabs stop"
  say "working, remove the old Fling line under System Settings > Privacy & Security and allow it again."
}

main "$@"
