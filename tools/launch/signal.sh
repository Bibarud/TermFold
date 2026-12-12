#!/bin/bash
# Live terminal performance for the film. Run with bash signal.sh pulse|meters|trace|packages.
printf '\e[2J\e[H\e[?25l'
trap 'printf "\e[?25h\e[0m"' EXIT
case "$1" in
pulse)
  printf '\e[38;5;215m~/signal  \e[0m$ '
  for c in b a s h ' ' p u l s e; do printf '%s' "$c"; sleep .12; done
  sleep .32
  printf '\n\n\e[38;5;215m  Signal    \e[90m/    stereo    /    48 kHz\e[0m\n'
  bars=(▁ ▂ ▃ ▄ ▅ ▆ ▇ █ ▇ ▆ ▅ ▄ ▃ ▂)
  for ((t=0;t<800;t++)); do
    line=''
    for ((i=0;i<42;i++)); do
      j=$(( (i+t+i*i/12+t/6)%14 ))
      line+="${bars[j]}"
    done
    printf '\e[5;1H\e[38;5;215m  %s\n\e[38;5;209m  %s\n\n\e[0m  00:%02d.%02d    \e[90mL + R\e[0m   ' "$line" "$prev" $((t/12)) $((t%12*8))
    prev=$line
    sleep .055
  done;;
trace)
  printf '\e[36m~/signal  \e[0m$ tail -f /proc/loadavg\n\n'
  for ((i=0;i<200;i++)); do read a b c d e < /proc/loadavg
    printf '\e[90m  %04d  \e[36mload  \e[0m%s    %s    %s   \e[90m%s\e[0m\n' "$i" "$a" "$b" "$c" "$d"
    sleep .21
  done;;
meters)
  blocks='━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━'
  for ((t=0;t<600;t++)); do
    printf '\e[H\n'
    for i in kick bass snare synth noise master; do
      n=$((RANDOM%24+6))
      printf '  %-8s  \e[38;5;150m%s\e[90m%s\e[0m\n' "$i" "${blocks:0:n}" "${blocks:n}"
    done
    sleep .085
  done;;
packages)
  printf '\e[38;5;213mDebian 13   \e[0m/   packages\n\n'
  dpkg-query -W | while read pkg version; do
    printf '  \e[38;5;213m%-23.23s\e[0m %s\n' "$pkg" "$version"; sleep .18
  done;;
esac
