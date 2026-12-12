#!/bin/bash
set -eu
# Private viewer socket and a separate authenticated X display per running app.
display=$1
dir=$2
geometry=$3
bin=$4
dpi=${5:-96}
export QT_FONT_DPI=$dpi
export GDK_DPI_SCALE="$(awk -v dpi="$dpi" 'BEGIN {printf "%.2f", dpi/96}')"
export WINIT_X11_SCALE_FACTOR="$GDK_DPI_SCALE"
args=()
if [ "${6:-}" = electron ]; then
  args=(--no-sandbox --disable-dev-shm-usage --ozone-platform=x11
        --disable-breakpad --disable-crash-reporter --force-device-scale-factor="$GDK_DPI_SCALE")
  if [ "$bin" = /usr/share/code/code ] || [ "$bin" = /usr/bin/code ]; then
    args+=(--user-data-dir="$HOME/.config/Code")
  fi
fi
export DISPLAY=:$display XAUTHORITY=$dir/auth
export XDG_SESSION_TYPE=x11 GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb
export QT_X11_NO_MITSHM=1
umask 077
if [ "$USER" = nobody ]; then
  mkdir -m 700 "$dir/runtime"
  export XDG_RUNTIME_DIR="$dir/runtime"
fi
touch "$XAUTHORITY"
xauth -f "$XAUTHORITY" add "$DISPLAY" . "$(od -An -N16 -tx1 /dev/urandom | tr -d '[:space:]')"
# XDamage already identifies changed rows for the shared viewer.
comparison=()
if [ -x "$dir/capture" ]; then comparison=(-CompareFB 0); fi
Xtigervnc "$DISPLAY" "${comparison[@]}" -dpi "$dpi" -FrameRate "${7:-60}" -geometry "$geometry" -depth 24 -nolisten tcp -auth "$XAUTHORITY" \
  -rfbport -1 -rfbunixpath "$dir/view" -rfbunixmode 0600 -SecurityTypes None -localhost -AlwaysShared -noreset >"$dir/xlog" 2>&1 &
server=$!
trap 'kill "$server" 2>/dev/null || true; rm -f "$dir/auth" "$dir/window.xml" "$dir/view"; rmdir "$dir" 2>/dev/null || true' EXIT
for i in {1..200}; do
  [ -S "/tmp/.X11-unix/X$display" ] && [ -S "$dir/view" ] && break
  kill -0 "$server" || { tail -n 5 "$dir/xlog"; exit 1; }
  sleep .05
done
[ -S "$dir/view" ] || { echo "Display unavailable"; exit 1; }
cat > "$dir/window.xml" <<'EOF'
<openbox_config xmlns="http://openbox.org/3.4/rc">
  <applications>
    <application class="*" type="normal"><decor>no</decor><maximized>yes</maximized></application>
  </applications>
</openbox_config>
EOF
if [ -x "$dir/capture" ]; then
  (cd "$dir" && exec ./capture "${geometry%x*}" "${geometry#*x}" "${7:-60}") >"$dir/capture.log" 2>&1 &
fi
accel=software
if [ -S "$dir/gpu" ] && [ -x "$dir/probe" ]; then
  if LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=virpipe VTEST_SOCKET_NAME="$dir/gpu" timeout 5 "$dir/probe" >"$dir/result" 2>&1; then
    export LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=virpipe VTEST_SOCKET_NAME="$dir/gpu"
    accel=$(head -n 1 "$dir/result")
  else
    echo "TermFoldGL: probe failed $?"
    tail -n 10 "$dir/result" | sed 's/^/TermFoldGL: /'
  fi
fi
echo "TermFoldGL: $accel"
if [ "${6:-}" = electron ]; then
  if [ "$accel" = software ]; then args+=(--disable-gpu)
  else args+=(--use-gl=angle --use-angle=gles --ignore-gpu-blocklist --enable-gpu-rasterization)
  fi
