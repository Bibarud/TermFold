# Orbit

The 30-second TermFold launch film combines Android phone footage of the Install store and Orbit with emulator shell recordings in `footage/`. Build the demo package with `python -m pip install ziglang` and `python tools/launch/build-orbit.py`. Import `.work/termfold-orbit_arm64.deb` through Install → File on an ARM64 device. The three phone shots `store`, `setup` and `orbit` are cropped to exclude Android system bars before rendering. The tablet recording is 1600 × 1120 and the emulator phone recordings are 900 × 1800. The edit follows the original presentation timestamps, crops Android system bars and projects each moving screen into the shot.

The waveform and meters are animated terminal art. Run `bash signal.sh pulse`, `bash signal.sh meters`, `bash signal.sh trace` and `bash signal.sh packages` in separate Debian shells to recreate the performance. The score is synthesized from scratch at 100 BPM.

## Render

From the repository root with Python, FFmpeg and FFprobe on PATH, run

```sh
python -m pip install numpy scipy opencv-python pillow
python tools/launch/score.py
python tools/launch/film.py --proof
python tools/launch/film.py --poster
python tools/launch/film.py
ffmpeg -y -i .work/launch.mp4 -c:v libx264 -preset fast -crf 19 -c:a copy -movflags +faststart docs/media/termfold-promo.mp4
ffmpeg -y -ss 7.2 -t 12 -i .work/launch.mp4 -vf "fps=9,scale=600:-2:flags=lanczos,split[a][b];[a]palettegen=max_colors=96[p];[b][p]paletteuse=dither=none" docs/media/termfold-demo.gif
```

The proof frames and master stay in `.work/`. Update `docs/media/tour.vtt` if the timing changes.
