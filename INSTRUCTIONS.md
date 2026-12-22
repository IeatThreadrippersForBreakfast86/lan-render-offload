# LAN Render Offload - Instructions

Setup, build and usage steps for LAN Render Offload. For what the project is
and how it works, see [`README.md`](README.md). For the wire format, see
[`docs/PROTOCOL.md`](docs/PROTOCOL.md).

Devices in this guide:

- **Lubuntu laptop (A8)** - AMD A8-6410 laptop running Lubuntu. It runs Prism
  Launcher, Minecraft 1.21.1 NeoForge and the LanRender mod. It receives the
  finished chunk mesh from the Windows 11 PC and draws it.
- **Windows 11 PC** - i7-12700K + RTX 3060, 64 GB DDR5. It runs the receiver
  (all render calculations) and serves the offline Prism package during setup.
- **Phone** - Android 8.0+ phone, used only to download the offline kit.

Ports: **25571/tcp** is the package server on the Windows 11 PC (only during
install on the Lubuntu laptop). **25570/tcp** is the render receiver on the
Windows 11 PC (while playing). All machines must be on the same LAN or Wi-Fi.

## Paths

| Goal | Go to |
| --- | --- |
| Windows 11 PC has internet; make the kit ZIP and run everything | [Quick start](#quick-start-on-windows-11-pc-with-internet) |
| Lubuntu laptop needs an offline Prism instance; Windows 11 PC has no internet | [Part 1](#part-1---offline-setup-with-the-android-kit) |
| Start from the kit ZIP on the Lubuntu laptop without the Windows 11 PC | [Part 1b](#part-1b---install-from-the-kit-zip-without-the-windows-pc) |
| Windows 11 PC has internet; build and serve the package there | [Part 2](#part-2---build-and-serve-on-the-windows-11-pc) |
| Add the mod to an existing instance on the Lubuntu laptop | [Part 3](#part-3---manual-mod-and-receiver-setup) |
| Play without the receiver | [Standalone mode](#standalone-mode) |
| Run the A8 with the custom local engine | [Custom local engine](#custom-local-engine) |
| Build from source | [Part 4](#part-4---build-from-source) |
| Flags, errors, firewall | [Part 5](#part-5---reference), [Part 6](#part-6---troubleshooting) |

---

## Quick start on Windows 11 PC (with internet)

Use this when the Windows 11 PC has internet. The PC makes the kit ZIP, serves
the Prism package, and runs the render receiver. The Lubuntu laptop (A8) needs
no internet.

1. Get the latest files in one folder on the Windows 11 PC: the repository, or
   `release/` with `prism-offline.exe`, `lanrender-receiver.exe` and
   `lanrender-0.2.0.jar`. The latest mod jar is `release/lanrender-0.2.0.jar`.
2. Double-click `MAKE-KIT-ZIP.bat` in the repository root or in the release
   folder. It runs `prism-offline.exe build` and downloads about 1.2 GB the
   first time. It writes `lanrender-offline-kit.zip` next to the script. The
   ZIP contains `prism-pack.tar` with the latest LanRender jar, the Prism
   profile files, `install-local.sh`, `lanrender-0.2.0.jar`,
   `START-HERE.bat`, `run-receiver.bat`, `prism-offline.exe` and
   `lanrender-receiver.exe`. If PowerShell cannot make the ZIP, the script
   tries the built-in Windows `tar.exe`.
3. Unzip `lanrender-offline-kit.zip` on the Windows 11 PC. Open the
   `lanrender-offline` folder and double-click `START-HERE.bat`. Allow private
   network access if Windows Firewall asks. Keep this window open.
4. On the Lubuntu laptop, close Prism Launcher and run the install line shown
   in the `START-HERE.bat` window, for example:
   `curl -fsSL http://192.168.1.50:25571/install-a8.sh -o install-a8.sh && bash install-a8.sh`
   This installs and pairs the instance. For an existing instance, use the
   `--pair-only` line instead. No download or reinstall occurs with
   `--pair-only`.
5. To install without the Windows PC, copy the unzipped `lanrender-offline`
   folder to the Lubuntu laptop and run `bash install-local.sh`. Add
   `--host 192.168.1.50 --token change-me` to install in offload mode. Add
   `--replace-instance` to replace an existing instance.
6. Start Prism Launcher on the Lubuntu laptop, select **LAN Render 1.21.1**,
   open Launch and click **Launch Offline**, then open a single-player world.
   Check `logs/latest.log` for
   `Connected to LAN render receiver at <windows-pc-ip>:25570`.
7. In Minecraft, open **Mods**, select **LAN Render Offload**, and click
   **Config** to change the mod settings in the game. Click **Save** to apply.
8. For later sessions, double-click `START-HERE.bat` on the Windows 11 PC and
   start the instance on the Lubuntu laptop. If the PC address changed, run the
   `--pair-only` line again.

---

## Part 1 - Offline setup with the Android kit

Use this when the **Lubuntu laptop has no internet** and the **Windows 11 PC
has no internet** to download the game files. The phone downloads all files.
The Windows 11 PC serves the package to the Lubuntu laptop over the LAN. Prism
and the instance are installed on the Lubuntu laptop.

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
   shows progress. The ZIP is about 1.05 GB.
6. Wait for **"Kit ZIP saved."**

The app downloads 4066 files: 3 Prism metadata files, 174 library artifacts,
the Mojang client mappings file, asset index `17`, 3890 asset objects and
the Linux x64 Java 21 runtime. The LanRender mod jar (with the custom engine)
comes from the APK assets. Every file is checked with size and SHA-1 or
SHA-256. On failure or cancel the partial ZIP is deleted; tap **Create kit ZIP
again** to retry. The phone needs about 1 GB free for the ZIP plus about
150 MB temp space (minimum 400 MiB free in its temp area to start).

The ZIP contains the Windows kit files, the Prism package and the local
profile installer for the Lubuntu laptop:

```
lanrender-offline/
  START-HERE.bat
  README.txt
  run-receiver.bat
  install-local.sh
  lanrender-0.2.0.jar
  lanrender-receiver.exe
  prism-offline.exe
  prism-pack.tar
```

### 3. Windows 11 PC (no internet)

1. Copy `lanrender-offline-kit.zip` from the phone with a USB cable or drive.
2. Unzip the whole ZIP on the Windows 11 PC and open the `lanrender-offline`
   folder.
3. Double-click `START-HERE.bat`. Allow private-network access if Windows
   Firewall asks. One window starts both the render receiver (port 25570) and
   the package server (port 25571) with the same token. Keep it open.
4. The window shows the Windows address and the pairing command for the
   Lubuntu laptop (for example `http://192.168.1.50:25571`).

`START-HERE.bat` environment variables:

| Variable | Default | Effect |
| --- | --- | --- |
| `LANRENDER_TOKEN` | `change-me` | Token for the render receiver and the pairing command. |
| `LANRENDER_HOST` | auto-detected LAN IP | Windows 11 PC IP or name written into the installer and config on the Lubuntu laptop. |
| `LANRENDER_PORT` | `25570` | Render receiver port. |
| `LANRENDER_PRISM_PORT` | `25571` | Package server port. |

The token is the **render receiver token**. It does not lock the package HTTP
server. The package server has no password and is plain HTTP; use a trusted LAN
only and stop the window after you finish playing. If port 25570 is already in
use, stop the old receiver or old `START-HERE.bat` window first.

### 4. Lubuntu laptop install and pairing (no internet)

Close Prism Launcher on the Lubuntu laptop. Open a terminal on the Lubuntu
laptop and run the install line shown on the Windows 11 PC, for example:

```bash
curl -fsSL http://192.168.1.50:25571/install-a8.sh -o install-a8.sh && bash install-a8.sh
```

The Windows 11 PC writes its host address, receiver port and token into the
served script. The new instance is paired automatically. No token or IP needs
to be typed.

The script needs `bash`, `awk`, `tar`, and `curl` or `wget` on the Lubuntu
laptop. It:

1. Finds the Prism data folder (`$XDG_DATA_HOME/PrismLauncher`,
   `~/.local/share/PrismLauncher`, or the Flatpak data path), or uses
   `--prism-dir`. It refuses to overwrite an existing instance unless
   `--replace-instance` is given.
2. Downloads `prism-pack.tar` from the Windows 11 PC into
   `${XDG_CACHE_HOME:-~/.cache}/lanrender-prism` and resumes an interrupted
   download.
3. Unpacks the tar, checks `libraries`, `assets`, `instance` and `jre`, copies
   libraries and assets into Prism, and extracts Java 21 into
   `<Prism data>/lanrender-jre21`.
4. Builds the patched NeoForge client files locally with the bundled Java 21
   and the installed libraries: `MCP_DATA`, `MERGE_MAPPING`, `jarsplitter`,
   `AutoRenamingTool` and `binarypatcher`. It uses the shipped Mojang mappings
   file and `data/client.lzma`; it does not run `DOWNLOAD_MOJMAPS`. If all seven
   outputs exist, the step is skipped.
5. Creates `<Prism data>/instances/LanRender-1.21.1` on the Lubuntu laptop,
   writes `instance.cfg` with the bundled Java path and tuned G1GC `JvmArgs`,
   and writes `minecraft/config/lanrender.json` with the Windows 11 PC as
   receiver host, receiver port (default 25570), token, `failOpen: true` and
   the custom engine keys.
6. Removes the unpack folder and, unless `--keep-cache` is given, the tar.

Installer options:

| Option | Meaning |
| --- | --- |
| `--server URL` | Package server URL on the Windows 11 PC. Default from the Windows 11 PC. |
| `--host HOST` | Windows 11 PC IPv4 address or name (the receiver). Default from the Windows 11 PC. |
| `--token TOKEN` | Receiver token. Default from the Windows 11 PC. |
| `--prism-dir DIR` | Prism data folder on the Lubuntu laptop. Default: auto-detect. |
| `--pair-only` | Pair an existing `LanRender-1.21.1` instance. Updates only `enabled`, `receiverHost`, `receiverPort` and `token` in a valid `lanrender.json`. A missing or unreadable config is replaced with defaults. No download and no reinstall. |
| `--replace-instance` | Delete an existing `LanRender-1.21.1` instance first (deletes worlds and settings). |
| `--keep-cache` | Keep the downloaded tar. |
| `--local-engine` | Run the custom local engine: set `enabled: false` in the config. No receiver is needed. |
| `-h`, `--help` | Show help. |

Allow about 3 GB free on the Lubuntu laptop during install.

#### Pair an existing instance without a reinstall

To connect an existing `LanRender-1.21.1` instance to the Windows 11 PC, keep
`START-HERE.bat` open on the Windows 11 PC and run its second one-line command
on the Lubuntu laptop:

```bash
curl -fsSL http://192.168.1.50:25571/install-a8.sh -o install-a8.sh && bash install-a8.sh --pair-only
```

This is the fast path when the instance already exists, for example after a
local-engine install or after the Windows 11 PC address changed. It downloads
no package and keeps worlds and settings. Add
`--prism-dir /path/to/PrismLauncher` if Prism is in a non-standard folder. For
a valid flat JSON config, it replaces only `enabled` (set to `true`),
`receiverHost`, `receiverPort` and `token`. If `lanrender.json` is missing or
empty, it writes a fresh default config with the pairing values. If the file
cannot be parsed (for example nested objects, arrays, broken JSON or trailing
content), it warns and writes a fresh config, so other keys return to defaults.
Worlds are not touched.

#### Custom local engine

Use `bash install-a8.sh --local-engine` for local play without the Windows 11
PC. The installer writes `"enabled": false`, `"localOptimizations": true`,
`"localTerrainBatching": true`, `"backgroundThrottle": true`,
`"adaptiveUploadBudget": true` and `"uploadBudgetKiB": 2048`, and writes tuned
G1GC `JvmArgs` to `instance.cfg`. It does not install Sodium or support mods,
lower video settings or force a heap size.

LanRender itself draws supported terrain with the default arena engine:
16-byte compact vertices, 8 x 4 x 8 section regions, one growable arena per
region and layer, one shared quad index buffer and one multi-draw call per
visible region. The `"terrainEngine": "classic"` config value selects the
simplified 20-byte page engine instead. Adaptive upload pacing limits new
compact bytes per frame. A chunk that waits draws with the stock VBO for that
frame. Background throttle pauses world drawing while the window is unfocused.
`logs/latest.log` shows `LanRender custom engine ready` and then
`Arena terrain engine active: 16-byte vertices, growable region arenas, one multi-draw per region`
for the default engine, or
`Local terrain renderer active: 20-byte vertices, region multi-draw` for the
classic fallback.

LAN offload mode (`install-a8.sh` without `--local-engine`) writes
`"enabled": true`; local terrain rendering turns off because offload uses the
same hook, but upload pacing and background throttle still run. No jars are
added or removed to switch modes. See
[`docs/PERFORMANCE_ENGINE.md`](docs/PERFORMANCE_ENGINE.md). No frame rate or
frame-drop result is guaranteed on the A8-6410.

### 5. Render receiver on the Windows 11 PC (no internet)

`START-HERE.bat` already runs the render receiver with the same token as the
pairing command. There is no second program to start and no token to copy.
Leave its window open while you play.

If you need to start only the receiver later, double-click `run-receiver.bat` in
the kit folder. It runs:

```bat
lanrender-receiver.exe -listen :25570 -token change-me -cache-mb 2048
```

Allow private-network access if Windows Firewall asks. The token must match
the one used for pairing (both default to `change-me`). To change it, set
`LANRENDER_TOKEN` before `START-HERE.bat` (or `run-receiver.bat`).
`run-receiver.bat` also reads `LANRENDER_PORT` (default `25570`) and
`LANRENDER_CACHE_MB` (default `2048`).

The receiver does all render calculations. The Lubuntu laptop receives the
finished chunk mesh from it and draws it.

### 6. Play on the Lubuntu laptop (no internet)

1. Start Prism Launcher on the Lubuntu laptop.
2. Select **LAN Render 1.21.1**.
3. Open Launch and click **Launch Offline**.
4. Open a single-player world.

Keep the `START-HERE.bat` window open on the Windows 11 PC. When connected,
`logs/latest.log` on the Lubuntu laptop shows
`Connected to LAN render receiver at <windows-pc-ip>:25570`.

---

## Part 1b - Install from the kit ZIP without the Windows PC

Use this to test the offline instance on the Lubuntu laptop when the Windows 11
PC is not available. The kit ZIP already has everything Prism needs. The local
installer script does the same steps as the installer from Part 1, but reads
`prism-pack.tar` from disk instead of downloading it.

1. Copy `lanrender-offline-kit.zip` to the Lubuntu laptop (USB cable or drive).
   The kit ZIP now already contains `install-local.sh` and the latest
   `lanrender-0.2.0.jar`.
2. Unzip `lanrender-offline-kit.zip` on the Lubuntu laptop and open the
   `lanrender-offline` folder.
3. Close Prism Launcher. Open a terminal in that folder and run:

   ```bash
   bash install-local.sh
   ```

   Run the script as your normal user, not with `sudo`. If Prism is in a
   non-standard folder, add `--prism-dir /path/to/PrismLauncher`. For the
   Flatpak version, use
   `--prism-dir "$HOME/.var/app/org.prismlauncher.PrismLauncher/data/PrismLauncher"`.
   If the instance already exists, add `--replace-instance`.
4. The script copies the libraries and assets into Prism, extracts the bundled
   Java 21, builds the patched NeoForge client files with the five offline
   processors, and creates the **LAN Render 1.21.1** instance. `install-local.sh`
   uses local mode by default: it sets `"enabled": false`, the custom engine
   keys and tuned G1GC `JvmArgs`. The game renders locally with the custom
   engine and makes no receiver connection attempts.
5. Start Prism Launcher, select **LAN Render 1.21.1**, open Launch, click
   **Launch Offline**, and open a single-player world. The custom engine draws
   the terrain. `logs/latest.log` shows `LanRender custom engine ready` and
   `Arena terrain engine active: 16-byte vertices, growable region arenas, one multi-draw per region`
   (or the classic `Local terrain renderer active: 20-byte vertices, region
   multi-draw` line after setting `"terrainEngine": "classic"`). No receiver
   is contacted.

No internet and no Windows 11 PC are needed for this test. The only mod jar is
LanRender 0.2.0 with the custom engine. Video settings stay at their normal
values and no fixed heap size is forced.

`install-local.sh --host <windows-pc-ip>` uses LAN offload mode instead. It
writes `"enabled": true` with the receiver host and token; no extra mods are
needed.

To replace the mod jar on the Lubuntu laptop, close Prism and replace
`instances/LanRender-1.21.1/minecraft/mods/lanrender-0.2.0.jar` with the new
`release/lanrender-0.2.0.jar` (Flatpak path:
`~/.var/app/org.prismlauncher.PrismLauncher/data/PrismLauncher/instances/LanRender-1.21.1/minecraft/mods/`).
The file name is unchanged, so delete or overwrite the old jar. Keep the config
file; new keys get their defaults on launch. The custom engine is inside that
jar; no extra jars are needed.

To pair this instance with the Windows 11 PC later, double-click
`START-HERE.bat` on the Windows 11 PC and run its `--pair-only` one-line
command on the Lubuntu laptop. That keeps the instance's worlds and settings.
You can also edit `enabled` and `receiverHost` in
`instances/LanRender-1.21.1/minecraft/config/lanrender.json`, or rerun
`install-local.sh --replace-instance --host <windows-pc-ip>`, or use
**Mods** > **LAN Render Offload** > **Config** in the game.

---

## Part 2 - Build and serve on the Windows 11 PC

Use this when the **Windows 11 PC has internet**. The Lubuntu laptop needs no
internet. To make a fresh kit ZIP with the latest mod, profile installer and
kit files, run `MAKE-KIT-ZIP.bat` (see [Quick start](#quick-start-on-windows-11-pc-with-internet)).
Or put `prism-offline.exe`, `run-prism-offline.bat` and `lanrender-0.2.0.jar`
in one folder on the Windows 11 PC and double-click `run-prism-offline.bat`.
It runs `prism-offline.exe run`:

1. The first run downloads about 1.1 GB, checks every file, runs the official
   NeoForge installer headless, and packs `prism-pack\prism-pack.tar` (4081
   files, about 1043 MiB). The LanRender jar inside has the custom local
   engine. The patched NeoForge client files are already inside, so the
   installer on the Lubuntu laptop skips the local processor step.
2. If `lanrender-receiver.exe` is in the same folder, it also starts the
   render receiver with the same token, so one window is enough. It serves the
   package on port 25571 and prints the one-line install command and the
   one-line `--pair-only` command. Close Prism on the Lubuntu laptop and run the
   install line there, for example:

   ```bash
   curl -fsSL http://192.168.1.50:25571/install-a8.sh -o install-a8.sh && bash install-a8.sh
   ```

   The instance is paired automatically. To pair an existing instance without
   a download or reinstall, add `--pair-only` to the second command.
3. Keep the window open while you play. Then start Prism on the Lubuntu laptop
   and click **Launch Offline**. If no receiver was next to `prism-offline.exe`,
   start `run-receiver.bat` on the Windows 11 PC and keep its window open.
4. Later runs reuse `prism-pack\prism-pack.tar`. Use `prism-offline build` to
   build without serving, or `prism-offline serve -receiver lanrender-receiver.exe`
   to serve an existing package with the receiver in the same window. For local
   play with the custom engine, run the install command with `--local-engine`.

If the Lubuntu laptop cannot reach the Windows 11 PC, run
`prism-offline.exe serve -host <windows-pc-ip>` on the Windows 11 PC, allow
port 25571 on private networks, and check both machines are on the same LAN.

---

## Part 3 - Manual mod and receiver setup

For an existing Minecraft 1.21.1 + NeoForge 21.1.268 instance on the Lubuntu
laptop.

### Receiver (Windows 11 PC)

Put `lanrender-receiver.exe` and `run-receiver.bat` in one folder on the
Windows 11 PC and start `run-receiver.bat`, or run:

```bat
lanrender-receiver.exe -listen :25570 -token change-me -cache-mb 2048
```

Use the same token on both sides. Allow private-network access if Windows
Firewall asks.

### Mod (Lubuntu laptop)

1. If the instance already has `lanrender-0.2.0.jar`, close Prism and replace
   it with the new jar. The file name is the same, so delete or overwrite the
   old file in `instances/LanRender-1.21.1/minecraft/mods/` (Flatpak:
   `~/.var/app/org.prismlauncher.PrismLauncher/data/PrismLauncher/instances/LanRender-1.21.1/minecraft/mods/`).
   For a new instance, put `lanrender-0.2.0.jar` in the instance `mods` folder.
2. Start the game once. It creates `config/lanrender.json`. Close the game.
3. Set `receiverHost` to the Windows 11 PC IP or name, `receiverPort` to 25570
   and `token` to match the receiver PC.
4. Start the game and join a world. The log shows
   `Connected to LAN render receiver at <host>:<port>` when the link works.

Instead of editing the file, pass JVM properties:
`-Dlanrender.host=192.168.1.50 -Dlanrender.port=25570 -Dlanrender.token=change-me`
where `192.168.1.50` is the Windows 11 PC.
`-Dlanrender.enabled=false` turns the mod off.

You can also open **Mods**, select **LAN Render Offload**, click **Config**,
edit the fields, and click **Save**.

### Custom local engine (manual setup)

For local play without a receiver, keep only `lanrender-0.2.0.jar` in
`instances/LanRender-1.21.1/minecraft/mods/` and set `"enabled": false` in
`config/lanrender.json`, then restart. No extra mods are needed. The custom
engine also uses `"localOptimizations": true`, `"localTerrainBatching": true`,
`"backgroundThrottle": true`, `"adaptiveUploadBudget": true`,
`"uploadBudgetKiB": 2048` and `"abTiming": false` (the defaults).

If another install adds Sodium or Embeddium, LanRender detects it through
NeoForge `ModList` and turns off its offload and local terrain hooks so the
external renderer draws terrain. The offline package does not include Sodium
or Embeddium.

### Configuration (`config/lanrender.json`)

| Key | Default | Meaning |
| --- | --- | --- |
| `enabled` | `true` | Master switch. `false` skips offloading and connection attempts. |
| `receiverHost` | `127.0.0.1` | Receiver IP or hostname (the Windows 11 PC). |
| `receiverPort` | `25570` | Receiver TCP port. |
| `token` | `""` | Must match the receiver `-token` on the Windows 11 PC. |
| `failOpen` | `true` | Draw locally when the receiver is down or rejects a draw. |
| `connectTimeoutMs` | `300` | TCP connect timeout. |
| `requestTimeoutMs` | `3000` | Timeout for one draw result. |
| `autoReconnectMs` | `2000` | Wait before a reconnect after failure. |
| `compression` | `true` | zlib-compress request frames over 256 bytes. |
| `responseCompression` | `true` | Let the receiver compress responses. Set `false` on a fast LAN if sender CPU is the bottleneck. |
| `immediateMinVertices` | `4096` | Smaller immediate draws stay on the local GPU. |
| `localOptimizations` | `true` | Master switch for the local fast path when `enabled` is false. |
| `localTerrainBatching` | `true` | Compact region-batched terrain renderer for `solid`, `cutout` and `cutout_mipped` layers. Needs `localOptimizations=true`. |
| `terrainEngine` | `"arena"` | Local terrain engine: `"arena"` for the 16-byte growable arena engine, or `"classic"` for the simplified 20-byte page engine. Other values use `"arena"`. |
| `backgroundThrottle` | `true` | Pause world drawing while the game window has no focus. |
| `adaptiveUploadBudget` | `true` | Shrink the compact terrain upload budget when frame time rises. |
| `uploadBudgetKiB` | `2048` | Fast-frame compact terrain upload budget per frame (64 to 65536 KiB). |
| `abTiming` | `false` | Alternate 10 s of custom terrain and 10 s of stock terrain, then log frame times. Local mode only. |

Missing keys take their defaults. In Minecraft, open **Mods**, select
**LAN Render Offload**, and click **Config** to edit these values in the game.
Click **Save** to write `config/lanrender.json` and apply the values. Cancel
closes the screen without saving. JVM properties `lanrender.host`,
`lanrender.port`, `lanrender.token` and `lanrender.enabled` override the file.
Set `localOptimizations` or `localTerrainBatching` to `false` and restart to
return to pure stock local rendering. When Sodium or Embeddium is installed,
LanRender turns off offload and its own local terrain path regardless of these
keys.

### Standalone mode

For local rendering with no connection attempts, set `"enabled": false` in
`config/lanrender.json` or add `-Dlanrender.enabled=false`. With the default
`localOptimizations=true`, `localTerrainBatching=true` and
`terrainEngine="arena"`, supported terrain layers use the new arena engine:
16-byte compact vertices, 8 x 4 x 8 section regions, one growable arena per
region and layer, one shared quad index buffer and one multi-draw call per
visible region. Adaptive upload pacing limits new compact bytes per frame; a
chunk that waits keeps its stock VBO draw until the next frame has room.
Background throttle pauses world drawing while the window has no focus.
Translucent and other layers use the stock Minecraft path. New chunk meshes
are packed directly at upload and the compact array is dropped after GPU
upload, so local mode keeps no 32-byte CPU snapshot for each chunk. Vanilla
chunk generation still runs normally.

Set `"terrainEngine": "classic"` and restart to use the simplified 20-byte
page engine. To return to pure stock local rendering, set `localOptimizations`
or `localTerrainBatching` to `false` and restart. A failed arena shader logs
`Arena terrain engine failed` and replays stock draws for that layer, then
turns the arena engine off for the session; set `terrainEngine` to `classic`
and restart to use the old path. The log shows `LanRender custom engine ready`
and `Arena terrain engine active: 16-byte vertices, growable region arenas, one multi-draw per region`,
plus `Local terrain renderer active: 20-byte vertices, region multi-draw` when
the classic engine is selected. If Sodium or Embeddium is installed, LanRender
turns off its own terrain path and the external renderer draws terrain.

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
- On the Lubuntu laptop with `enabled=false`, the local setup uses the custom
  engine inside LanRender. Keep `localOptimizations`, `localTerrainBatching`,
  `backgroundThrottle` and `adaptiveUploadBudget` true. If terrain looks wrong,
  set `localTerrainBatching` false (or `localOptimizations` false), restart
  and compare with stock rendering. No extra mods are needed.
- The local fast path packs each new chunk mesh once at upload and drops the
  temporary compact copy after GPU upload. It does not skip or disable chunk
  generation.
- To compare both terrain paths, set `"abTiming": true` in
  `config/lanrender.json` and restart. The game alternates 10 s of the custom
  engine and 10 s of stock terrain, logs `A/B timing ...` lines and a cumulative
  `A/B summary ...` line in `logs/latest.log`, and resets the counters when you
  join a world. Gaps of 1 second or more are ignored. Set it back to `false`
  and restart to stop. It needs local terrain mode.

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
`mod/build/libs/lanrender-0.2.0.jar`. There are 30 JUnit tests: 6 classic
`TerrainVertexCodecTest` tests, 5 `ArenaAllocatorTest` tests, 8 new arena
codec and region tests (`ArenaVertexCodecTest`), 5 protocol unit tests, 3
live socket tests against `receiver/dist/lanrender-receiver` (build the
receiver first or those 3 are skipped), and 3 config read/save tests.

### Offline Prism package tool

```bash
cd prism-offline
./build.sh        # go test ./..., then builds dist/prism-offline and .exe
```

Windows: `cd prism-offline` then `build-windows.bat`. Tests: 11 Go tests.

### Android kit app

Put `prism-offline.exe`, `lanrender-0.2.0.jar` and `lanrender-receiver.exe`
in `release/`, then:

```bash
ANDROID_SDK_ROOT=/path/to/android-sdk android-app/build-apk.sh
```

Output: `release/lanrender-kit.apk`. The script uses `aapt2`, `javac --release
8 -parameters`, `d8 --min-api 26`, `zipalign` and `apksigner` with
`android-app/debug.keystore` (created on first build, ignored by git). Min SDK
26, target SDK 34, version 1.4.0 (versionCode 5). The app downloads only the
game files, Java, mappings and APK kit files. It does not download extra
performance mods; the custom engine is inside `lanrender-0.2.0.jar`.

### Desktop test of `KitBuilder`

With `org.json` (for example `org.json:json:20240303`):

```bash
javac --release 8 -cp json.jar -d /tmp/kitclasses \
  android-app/src/org/lanrender/offlinekit/KitBuilder.java \
  android-app/tools/KitBuilderCli.java
java -cp /tmp/kitclasses:json.jar org.lanrender.offlinekit.KitBuilderCli \
  out-kit.zip kitdir tmpdir
```

`kitdir` needs the eight `KitBuilder.KIT_FILES` files. On success the tar inside
the ZIP has 4073 entries and no `performance-mods` folder; the output ZIP is
about 1.04 GB.

### Local release folder

`release/` is ignored by git. Copy deliverables there (`prism-offline.exe`,
`prism-offline`, `lanrender-receiver.exe`, `lanrender-0.2.0.jar`,
`lanrender-kit.apk`, `MAKE-KIT-ZIP.bat`, `run-receiver.bat`,
`run-prism-offline.bat`, `README.md`, `INSTRUCTIONS.md`,
`docs/PERFORMANCE_ENGINE.md`, `docs/LOCAL_OPTIMIZATION.md`,
`docs/RENDER_ENGINE_REWRITE.md`). Do not commit `prism-pack.tar` or the kit ZIP.

---

## Part 5 - Reference

### `prism-offline` commands

```text
prism-offline run   [-mod lanrender-0.2.0.jar] [-out prism-pack] [-port 25571] [-token change-me] [-host IP] [-receiver EXE] [-receiver-port 25570]
prism-offline build [-mod lanrender-0.2.0.jar] [-out prism-pack] [-jobs 16] [-keep]
prism-offline serve [-dir prism-pack] [-port 25571] [-token change-me] [-host IP] [-receiver EXE] [-receiver-port 25570]
prism-offline version
prism-offline help
```

| Flag | Default | Meaning |
| --- | --- | --- |
| `-mod` | `lanrender-0.2.0.jar` next to program or in `release\` | Mod jar. |
| `-out` | `prism-pack` | Output folder for `prism-pack.tar` (`build`, `run`). |
| `-dir` | `prism-pack` | Folder that holds `prism-pack.tar` (`serve`). For a kit, point at the unzipped kit folder on the Windows 11 PC. |
| `-jobs` | `16` | Parallel downloads. |
| `-keep` | false | Keep staging folders after build. |
| `-host` | auto LAN IP | Windows 11 PC IP or name written into the installer and config on the Lubuntu laptop. |
| `-port` | `25571` | Package server port on the Windows 11 PC. |
| `-token` | `LANRENDER_TOKEN` or `change-me` | Token written into the pairing script and passed to `-receiver`. |
| `-receiver` | none | Path to `lanrender-receiver.exe`. When set, `serve` or `run` starts it with the same token and stops it on exit. |
| `-receiver-port` | `25570` | Port for the started render receiver. Must differ from `-port`. |

`serve` needs `<dir>/prism-pack.tar` of at least 100 MiB. It serves `/`
(plain-text status page), `/install-a8.sh` and `/prism-pack.tar` (HTTP Range
supported). No password, no TLS. Run it on the Windows 11 PC. With `-receiver`,
it starts the receiver first, fails clearly if the receiver port is in use, and
keeps both processes in one console window. Press Ctrl+C to stop both.

### Receiver flags

| Flag | Default | Meaning |
| --- | --- | --- |
| `-listen` | `:25570` | TCP address. Use `:25570` to accept LAN clients. |
| `-token` | empty | Shared secret. Empty disables auth; do not use on a shared LAN. |
| `-cache-mb` | `2048` | Mesh cache MB per connection (dropped on disconnect). |
| `-quiet` | false | Turn off 5-second statistics lines. |

### Windows 11 PC firewall (administrator PowerShell)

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
- **Lubuntu laptop cannot find Prism:** start Prism once on the Lubuntu laptop
  and sign in, or pass `--prism-dir /path/to/PrismLauncher`.
- **"Instance already exists":** to keep the instance and only pair it with the
  Windows 11 PC, run the `--pair-only` one-line command from the server window.
  Use `--replace-instance` only when you want a fresh install (deletes worlds
  and settings).
- **Lubuntu laptop cannot reach the Windows 11 PC package server:** on the
  Windows 11 PC run `prism-offline.exe serve -host <windows-pc-ip>`, allow
  port 25571 on private networks, check same LAN. Guest Wi-Fi often blocks
  device-to-device traffic.
- **Lubuntu laptop fails building NeoForge files:** use a kit from app 1.0.0+
  (it has `data/client.lzma` and the mappings file); rebuild the kit if
  missing.
- **Game does not offload:** on the Lubuntu laptop check `logs/latest.log` for
  `Connected to LAN render receiver`; check the receiver on the Windows 11 PC
  is running, token matches, port 25570 open, and `enabled` / `failOpen` in
  `config/lanrender.json`.
- **Token mismatch:** when `START-HERE.bat` starts both programs, the token always
  matches. If you start `run-receiver.bat` separately, set the same
  `LANRENDER_TOKEN` for both. Then run the `--pair-only` command again on the
  Lubuntu laptop.
- **Change receiver host or re-pair after a Windows IP change:** run the
  `--pair-only` one-line command from the new `START-HERE.bat` window. It keeps
  worlds and settings. You can also use **Mods** > **LAN Render Offload** >
  **Config** in the game.
- **Receiver port already in use:** stop the old receiver window (or the old
  `START-HERE.bat` window), then start `START-HERE.bat` again. The package server
  stops with a clear error and does not leave a half-started window behind.
- **Run without receiver:** set `"enabled": false` or add
  `-Dlanrender.enabled=false`. For the custom local engine, install with
  `install-local.sh` or `install-a8.sh --local-engine`; check that
  `minecraft/mods/` has only `lanrender-0.2.0.jar`.
- **Sodium notice in the log:** `Sodium/Embeddium detected: the external
  renderer draws terrain; LanRender offload and local terrain hooks are off.`
  means another mod installed Sodium or Embeddium. LanRender then lets that
  mod draw terrain. The offline package does not include Sodium.
- **LAN offload does nothing with Sodium installed:** Sodium overwrites
  `renderSectionLayer`, so LanRender disables its hooks. Remove Sodium and
  Embeddium from `minecraft/mods/` and keep `lanrender-0.2.0.jar`.
- **Local terrain looks wrong or missing:** check `logs/latest.log` for
  `LanRender custom engine ready`, `Arena terrain engine active: 16-byte
  vertices, growable region arenas, one multi-draw per region`, `Arena terrain
  engine failed`, `Local terrain renderer active: 20-byte vertices, region
  multi-draw` or `Local terrain optimiser failed`. First set
  `"terrainEngine": "classic"` in `config/lanrender.json` and restart to test
  the old page engine. To compare with stock rendering, set
  `"localTerrainBatching": false` (or `"localOptimizations": false`), restart,
  and compare with stock rendering.
- **Replace the mod jar:** close Prism, replace
  `instances/LanRender-1.21.1/minecraft/mods/lanrender-0.2.0.jar` with the new
  `release/lanrender-0.2.0.jar`, then start Prism again. New config keys get
  their defaults on launch. You can also use **Mods** > **LAN Render Offload**
  > **Config** to change settings in the game.
- **Change config in the game:** open **Mods**, select **LAN Render Offload**,
  click **Config**, edit the fields, and click **Save**. The mod writes
  `config/lanrender.json` and applies the values without a restart.
- **Compare custom engine and stock terrain:** set `"abTiming": true` in
  `config/lanrender.json`, restart, play a normal scene for several cycles, and
  read the `A/B timing ...` and `A/B summary ...` lines in `logs/latest.log`.
  It needs local terrain mode. Set it back to `false` and restart to stop.
- **Performance is not better on the A8:** no FPS is guaranteed. Check that
  `minecraft/mods/` has `lanrender-0.2.0.jar`, the config has
  `localOptimizations: true` and `localTerrainBatching: true`, Prism uses the
  bundled Java 21, video settings are normal, and `instance.cfg` has the G1GC
  `JvmArgs`. Check the log for mixin or mod load errors. See
  [`docs/PERFORMANCE_ENGINE.md`](docs/PERFORMANCE_ENGINE.md) for limits.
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
