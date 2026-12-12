#!/bin/bash
set -eu
if [ "$1" = refresh ]; then
  mkdir -p /var/lib/termfold
  exec 9>/var/lib/termfold/setup.lock
  flock -w 30 9
  apt-get -o Acquire::Retries=1 -o APT::Update::Error-Mode=any update >/dev/null
fi
compgen -G '/var/lib/apt/lists/*_Packages*' >/dev/null || exit 1
exec apt-cache pkgnames
