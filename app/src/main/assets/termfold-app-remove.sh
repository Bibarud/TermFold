#!/bin/bash
set -eu
export DEBIAN_FRONTEND=noninteractive
pkg=$1
[[ "$pkg" =~ ^[a-z0-9][a-z0-9.+-]+$ ]] || exit 1
mkdir -p /var/lib/termfold
exec 9>/var/lib/termfold/setup.lock
flock -w 120 9 || { echo "Another Debian install is running. Try again later."; exit 1; }
if [ -n "${5:-}" ]; then
  [[ "$5" =~ ^[a-f0-9-]{36}$ && "$pkg" = "image-$5" ]] || exit 1
  rm -rf -- "/opt/termfold-images/$5"
  exit 0
fi
case "$pkg" in
  tigervnc-standalone-server|xauth|openbox|dbus-x11|fonts-dejavu-core|libgl1-mesa-dri|apt|dpkg|bash|curl|ca-certificates|proot|util-linux)
    echo "$pkg is required by TermFold."; exit 1 ;;
esac
status=$(dpkg-query -W -f='${db:Status-Status}' "$pkg" 2>/dev/null || true)
case "$status" in
  ""|not-installed|config-files) exit 0 ;;
esac
# Never purge configuration or automatically remove other packages.
dpkg --remove "$pkg"
