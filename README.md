<img src="docs/media/logo.png" width="76" alt="">

# TermFold

**Run Linux desktop apps and shells on Android. No root required.**

Launch graphical apps from your home screen, tile terminals side by side and work with coding agents on your phone or tablet.

[Download the latest release](https://github.com/Bibarud/TermFold/releases/latest) · [Website](https://bibarud.github.io/TermFold/) · [Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/Bibarud/TermFold)

<a href="docs/media/termfold-promo.mp4">
  <picture>
    <source media="(prefers-reduced-motion: reduce)" srcset="docs/media/poster.png">
    <img src="docs/media/termfold-demo.gif" alt="TermFold on Android, from a Debian package search to launching a Linux app and tiling shells">
  </picture>
</a>

[Watch the 30-second launch film with sound](docs/media/termfold-promo.mp4) · [Phone](docs/screenshots/phone.png) · [Tablet](docs/screenshots/terminal.png) · [ACP chat](docs/screenshots/chat.png)

The film shows a real phone installing Orbit, a small X11 graphics demo built for the shoot. The shell scenes were recorded on an emulator. Some sequences are sped up.

## Moving from 2.3

**Keep the old app installed.** TermFold Mobile 2.4 has a new Android package and signing key. Download the APK directly from GitHub. Android installs it alongside TermFold 2.3. The previous in-app updater cannot apply this release.

1. Open TermFold Mobile and choose **Copy from TermFold 2.3** on first launch or in Settings.
2. In the Android folder picker, open the side menu, select **TermFold** with the old orange icon, then **projects**. Choose that folder for all projects or select one project. Grant access.
3. Check the copies in the new app. Hidden files such as `.git` and `.env`, Linux permissions, packages, sessions and sign-ins are **not** transferred by the folder picker. Back up your originals independently. For Git projects, push your work and clone it again to retain history.

## Linux apps

TermFold bundles Debian 13 with PRoot. Use the built-in store for Debian packages or import compatible Linux apps for your device’s architecture.

Choose **Apps → + Install → File** to pick a local `.deb` or type 2 `.AppImage` from Android storage. Choose **URL** for a direct HTTPS download (up to 2 GB). Review the executable or launcher name, turn off **Graphical app** for terminal tools, then tap **Install**. Import only trusted files. Packages can run installation scripts and apps share access to your Debian files.

Choose a build for the device’s Debian architecture. Most phones use **arm64**. A Debian package marked **all** can also be installed. An **amd64** or **x86_64** download needs an x86-64 device. AppImages are extracted inside TermFold and launched through `AppRun` without FUSE. Allow space for extraction. Missing dependencies and desktop tools may need a network connection. Removing an imported app leaves the original file in storage.

Open **Apps → + Install** to search Debian package names. Use the arrows to browse 24 results per page. Refresh loads the latest Debian index. The store caches the [Debian 13 icon archive](https://deb.debian.org/debian/dists/trixie/main/dep11/) on first use (about 7 MB). Packages without artwork use a fallback icon. The terminal icon lets you enter a package and executable manually. Some results are libraries without launchers. For example, install `x11-apps` with the executable `xclock`. Turn off **Graphical app** for terminal tools such as `htop`. Tap an installed app to open it, or use **⋮ → Pin to home screen** to request an Android home-screen shortcut.

Apps run inside the same Debian environment and share its files. The first graphical install downloads X11, Openbox, fonts and Mesa. On the test emulator, xclock and dependencies downloaded 107 MB and used 438 MB once installed. Apps that require privileged services, a particular GPU, audio devices or a full desktop may fail.

Tap an icon to launch it. Long-press the icon or use **⋮** to pin it, uninstall it or configure Electron compatibility. Check the launcher names before removing a package. Android may leave a disabled shortcut on the home screen.

### Desktop controls

Swipe vertically to scroll. Hold before moving to drag or select text. The arrow button toggles the mouse pointer. The keyboard opens when a tap reveals a text cursor. If the keyboard would cover a tapped field, the desktop slides up to keep it visible and returns when you dismiss the keyboard. Tap the keyboard button to show or hide it. The sliders button changes the app’s display size on its next launch.

TermFold uses the available display resolution with a 12-megapixel memory limit. On ARM64 it tests OpenGL through a private VirGL server and the Android graphics driver. If the test fails, it falls back to software rendering. TermFold requests the highest refresh rate at the current resolution. On ARM64 devices running Android 11 or later, desktops up to six megapixels can share changed rows with Android through memory. A private socket carries the pixels if shared memory is unavailable. Actual frame rates depend on Android, the Linux app and the amount of screen content changing. Applications can choose their own renderer. Vulkan-only programs may still run on the CPU or fail.

TermFold checks Debian packages and AppImages for Electron runtime files. It selects graphics and scaling options automatically when you enable Electron compatibility for an app. It disables Electron’s internal sandbox for that app because the Debian environment runs as simulated root. Only enable it for trusted apps and content. The Android app sandbox stays in effect. No device root is required.

## First launch

After Debian unpacks, choose a theme and follow the five-step tour. Skip it at any time or reopen it from **Settings → Setup and guided tour**. The final step can take you straight to project creation.

**Settings → Appearance** applies the same palette to the workspace, terminal, files and agent chat. Choose AMOLED for a pure black background. Websites keep their own styles.

## Terminal workspaces

Open a project and a shell. The numbers across the top match the terminal entries in the
project. Tap a number to start its saved command or return to a running shell. The plus
button adds a plain shell. Tap any tile to focus it. The accent border marks the destination
for typing, paste and search. The window button switches between a single terminal and tiles.

Tall phones stack two terminals when space allows. Wider screens fit two columns and up to
four terminals. Opening the keyboard or file browser can reduce the visible count. Hidden
shells keep running. Tap **×** to close the active shell or delete its saved entry. Closing stops its commands. Deleting also removes the entry from the project. Both keep the project files. The sliders button contains font and restart controls.

When another shell is running, it takes focus. Closing the last one returns to the project. Use **⋮ → Edit** on a shell or ACP entry to rename it, change its startup command or select another agent. A rename keeps the current process running.

Under **Settings → Linux environment** you can change the Debian mirror. Enter a base URL such as
`https://deb.debian.org` that serves both `/debian` and `/debian-security`. Save and run
`apt update`. For a failed initial setup, run `termfold-setup` again. The setting edits the
bundled Debian sources file and preserves its signing keys.

Arabic rendering is optional and off by default. Enable it in Settings to
shape Arabic runs with the Android system font. Terminal selection uses logical cell order.
Styled output, full-screen applications and mixed-direction editing may still have limitations.

32-bit ARM support is experimental. The build includes Debian armhf, ARM PRoot and a guest
compatibility shim. Some agent publishers only distribute 64-bit binaries. Use a plain shell
on these devices.

## Switch between running apps

Each Linux launcher opens in its own Android task. Tap the same icon in Apps or on your home screen to return to that window. Use Android Recents to switch between apps. Close a window with **×** to end its session.

## Troubleshoot Linux apps

**VLC.** Launch VLC from Apps. TermFold starts its desktop session with a simulated nonzero user ID and finds Debian's VLC plugins directly. The regular terminal still uses simulated root for package management.

**Audio and devices.** New graphical installations include PulseAudio and the ALSA plugins. For an existing installation without audio, run `apt-get update && apt-get install --no-install-recommends pulseaudio libasound2-plugins` in a shell and reopen the app. If Debian creates the pulse account but fails while setting its comment, run `dpkg --configure pulseaudio`. Linux apps using this display's PulseAudio server or the default ALSA output play through Android media audio.

Use the sliders in the Linux window to enable the microphone or camera for that session. Android asks for permission. Both inputs stop when the activity pauses. Only enable them with trusted Linux software because processes share the same Debian environment. Use the PulseAudio source `android_mic` for input. For a camera reader that accepts a Motion JPEG stream, use the path shown in the dialog or `$TERMFOLD_CAMERA` inside the launched process. Apps requiring a V4L2 webcam device cannot use this stream directly.

**OpenCode (Rune) updates.** If Rune's Update button reports `xdg-open exit status: 3`, install TermFold Mobile 2.4.5 or later and reopen Rune. Tap **Update**, review the HTTPS destination and choose **Open** to continue on Android. For a Debian package, download the matching architecture, close Rune and import the new `.deb` from **Apps → + Install → File**. Reuse the same package and executable to keep the existing launcher.

Choose **Settings → Repair agent** to pick an ACP agent. When a package operation fails, a graphical app stops unexpectedly or TermFold detects a child process crash, tap **Ask repair agent**. Review the draft, remove any private details and press Send. No report is sent automatically. The agent runs in your Debian home directory and can access your Linux files. Use a trusted agent and review its proposed changes. Permission prompts depend on the agent.

Enable **Settings → Auto-test** once for all Linux apps. It is off by default and stays set across restarts. Save your work before starting a repair. When an image-capable repair agent ends a response with `[test-app]`, TermFold can restart the app under repair and send its Linux window or startup error back automatically. Each foreground repair session allows up to three automatic checks. A window can contain private data. Turn the switch off in Settings to stop automatic checks across all apps.

For manual checks, **Restart & test** launches the app again. **Check window** captures the current Linux display without restarting it. Review the preview before sharing it. A blank window or failed launch produces a diagnostic instead. A screenshot can show that an app opened, but you still need to test playback and other interactions.

Firefox requests mobile sites by default on phones and desktop sites on tablets. To change this, open the sliders in Firefox’s TermFold toolbar, toggle **Request mobile sites**, then save and close the window with **×**. Reopen Firefox for the change to take effect. Individual sites decide which layout to serve.

If Firefox ESR tabs crash because the browser cannot load fonts, **Compatibility mode** disables Firefox's content sandbox for that launch. This exposes Linux files to greater risk from web content. Use it only with trusted content. Choose **Keep sandbox** for normal browsing.

## Working with agents

For Google Antigravity on 64-bit devices, run `agy` in a shell or choose **ACP → Google Antigravity**. The first download is large. For authentication, run `agy acp --login` in a shell and retry the chat. Some Android kernels cannot start the native agent. See [Google’s ACP guide](https://antigravity.google/docs/ide/extensions/acp/).

Run an agent CLI in a shell or add an [ACP](https://agentclientprotocol.com) session. Sign in using the agent’s instructions. Available models, commands and history depend on the provider.

**Codex ACP on Android.** If Bubblewrap reports `cannot establish app-server socket mount isolation`, ask Codex to use `run_approved` from the `termfold-shell` MCP server. For example, ask it to run `pwd` with `run_approved`. This requires Python 3 in the guest. Reopen the ACP session after updating TermFold.

Review the project directory and arguments before choosing **Run once**. The command runs outside Bubblewrap and can access other Linux files. Approval covers the program and its child processes, including commands inside scripts. Each new request needs a separate decision. The fallback leaves Codex’s sandbox settings unchanged and is available only in TermFold’s Codex ACP sessions.

- Type `/` for commands. Use `/new` for a fresh conversation and `/resume` when the agent supports history. **Hide** removes a conversation from TermFold’s list and keeps the provider’s copy.
- Expand a tool call to inspect the output or diff. Approvals appear in order. Check the file or command before allowing it.
- Send another message while the agent works to queue it. Paste a long block as a text attachment or attach an image.

## Browser

Tap the globe to preview your site. With a development server listening on port 5173, try these in another shell.

```sh
termfold-browser open 5173
termfold-browser snapshot
termfold-browser snapshot --changed
```

The browser returns a compact view of visible controls. Use the references from the latest snapshot for actions. Agents can also use MCP tools. See the [browser guide](app/src/main/assets/termfold-browser-skill.md).

**Codex CLI.** TermFold 2.4.9 registers the browser once in the Linux guest’s default Codex configuration. Restart Codex after updating and run `/mcp` to check for `termfold-browser`. Ask Codex to use `browser_text` or `browser_snapshot` directly. Browser tools work even when Bubblewrap cannot start a shell command.

Existing custom and disabled entries are preserved. To opt out, run `codex mcp remove termfold-browser`. To register again, or if you use a separate Codex home, run this in the corresponding Linux shell.

```sh
codex mcp add termfold-browser -- /opt/node/bin/node /usr/local/bin/termfold-browser mcp
```

The MCP tool list and installed guide together dropped from 2,724 to 1,472 tokens in a local comparison using `o200k_base`. Page content and model tokenizers affect actual session usage.

## Files and projects

Projects live in `~/projects` in Debian. Start empty, clone a Git repository or import files from Android. Use Files to edit, search, export or share them. Android’s file picker can also open project files.

## Install

1. Download the `.apk` from the [latest release](https://github.com/Bibarud/TermFold/releases/latest)
   and install it (allow installs from your browser or file manager when asked).
2. Open TermFold and tap **New project**. Start empty, clone from Git or import a folder from your device.
3. Open **Shell**. The first time, it sets up Debian for coding (updates, build tools, git,
   Python, Node 22). This downloads a few hundred MB, once.
4. Type `claude`, `codex`, `gemini`, `opencode` or `pi`, or add an **ACP** session for the native
   chat. Sign in once in a Shell (for example `claude` or `codex login`), and the chat uses the
   same sign-in.

Requirements: Android 8.0+ on an ARMv7, arm64 or x86_64 device, and a
few GB of free space for Debian and the tools you install.

**Automatic updates:** add the repo to [Obtainium](https://github.com/ImranR98/Obtainium) (badge
above) and it installs each new release for you.

**Why not Google Play?** Play only accepts apps that target a recent Android version, and those
are not allowed to run programs they ship themselves, which is exactly what a Linux environment
does. TermFold targets an older version on purpose (Termux does the same), so it is distributed
here instead. Check the SHA-256 checksum on the release page. The TermFold Mobile signing certificate from 2.4 onward has SHA-256 fingerprint `FD47E6E52E2224BC86EDFECFFBDD04747410999CD0570724B527A6071CE6605A`.

## How it works

```
TermFold (Kotlin, Jetpack Compose)
  ├── Terminal: Termux's terminal emulator + view, on a real PTY
  ├── ACP client: JSON-RPC over the agent's stdio, rendered as native UI
  └── PRoot (userspace chroot, from nativeLibraryDir)
        └── Debian 13 base image, unpacked into app storage, persistent
              └── bash, apt, git, python, node, the agents…
```

Projects are ordinary directories in `~/projects`, and every shell or agent session starts in
its project. Nothing depends on Android's shared storage, which cannot hold symlinks, hard links,
permissions or executables. Android also forbids hard links in app storage, so a tiny library
preloaded into every guest program (`/etc/ld.so.preload`, as a distribution would) turns a refused
hard link into a real copy: dpkg, npm, git, pip and tar all work unchanged. Everything installed
with `apt` or `npm` persists across restarts and app updates.

Getting a full Linux userland to behave inside an Android app took working around a dozen
platform restrictions (W^X on app storage, a seccomp filter that blocks `fork` and `rename`,
forbidden hard links, no CA bundle, symlink-less shared storage, and more). Each one, with its
symptom and its fix, is written up in [docs/SHELL-NOTES.md](docs/SHELL-NOTES.md).

## Building

```bash
py -3 tools/fetch-shell-runtime.py    # PRoot and the Debian images, into jniLibs/ and assets/
py -3 tools/fetch-ca-bundle.py        # the CA bundle, into assets/
./gradlew :app:assembleDebug
```

Release builds are unsigned unless you configure `TERMFOLD_KEYSTORE` and `TERMFOLD_STORE_PASSWORD` with alias `termfold`. The maintainer signs the unsigned APK separately using `tools/sign-release.ps1`, which checks the expected signing certificate. Keep the private key and recovery credentials outside the checkout.

Tests: `./gradlew :app:testDebugUnitTest`.

Other tools:
- `app/src/main/res/drawable/launcher_prompt.xml` defines the adaptive launcher mark. `tools/make-icons.py` builds the bitmap assets for notifications, documentation and video.
- `tools/build-compat-shim.py` rebuilds the compatibility library preloaded into the guest (needs `pip install ziglang`)
- `tools/editor/` is the code editor's source (`npm install && npm run build` writes `assets/editor/editor.js`)
- `tools/make-file-icons.py` bundles the file tree's icons from the `material-icon-theme` npm package
- `tools/launch/` contains the launch film renderer, Bash demo and original score
- `tools/translations.py` writes the translated strings from one table
- `app/src/main/assets/termfold-browser.js` is the agent side of the browser (command and MCP server); `termfold-browser-skill.md` is the guide installed for agents

## Coming from Ubuntu (before 2.2)

Earlier versions ran Ubuntu 24.04. Debian is lighter and faster, so from 2.2 the app ships Debian 13
and offers to move an existing install across when it starts (or from Settings, "Switch to Debian").
The move keeps your projects and files, agent sign-ins, shell history, Node.js and the agent CLIs
(they are plain glibc programs), then removes Ubuntu. The system packages belong to Ubuntu, so the
first shell after the move installs the developer tools again and lists the apt packages you had
(`~/.termfold/ubuntu-packages.txt`) so you can reinstall the ones you still want. Python virtual environments may need recreating. "Later"
keeps Ubuntu working for a day. A move cut off half way (the app was killed) finishes on the next start.

Curious how it works? [How TermFold runs Debian and AI coding agents on Android without root](https://bibarud.github.io/TermFold/how-it-works/) explains the five Android restrictions in the way and the fix for each.

## Limits

- **Architecture:** the Debian image must match the CPU (armhf, arm64 or x86_64); there is no emulation.
- **Not a VM.** It is the Android kernel with a translated filesystem. The guest cannot boot `systemd`, load kernel modules or use raw sockets. PRoot adds overhead to filesystem-heavy tasks. A denied hard link becomes an independent copy, so editing one name will not update the other.
- **Uninstalling (or clearing the app's data) deletes the Debian environment and your projects**,
  since they live in the app's storage. Push to git, or export projects to the device from Files,
  to keep a copy.

## Contributing

Issues and pull requests are welcome. If something does not work on your device, please include
the device model, Android version, and what the terminal or agent printed.

## License

TermFold is licensed under the [Apache License 2.0](LICENSE). The APK also contains third-party
components under their own licenses (PRoot, talloc, the Termux terminal libraries, the Debian base
image, the Outfit and JetBrains Mono fonts); see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
