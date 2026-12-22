# LAN Render Kit (Android)

An Android 8.0+ app for the case where the **Lubuntu laptop** needs an offline
Prism instance and the **Windows 11 PC** has no internet to download the game
files. The phone downloads everything and writes one kit ZIP. On the Windows 11
PC the ZIP is unzipped and `START-HERE.bat` serves the package to the Lubuntu
laptop over LAN.

## What the app does

1. The user taps **Create kit ZIP** and picks a save location with the system
   file picker (Storage Access Framework), for example Downloads.
2. A foreground service downloads, verifies and streams into the ZIP:
   - the three Prism metadata files (`net.minecraft 1.21.1`,
     `org.lwjgl3 3.3.3`, `net.neoforged 21.1.268`);
   - all 174 library artifacts listed in those metadata files plus the Mojang
     client mappings file (175 files, about 127 MiB);
   - the asset index `17` and all 3890 asset objects (about 790 MiB);
   - the Eclipse Temurin Java 21 JRE for Linux x64 (about 52 MiB);
   - 9 pinned local performance engine mods from Modrinth (Sodium, Lithium,
     FerriteCore, ModernFix, ImmediatelyFast, EntityCulling, MoreCulling,
     Cloth Config and Dynamic FPS; about 6.2 MiB);
   - the kit text files and Windows binaries, the mod jar and
     `data/client.lzma` from the NeoForge installer (in APK assets).
3. The ZIP contains `lanrender-offline/prism-pack.tar` (stored without extra
   compression) and the Windows 11 PC kit files:

   ```
   lanrender-offline/
     START-HERE.bat
     README.txt
     run-receiver.bat
     lanrender-receiver.exe
     prism-offline.exe
     prism-pack.tar
   ```

The install script (`install-a8.sh`, served by `prism-offline.exe` from the
Windows 11 PC) runs on the Lubuntu laptop. It copies the files into Prism on
the Lubuntu laptop and runs five NeoForge processors locally with the bundled
Java 21. It does not run `DOWNLOAD_MOJMAPS`; the Mojang mappings file is in the
kit. The Windows 11 PC (package server and receiver) and the Lubuntu laptop
need no internet during install or play.

## Build

Requirements: JDK 21, Android SDK platform 34, build-tools 34.0.0, `zip`.
No Gradle or AndroidX is used.

```
release/prism-offline.exe
release/lanrender-0.2.0.jar
release/lanrender-receiver.exe
```

must exist first. Then run:

```bash
ANDROID_SDK_ROOT=/path/to/android-sdk android-app/build-apk.sh
```

Output: `release/lanrender-kit.apk` 1.1.0 (debug-signed with
`android-app/debug.keystore`, which is generated on first build and ignored by
git).

`build-apk.sh` uses `javac -parameters` because D8 8.2.2 in build-tools 34.0.0
crashes on Java 8 class files whose bridge methods have null parameter names.

## Source layout

- `AndroidManifest.xml`, `res/` - manifest, theme, label, icon.
- `src/org/lanrender/offlinekit/MainActivity.java` - single-screen UI.
- `src/org/lanrender/offlinekit/KitService.java` - foreground service,
  notifications, asset extraction, SAF output stream.
- `src/org/lanrender/offlinekit/KitState.java` - state shared by service and UI.
- `src/org/lanrender/offlinekit/KitBuilder.java` - pure Java downloader, tar
  writer and ZIP writer. No Android imports; also runs on a desktop JVM.
- `src/org/lanrender/offlinekit/KitBuilderCli.java` (in `tools/`) - desktop
  harness for testing `KitBuilder`.
- `kit/` - text files packed into the kit ZIP (`START-HERE.bat`, `README.txt`,
  `run-receiver.bat`, `mmc-pack.json`).

## Desktop test of KitBuilder

Download `org.json` (for example `org.json:json:20240303`) and compile:

```bash
javac --release 8 -cp /tmp/json-20240303.jar -d /tmp/kitclasses \
  android-app/src/org/lanrender/offlinekit/KitBuilder.java \
  android-app/tools/KitBuilderCli.java
java -cp /tmp/kitclasses:/tmp/json-20240303.jar \
  org.lanrender.offlinekit.KitBuilderCli out-kit.zip kitdir tmpdir
```

`kitdir` needs the seven files named in `KitBuilder.KIT_FILES`. The CLI logs
progress to stdout.

## Tested

- The 1.0.0 APK installed and ran on an Android 14 (API 34) x86_64 emulator. The
  full flow worked: notification permission, the file picker saving
  `lanrender-offline-kit.zip` in Downloads, the foreground service downloading
  the old 4066-file kit, and the UI and notification showing that the ZIP was
  saved. The device-made `prism-pack.tar` had the same SHA-256 as the desktop
  `KitBuilder` output.
- The new 1.1.0 APK builds with the performance-mod downloader (v2/v3
  signature verified), and the desktop `KitBuilderCli` completed a full run:
  4075 files, 982 MiB, 1,042,127,388-byte ZIP, 4082 tar entries. The 9
  performance mods matched their pinned SHA-1 hashes. It was not installed on an
  emulator or phone.
- The kit from the desktop run installed into a fake Prism folder and ran the
  five NeoForge processors locally; local mode put the 10 jars in `mods/`.
  ForgeWrapper launch with the old kit stopped at `glfwInit failed` in the VM
  (no display).
- Not tested: the new APK on an emulator or physical phone, the Cancel action,
  and the low-storage error path.

## Limits

- The APK is signed with a debug key, suitable for sideloading.
- The app uses HTTPS only, verifies SHA-1/SHA-256 of every download, retries up
  to four times and resumes partial files with HTTP Range when possible.
- Android may stop a foreground service under extreme memory pressure or if
  the user force-stops the app. In that case the partial ZIP is removed and
  the user starts again.
- The phone needs Wi-Fi and about 1 GB for the ZIP plus about 150 MB of
  temporary space in the app cache.