fi
openbox --sm-disable --config-file "$dir/window.xml" >/dev/null 2>&1 &
# EOF on the pipe means the Android activity closed or its process died.
exec 3<&0
cat <&3 >/dev/null &
watcher=$!
export TERMFOLD_CAMERA="$dir/camera.mjpeg"
# One private PulseAudio server per display. No TCP listener or host device access.
if command -v pulseaudio >/dev/null; then
  export PULSE_RUNTIME_PATH="$dir/pulse" PULSE_SERVER="unix:$dir/pulse/native"
  mkdir -m 700 "$PULSE_RUNTIME_PATH"
  pulseaudio -n --use-pid-file=no --disable-shm=yes --exit-idle-time=-1 \
    -L "module-native-protocol-unix socket=$dir/pulse/native auth-anonymous=1" \
    -L "module-pipe-sink sink_name=android file=$dir/output rate=48000 channels=2 format=s16le" \
    -L "module-pipe-source source_name=android_mic file=$dir/input rate=48000 channels=1 format=s16le" \
    -L "module-suspend-on-idle timeout=1" >"$dir/audio.log" 2>&1 &
  audio=$!
  for i in {1..50}; do
    [ -p "$dir/output" ] && [ -S "$dir/pulse/native" ] && break
    kill -0 "$audio" 2>/dev/null || break
    sleep .04
  done
  if [ -p "$dir/output" ]; then
    export PULSE_SINK=android PULSE_SOURCE=android_mic
    printf '%s\n' 'TermFoldAudio: ready'
    if [ -e /usr/share/alsa/alsa.conf.d/50-pulseaudio.conf ]; then
      printf '%s\n' '</usr/share/alsa/alsa.conf>' 'pcm.!default { type pulse }' 'ctl.!default { type pulse }' > "$dir/alsa.conf"
      export ALSA_CONFIG_PATH="$dir/alsa.conf"
    fi
  else
    unset PULSE_SERVER PULSE_RUNTIME_PATH
  fi
fi
# Debian's generic xdg-open honours BROWSER even when the caller uses
# /usr/bin/xdg-open directly and captures stdout (e.g. Rune's updater).
# Keep requests local to this display and pass the URL as data, never shell code.
if mkfifo "$dir/links"; then
  cat > "$dir/browser" <<'EOF'
#!/bin/bash
[[ $# == 1 && $1 == https://* && $1 != *[[:space:]]* && ${#1} -le 4000 ]] || exit 1
printf '\nTermFoldURL:%s\n' "$1" > "${0%/*}/links"
EOF
  chmod 700 "$dir/browser"
  cat <> "$dir/links" &
  export BROWSER="$dir/browser"
fi
# Scope the explicit, one-launch Firefox workaround to the browser process.
client_env=()
case "${bin##*/}" in
  vlc|cvlc|qvlc|nvlc|rvlc)
    # Under PRoot, VLC's executable-relative lookup can resolve to an Android
    # host path. Use Debian's actual multiarch directory for plugin discovery.
    for plugins in /usr/lib/*-linux-gnu*/vlc/plugins; do
      if [ -d "$plugins" ]; then
        export VLC_PLUGIN_PATH="$plugins"
        break
      fi
    done
    ;;
  firefox|firefox-esr)
    # Use a single CSS scale instead of multiplying GTK and Firefox DPI.
    # Default preferences apply to this process only. Keep the user's profile intact.
    prefs="pref(\"layout.css.devPixelsPerPx\",\"$GDK_DPI_SCALE\");"
    if [[ ${8:-} =~ ^[0-9]+$ ]]; then
      major=$(awk -F'[=.]' '/^Version=/{print $2; exit}' "/usr/lib/${bin##*/}/application.ini" 2>/dev/null || true)
      if ! [[ $major =~ ^[0-9]+$ ]]; then
        major=$(dpkg-query -W -f='${Version}' "${bin##*/}" 2>/dev/null | sed -E 's/^([0-9]+:)?([0-9]+).*/\2/')
      fi
      if [[ $major =~ ^[0-9]+$ ]]; then
        ua="Mozilla/5.0 (Android $8; Mobile; rv:$major.0) Gecko/$major.0 Firefox/$major.0"
        prefs+="pref(\"general.useragent.override\",\"$ua\");"
      fi
    fi
    client_env=(env GDK_SCALE=1 GDK_DPI_SCALE=1 "MOZ_DEFAULT_PREFS=$prefs")
    if [ "${6:-}" = firefox ]; then client_env+=(MOZ_DISABLE_CONTENT_SANDBOX=1); fi
    ;;
esac
dbus-run-session -- "${client_env[@]}" "$bin" "${args[@]}" </dev/null &
client=$!
result=0
wait -n -p finished "$client" "$server" "$watcher" || result=$?
if [ "${finished:-}" = "$client" ] && [ "$result" != 0 ]; then
  printf 'Application exited with status %s\n' "$result" >&2
fi
if [ "${finished:-}" = "$client" ] && [ "$result" = 0 ]; then
  : > "$dir/client-closed"
fi
exit "$result"
