#!/bin/bash
set -eu
dir=/opt/acp/antigravity-acp
if [ ! -x "$dir/antigravity" ]; then
  case "$(dpkg --print-architecture)" in
    arm64) target=linux-arm/cli_linux_arm64.tar.gz
      hash=b9669b72775e0fe604ae71389b2b4fd34bf4a0dc8ed4edae7806349a677a6a20 ;;
    amd64) target=linux-x64/cli_linux_x64.tar.gz
      hash=617ab53be8c77ad6c496ca9d3d108f569612b82785d639c69c45b0075b263555 ;;
    *) echo "Antigravity requires 64-bit Linux." >&2; exit 1 ;;
  esac
  mkdir -p "$dir"
  (
    flock -w 300 9 || exit 1
    [ ! -x "$dir/antigravity" ] || exit 0
    tmp=$(mktemp -d "$dir/download.XXXXXX")
    trap 'rm -rf "$tmp"' EXIT
    curl -fL --retry 2 -o "$tmp/cli.tar.gz" "https://storage.googleapis.com/antigravity-public/antigravity-cli/1.5.29-4984632496750592/$target"
    echo "$hash  $tmp/cli.tar.gz" | sha256sum -c - >&2
    tar xzf "$tmp/cli.tar.gz" -C "$tmp" antigravity
    chmod 755 "$tmp/antigravity"
    mv "$tmp/antigravity" "$dir/"
    echo '{"version":"1.5.29","command":"/opt/acp/antigravity-acp/antigravity","args":["acp","--process-per-session"]}' > "$dir/manifest.json"
  ) 9>/opt/acp/agy.lock
fi
exec "$dir/antigravity" "$@"
