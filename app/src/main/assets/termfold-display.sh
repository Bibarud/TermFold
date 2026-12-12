#!/bin/bash
set -eu
# Private viewer socket and a separate authenticated X display per running app.
display=$1
dir=$2
geometry=$3
bin=$4
export DISPLAY=:$display XAUTHORITY=$dir/auth
export XDG_SESSION_TYPE=x11 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb
export QT_X11_NO_MITSHM=1
umask 077
touch "$XAUTHORITY"
xauth -f "$XAUTHORITY" add "$DISPLAY" . "$(od -An -N16 -tx1 /dev/urandom | tr -d '[:space:]')"
Xtigervnc "$DISPLAY" -geometry "$geometry" -depth 24 -nolisten tcp -auth "$XAUTHORITY" \
  -rfbport -1 -rfbunixpath "$dir/view" -rfbunixmode 0600 -SecurityTypes None -localhost -AlwaysShared -noreset &
server=$!
trap 'kill "$server" 2>/dev/null || true; rm -f "$dir/auth" "$dir/window.xml" "$dir/view"; rmdir "$dir" 2>/dev/null || true' EXIT
for i in {1..200}; do
  [ -S "/tmp/.X11-unix/X$display" ] && [ -S "$dir/view" ] && break
  kill -0 "$server" || exit 1
  sleep .05
done
[ -S "$dir/view" ] || { echo "Display unavailable"; exit 1; }
cat > "$dir/window.xml" <<'EOF'
<openbox_config xmlns="http://openbox.org/3.4/rc">
  <applications>
    <application class="*" type="normal"><maximized>yes</maximized></application>
  </applications>
</openbox_config>
EOF
openbox --sm-disable --config-file "$dir/window.xml" &
# EOF on the pipe means the Android activity closed or its process died.
exec 3<&0
cat <&3 >/dev/null &
watcher=$!
dbus-run-session -- "$bin" </dev/null &
client=$!
wait -n "$client" "$server" "$watcher"
