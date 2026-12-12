#!/bin/bash
set -euo pipefail
dpkg --print-architecture
[ -n "$1" ] || exit 0
dpkg-deb -f "$1" Package
dpkg-deb -f "$1" Architecture
dpkg-deb --fsys-tarfile "$1" | tar -tf - | awk -F/ '
  /^(\.\/)?(usr\/)?(bin|games)\/[A-Za-z0-9][A-Za-z0-9._+-]*$/ && n++ < 64 { print $NF }
'
