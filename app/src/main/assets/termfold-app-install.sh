#!/bin/bash
set -eu
export DEBIAN_FRONTEND=noninteractive
mkdir -p /var/lib/termfold
exec 9>/var/lib/termfold/setup.lock
flock -w 120 9 || { echo "Another Debian install is running. Try again later."; exit 1; }
for tool in groupadd useradd; do
  [ -x "/usr/local/lib/termfold/shadow-lite/$tool" ] || continue
  if [ ! -e "/usr/sbin/$tool.real" ]; then
    dpkg-divert --local --rename --divert "/usr/sbin/$tool.real" --add "/usr/sbin/$tool"
  fi
  ln -sf "/usr/local/lib/termfold/shadow-lite/$tool" "/usr/sbin/$tool"
done
local_file=${4:-}
image_id=${5:-}
deps=()
if [ "$3" = desktop ]; then
  deps+=(pulseaudio libasound2-plugins)
  deps+=(tigervnc-standalone-server xauth openbox dbus-x11 fonts-dejavu-core libgl1-mesa-dri libxkbcommon-x11-0 libgtk-3-0t64 libasound2t64 libgbm1 libnss3 libxss1 libxtst6)
fi
if [ -n "$image_id" ]; then
  [[ "$image_id" =~ ^[a-f0-9-]{36}$ && "$6" =~ ^[0-9]+$ ]] || exit 1
  deps+=(squashfs-tools)
fi
install_packages() {
  local -a cmd=(apt-get -o APT::Status-Fd=1 -y --no-install-recommends --no-remove -o Dpkg::Options::=--force-confold install)
  local rc
  "${cmd[@]}" "$@" && return 0
  rc=$?
  if [ "$(dpkg-query -W -f='${db:Status-Status}' pulseaudio 2>/dev/null)" = half-configured ] &&
     getent passwd pulse >/dev/null; then
    dpkg --configure pulseaudio || return "$rc"
    "${cmd[@]}" "$@" && return 0
  fi
  # Debian adduser may create tss, then fail setting its comment because Android
  # disallows the hard link used by usermod. The postinst skips existing users.
  if [ "$(dpkg-query -W -f='${db:Status-Status}' tpm-udev 2>/dev/null)" = half-configured ] &&
     getent passwd tss >/dev/null && getent group tss >/dev/null; then
    dpkg --configure tpm-udev || return $?
    "${cmd[@]}" "$@"
  else
    return "$rc"
  fi
}
if [ -z "$local_file" ]; then
  apt-get -o Acquire::Retries=2 -o APT::Update::Error-Mode=any update
  install_packages "$1" "${deps[@]}"
else
  [[ "$local_file" =~ ^/tmp/tf-import-[0-9]+\.deb$ ]] || exit 1
  missing=()
  for dep in "${deps[@]}"; do
    if ! dpkg-query -W -f='${db:Status-Status}' "$dep" 2>/dev/null | grep -qx installed; then
      missing+=("$dep")
    fi
  done
  deps=("${missing[@]}")
  if [ -z "$image_id" ]; then
    [ "$(dpkg-deb -f "$local_file" Package)" = "$1" ] || exit 1
    deps=("$local_file" "${deps[@]}")
  fi
  if [ "${#deps[@]}" -gt 0 ]; then
    if ! compgen -G '/var/lib/apt/lists/*_Packages*' >/dev/null &&
       ! apt-get -s --no-install-recommends --no-remove install "${deps[@]}" >/dev/null 2>&1; then
      apt-get -o Acquire::Retries=2 update
    fi
    install_packages "${deps[@]}"
  fi
  if [ -n "$image_id" ]; then
    dir="/opt/termfold-images/$image_id"
    mkdir -p /opt/termfold-images
    [ ! -e "$dir" ] || exit 1
    trap 'rm -rf -- "$dir"' EXIT
    echo "Extracting AppImage"
    unsquashfs -no-progress -processors 2 -no-xattrs -offset "$6" -dest "$dir" "$local_file"
    [ -f "$dir/AppRun" ] && [ -x "$dir/AppRun" ] || { echo "Missing executable AppRun."; exit 1; }
    trap - EXIT
    exit 0
  fi
fi
# Electron packages often register a desktop entry under /opt without a matching PATH command.
if [ "$3" = desktop ] && [ "$1" = "$2" ] && dpkg-query -L "$1" | grep -q '^/usr/share/applications/.*[.]desktop$'; then
  exit 0
fi
type -P "$2" || { echo "Installed $1. Check the executable name and try again."; exit 1; }
