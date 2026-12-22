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
