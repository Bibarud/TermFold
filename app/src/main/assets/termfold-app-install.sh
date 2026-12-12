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
apt-get -o Acquire::Retries=2 -o APT::Update::Error-Mode=any update
deps=()
if [ "$3" = desktop ]; then
  deps=(tigervnc-standalone-server xauth openbox dbus-x11 fonts-dejavu-core libgl1-mesa-dri)
fi
apt-get -o APT::Status-Fd=1 -y --no-install-recommends --no-remove -o Dpkg::Options::=--force-confold install "$1" "${deps[@]}"
type -P "$2" || { echo "Installed $1. Check the executable name and try again."; exit 1; }
