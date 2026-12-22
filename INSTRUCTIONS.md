# LAN Render Offload - Instructions

Setup, build and usage steps for LAN Render Offload. For what the project is
and how it works, see [`README.md`](README.md). For the wire format, see
[`docs/PROTOCOL.md`](docs/PROTOCOL.md).

Ports: **25571/tcp** is the package server (only during A8 install).
**25570/tcp** is the render receiver (while playing). All machines must be on
the same LAN or Wi-Fi.

## Paths

| Goal | Go to |
| --- | --- |
| Laptop has no internet; A8 needs an offline Prism instance | [Part 1](#part-1---offline-setup-with-the-android-kit) |
| Laptop has internet; build the package on the laptop | [Part 2](#part-2---build-on-the-laptop) |
| Add the mod to an existing instance | [Part 3](#part-3---manual-mod-and-receiver-setup) |
| Play without the receiver | [Standalone mode](#standalone-mode) |
| Build from source | [Part 4](#part-4---build-from-source) |
| Flags, errors, firewall | [Part 5](#part-5---reference), [Part 6](#part-6---troubleshooting) |

---

## Part 1 - Offline setup with the Android kit

Use this when the **Windows 11 laptop has no internet**.

### 1. Get or build the APK (once, on a PC with internet)

The APK `lanrender-kit.apk` is debug-signed for sideloading. To build it you
need JDK 21, Android SDK platform 34, build-tools 34.0.0 and `zip`. Put
`prism-offline.exe`, `lanrender-0.2.0.jar` and `lanrender-receiver.exe` in
`release/`, then run:

```bash
ANDROID_SDK_ROOT=/path/to/android-sdk android-app/build-apk.sh
```

Output: `release/lanrender-kit.apk`. The first build creates
`android-app/debug.keystore` (not in git).

### 2. Phone (needs internet)

1. Install `lanrender-kit.apk` on an Android 8.0+ phone.
2. Start **LAN Render Kit** and tap **Create kit ZIP**.
3. Allow notifications if Android 13+ asks.
4. Pick a folder such as Downloads. The name is
   `lanrender-offline-kit.zip`. Tap Save.
5. Keep Wi-Fi on and the app open or in the background. The notification bar
   shows progress. The ZIP is about 1.04 GB.
6. Wait for **"Kit ZIP saved."**

The app downloads 4066 files: 3 Prism metadata files, 174 library artifacts,
the Mojang client mappings file, asset index `17`, 3890 asset objects and the
Linux x64 Java 21 runtime. Every file is checked with size and SHA-1 or
SHA-256. On failure or cancel the partial ZIP is deleted; tap **Create kit ZIP
again** to retry. The phone needs about 1 GB free for the ZIP plus about
150 MB temp space (minimum 512 MiB free in its temp area to start).

The ZIP contains:

```
lanrender-offline/
  START-HERE.bat
  README.txt
  run-receiver.bat
  lanrender-receiver.exe
  prism-offline.exe
  prism-pack.tar
```

### 3. Laptop (no internet)

1. Copy `lanrender-offline-kit.zip` from the phone with a USB cable or drive.
2. Unzip the whole ZIP and open the `lanrender-offline` folder.
3. Double-click `START-HERE.bat`. Allow private-network access if Windows
   Firewall asks. Keep the window open.
4. It runs `prism-offline.exe serve -dir "%~dp0." -token change-me` and prints
   a LAN URL (for example `http://192.168.1.50:25571`) and two A8 commands.

`START-HERE.bat` environment variables:

| Variable | Default | Effect |
| --- | --- | --- |
| `LANRENDER_TOKEN` | `change-me` | Receiver token written into the A8 config. |
| `LANRENDER_HOST` | auto-detected LAN IP | Laptop IP or name written into the A8 installer and config. |
| `LANRENDER_PRISM_PORT` | `25571` | Package server port. |

The token is the **render receiver token**. It does not lock the package HTTP
server. The package server has no password and is plain HTTP; use a trusted LAN
only and stop it after the install.

### 4. A8 install (no internet)

Close Prism Launcher. Open a terminal on the A8 and run the two commands shown
on the laptop, for example:

```bash
curl -fsSL http://192.168.1.50:25571/install-a8.sh -o install-a8.sh
bash install-a8.sh
```

The script needs `bash`, `tar`, and `curl` or `wget`. It:

1. Finds the Prism data folder (`$XDG_DATA_HOME/PrismLauncher`,
   `~/.local/share/PrismLauncher`, or the Flatpak data path), or uses
   `--prism-dir`. It refuses to overwrite an existing instance unless
   `--replace-instance` is given.
2. Downloads `prism-pack.tar` into `${XDG_CACHE_HOME:-~/.cache}/lanrender-prism`
   and resumes an interrupted download.
3. Unpacks the tar, checks `libraries`, `assets`, `instance` and `jre`, copies
   libraries and assets into Prism, and extracts Java 21 into
   `<Prism data>/lanrender-jre21`.
4. Builds the patched NeoForge client files locally with the bundled Java 21
   and the installed libraries: `MCP_DATA`, `MERGE_MAPPING`, `jarsplitter`,
   `AutoRenamingTool` and `binarypatcher`. It uses the shipped Mojang mappings
   file and `data/client.lzma`; it does not run `DOWNLOAD_MOJMAPS`. If all seven
   outputs exist, the step is skipped.
5. Creates `<Prism data>/instances/LanRender-1.21.1`, writes `instance.cfg`
   with the bundled Java path, and writes
   `minecraft/config/lanrender.json` with receiver host, port 25570, token,
   `failOpen: true` and default tuning values.
6. Removes the unpack folder and, unless `--keep-cache` is given, the tar.

Installer options:

| Option | Meaning |
| --- | --- |
| `--server URL` | Package server URL. Default from the laptop. |
| `--host HOST` | Receiver PC IPv4 address or name. Default from the laptop. |
| `--token TOKEN` | Receiver token. Default from the laptop. |
| `--prism-dir DIR` | Prism data folder. Default: auto-detect. |
| `--replace-instance` | Delete an existing `LanRender-1.21.1` instance first (deletes worlds and settings). |
| `--keep-cache` | Keep the downloaded tar. |
| `-h`, `--help` | Show help. |

Allow about 3 GB free on the A8 during install.

### 5. Receiver on the laptop (no internet)

Stop the package server with Ctrl+C, then double-click `run-receiver.bat` in
the kit folder. It runs:

```bat
lanrender-receiver.exe -listen :25570 -token change-me -cache-mb 2048
```

Allow private-network access if Windows Firewall asks. The token must match
the one used for the A8 install (both default to `change-me`). To change it,
set the same `LANRENDER_TOKEN` before `START-HERE.bat` and `run-receiver.bat`.
`run-receiver.bat` also reads `LANRENDER_PORT` (default `25570`) and
`LANRENDER_CACHE_MB` (default `2048`).

### 6. Play on the A8 (no internet)

1. Start Prism Launcher on the A8.
2. Select **LAN Render 1.21.1**.
3. Open Launch and click **Launch Offline**.
4. Open a single-player world.

When connected, `logs/latest.log` shows
`Connected to LAN render receiver at <laptop-ip>:25570`.

---

## Part 2 - Build on the laptop

Use this only when the **laptop has internet**. Put `prism-offline.exe`,
`run-prism-offline.bat` and `lanrender-0.2.0.jar` in one folder and double-click
`run-prism-offline.bat`. It runs `prism-offline.exe run`:

1. The first run downloads about 1.1 GB, checks every file, runs the official
   NeoForge installer headless, and packs `prism-pack\prism-pack.tar`
   (about 1.04 GB). The patched NeoForge client files are already inside, so
   the A8 skips the local processor step.
2. It serves the package on port 25571 and prints the two A8 commands. Close
   Prism on the A8 and run them, for example:

   ```bash
   curl -fsSL http://192.168.1.50:25571/install-a8.sh -o install-a8.sh
   bash install-a8.sh
   ```

3. Stop the package server with Ctrl+C after the install, start
   `run-receiver.bat`, then start Prism on the A8 and click **Launch Offline**.
4. Later runs reuse `prism-pack\prism-pack.tar`. Use `prism-offline build` to
   build without serving, or `prism-offline serve` to serve an existing
   package.

If the A8 cannot reach the laptop, run `prism-offline.exe serve -host
<laptop-ip>`, allow port 25571 on private networks, and check both machines
are on the same LAN.

---

## Part 3 - Manual mod and receiver setup

For an existing Minecraft 1.21.1 + NeoForge 21.1.268 instance.

### Receiver

Put `lanrender-receiver.exe` and `run-receiver.bat` in one folder and start
`run-receiver.bat`, or run:

```bat
lanrender-receiver.exe -listen :25570 -token change-me -cache-mb 2048
```

Use the same token on both sides. Allow private-network access if Windows
Firewall asks.

### Mod

1. Put `lanrender-0.2.0.jar` in the instance `mods` folder.
2. Start the game once. It creates `config/lanrender.json`. Close the game.
3. Set `receiverHost`, `receiverPort` and `token` to match the receiver PC.
4. Start the game and join a world. The log shows
   `Connected to LAN render receiver at <host>:<port>` when the link works.

Instead of editing the file, pass JVM properties:
`-Dlanrender.host=192.168.1.50 -Dlanrender.port=25570 -Dlanrender.token=change-me`.
`-Dlanrender.enabled=false` turns the mod off.

### Configuration (`config/lanrender.json`)

| Key | Default | Meaning |
| --- | --- | --- |
| `enabled` | `true` | Master switch. `false` skips offloading and connection attempts. |
| `receiverHost` | `127.0.0.1` | Receiver IP or hostname. |
| `receiverPort` | `25570` | Receiver TCP port. |
| `token` | `""` | Must match the receiver `-token`. |
| `failOpen` | `true` | Draw locally when the receiver is down or rejects a draw. |
| `connectTimeoutMs` | `300` | TCP connect timeout. |
| `requestTimeoutMs` | `3000` | Timeout for one draw result. |
| `autoReconnectMs` | `2000` | Wait before a reconnect after failure. |
| `compression` | `true` | zlib-compress request frames over 256 bytes. |
| `responseCompression` | `true` | Let the receiver compress responses. Set `false` on a fast LAN if sender CPU is the bottleneck. |
| `immediateMinVertices` | `4096` | Smaller immediate draws stay on the local GPU. |

Missing keys take their defaults. JVM properties `lanrender.host`,
`lanrender.port`, `lanrender.token` and `lanrender.enabled` override the file.

### Standalone mode

For local rendering with no connection attempts, set `"enabled": false` in
`config/lanrender.json` or add `-Dlanrender.enabled=false`. Minecraft then
renders normally. The mod still keeps CPU copies of static chunk meshes, which
uses extra memory.

With `"failOpen": true` and `enabled` true, the mod also falls back to local
drawing when the receiver is down. It retries every 2 seconds, and one attempt
can block the render thread for up to 300 ms. For standalone play without
retries, use `enabled=false`.

### Tuning

- Start with defaults. On a 1 Gbit/s wired LAN, try
  `"responseCompression": false` if the game is CPU-bound.
- Raise `immediateMinVertices` if entity/particle scenes stutter from round
  trips; lower it if large immediate batches cost too much GPU time.
- Keep `-cache-mb` at 2048 unless high render distances need more.
- Use a normal render distance. More visible chunks mean more receiver output
  each frame.

---

## Part 4 - Build from source

Tools: Go 1.22+ (no third-party modules), JDK 21, Gradle 9.2.1 for the mod,
Android SDK platform 34 + build-tools 34.0.0 + `zip` for the APK.

### Receiver

```bash
cd receiver
./build.sh        # go test ./..., then builds dist/lanrender-receiver and .exe
```

Windows: `cd receiver` then `build-windows.bat`. Tests: 12 Go tests.

### Mod

```bash
cd mod
gradle wrapper --gradle-version 9.2.1   # once
CI=true ./gradlew build --no-daemon
CI=true ./gradlew test --no-daemon
```

On a low-RAM machine `CI=true` skips decompilation. Output:
`mod/build/libs/lanrender-0.2.0.jar`. There are 8 JUnit tests: 5 unit tests
and 3 live socket tests against `receiver/dist/lanrender-receiver` (build the
receiver first or those 3 are skipped).

### Offline Prism package tool

```bash
cd prism-offline
./build.sh        # go test ./..., then builds dist/prism-offline and .exe
```

Windows: `cd prism-offline` then `build-windows.bat`. Tests: 6 Go tests.

### Android kit app

Put `prism-offline.exe`, `lanrender-0.2.0.jar` and `lanrender-receiver.exe`
in `release/`, then:

```bash
ANDROID_SDK_ROOT=/path/to/android-sdk android-app/build-apk.sh
```

Output: `release/lanrender-kit.apk`. The script uses `aapt2`, `javac --release
8 -parameters`, `d8 --min-api 26`, `zipalign` and `apksigner` with
`android-app/debug.keystore` (created on first build, ignored by git). Min SDK
26, target SDK 34, version 1.0.0.

### Desktop test of `KitBuilder`

With `org.json` (for example `org.json:json:20240303`):

```bash
javac --release 8 -cp json.jar -d /tmp/kitclasses \
  android-app/src/org/lanrender/offlinekit/KitBuilder.java \
  android-app/tools/KitBuilderCli.java
java -cp /tmp/kitclasses:json.jar org.lanrender.offlinekit.KitBuilderCli \
  out-kit.zip kitdir tmpdir
```

`kitdir` needs the seven `KitBuilder.KIT_FILES` files.

### Local release folder

`release/` is ignored by git. Copy deliverables there (`prism-offline.exe`,
`prism-offline`, `lanrender-receiver.exe`, `lanrender-0.2.0.jar`,
`lanrender-kit.apk`, `run-receiver.bat`, `run-prism-offline.bat`, `README.md`,
`INSTRUCTIONS.md`). Do not commit `prism-pack.tar` or the kit ZIP.

---

## Part 5 - Reference

### `prism-offline` commands

```text
prism-offline run   [-mod lanrender-0.2.0.jar] [-out prism-pack] [-port 25571] [-token change-me] [-host IP]
prism-offline build [-mod lanrender-0.2.0.jar] [-out prism-pack] [-jobs 16] [-keep]
prism-offline serve [-dir prism-pack] [-port 25571] [-token change-me] [-host IP]
prism-offline version
prism-offline help
```

| Flag | Default | Meaning |
| --- | --- | --- |
| `-mod` | `lanrender-0.2.0.jar` next to program or in `release\` | Mod jar. |
| `-out` | `prism-pack` | Output folder for `prism-pack.tar` (`build`, `run`). |
| `-dir` | `prism-pack` | Folder that holds `prism-pack.tar` (`serve`). For a kit, point at the unzipped kit folder. |
| `-jobs` | `16` | Parallel downloads. |
| `-keep` | false | Keep staging folders after build. |
| `-host` | auto LAN IP | Laptop IP or name written into A8 installer/config. |
| `-port` | `25571` | Package server port. |
| `-token` | `LANRENDER_TOKEN` or `change-me` | Receiver token written into A8 config. |

`serve` needs `<dir>/prism-pack.tar` of at least 100 MiB. It serves `/`
(plain-text status page), `/install-a8.sh` and `/prism-pack.tar` (HTTP Range
supported). No password, no TLS.

### Receiver flags

| Flag | Default | Meaning |
| --- | --- | --- |
| `-listen` | `:25570` | TCP address. Use `:25570` to accept LAN clients. |
| `-token` | empty | Shared secret. Empty disables auth; do not use on a shared LAN. |
| `-cache-mb` | `2048` | Mesh cache MB per connection (dropped on disconnect). |
| `-quiet` | false | Turn off 5-second statistics lines. |

### Windows Firewall (administrator PowerShell)

```powershell
New-NetFirewallRule -DisplayName "LAN Render Offload" -Direction Inbound -Protocol TCP -LocalPort 25571 -Action Allow -Profile Private
New-NetFirewallRule -DisplayName "LAN Render Receiver" -Direction Inbound -Protocol TCP -LocalPort 25570 -Action Allow -Profile Private
```

---

## Part 6 - Troubleshooting

- **Phone download fails:** check Wi-Fi and free space (1.2 GB+), then tap
  **Create kit ZIP again**. The partial ZIP is removed. Each file retries four
  times and resumes when Range is supported.
- **Phone service stops:** keep the app open or in the background and Wi-Fi on.
  Start again; the partial ZIP is removed.
- **A8 cannot find Prism:** start Prism once and sign in, or pass
  `--prism-dir /path/to/PrismLauncher`.
- **"Instance already exists":** use `--replace-instance` (deletes worlds and
  settings).
- **A8 cannot reach the laptop package server:** run `prism-offline.exe serve
  -host <laptop-ip>`, allow port 25571 on private networks, check same LAN.
  Guest Wi-Fi often blocks device-to-device traffic.
- **A8 fails building NeoForge files:** use a kit from app 1.0.0+ (it has
  `data/client.lzma` and the mappings file); rebuild the kit if missing.
- **Game does not offload:** check `logs/latest.log` for
  `Connected to LAN render receiver`; check receiver is running, token matches,
  port 25570 open, and `enabled` / `failOpen` in `config/lanrender.json`.
- **Token mismatch:** set the same `LANRENDER_TOKEN` before `START-HERE.bat`
  and `run-receiver.bat`, or pass the same `-token`; installer accepts
  `--token`.
- **Change receiver host after install:** edit
  `instances/LanRender-1.21.1/minecraft/config/lanrender.json` on the A8, or
  rerun the installer with `--host`.
- **Run without receiver:** set `"enabled": false` or add
  `-Dlanrender.enabled=false`.
- **No Firewall prompt:** create the rules above as administrator.

## Security notes

- Package server is plain HTTP with no password. Trusted LAN only; stop it
  after install.
- Receiver is plain TCP with a shared token and no TLS. Use a non-empty token.
- Phone app uses HTTPS only, verifies SHA-1/SHA-256, uploads nothing, and needs
  no account.
- APK is debug-signed for sideloading.
- `--replace-instance` deletes the existing instance folder.

## Tested

See the verification section of [`README.md`](README.md).
