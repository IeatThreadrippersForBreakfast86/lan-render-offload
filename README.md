# LAN Render Offload

A Minecraft **1.21.1 NeoForge** client mod that moves render math off the game
PC. Geometry that the client wants to draw is sent over LAN to a small receiver
app on another PC (target: Windows 11). The receiver does the model-view and
projection math, clipping, color modulation, approximate lighting and vertex
assembly, then sends back final vertices. The mod only draws those returned
vertices with vanilla shaders.

The receiver is a dependency-free Go program. It builds as one `.exe` and needs
no installer or runtime.

This release (0.2.0) adds receiver-side chunk mesh caching, one batched request
and one GPU draw call per chunk terrain layer, and a fast vertex upload path.
These changes are designed to reduce CPU and GPU driver work on a weak sender
such as an AMD A8-6410. Performance was not measured in this environment.

## Verification status

What was checked in the build environment (Lubuntu VM, no display):

- The NeoForge 21.1.268 / Minecraft 1.21.1 mod builds with Gradle 9.2.1 and
  Java 21 (`CI=true ./gradlew build --no-daemon`).
- Go receiver tests pass (`go test ./...`, 12 tests: projection, clipping,
  lighting, quad expansion, frame compression, request codecs, batch request
  and response codecs, mesh cache reuse, mesh revision replacement, AABB
  culling and compact output).
- The compiled mod's Java client classes talk to the compiled Linux receiver
  over a real TCP socket (8 JUnit tests pass): handshake, ping, single geometry
  draw, second draw on the same connection, wrong-token rejection, and a batch
  test that uploads a chunk mesh inline, reuses the cached mesh without inline
  data, receives compact 16-byte records with response compression off, and
  gets a `mesh missing` entry for an unknown revision.
- The offline Prism package tool builds and its 5 Go unit tests pass
  (`cd prism-offline && go test ./...`). A full package build ran on this VM:
  183 library files and 3890 asset objects were downloaded and checked, the
  official NeoForge installer ran headless, and `prism-pack.tar` was created
  (4080 files, 1040 MiB). The served `install-a8.sh` installed the package into
  a fake Prism data folder on this VM; the installed file list matched the tar
  and the installed Java runtime reported 21.0.13.1.
- Starting ForgeWrapper from that installed layout, with the bundled Java 21
  runtime, the installed libraries and dead HTTP/HTTPS proxies, gave
  `Cache Hit!` for all six NeoForge processors and started ModLauncher 11.0.5.
  It then stopped at `glfwInit failed` because this VM has no display. This
  shows that the first launch needs no downloads up to window creation.
- `prism-offline` 1.1.0 and `install-a8.sh` can also build the patched NeoForge
  client files on the A8 without internet. The script seeds the Mojang
  mappings file and runs five of the six installer processors with the bundled
  Java 21; the sixth (`DOWNLOAD_MOJMAPS`) is not run. On this VM the five
  offline steps took about 14 s and produced files byte-identical to the
  official installer, including both `.cache` files. ForgeWrapper then reported
  `Cache Hit!` for all six processors and started ModLauncher with dead proxies.
- The Android kit app (`release/lanrender-kit.apk`, 7.9 MB, debug-signed) builds
  with `android-app/build-apk.sh`. It was installed and run on an Android 14
  (API 34) x86_64 emulator. The full flow worked: notification permission, the
  system file picker (saved `lanrender-offline-kit.zip` in Downloads), the
  foreground service downloaded 4066 files (976 MiB) and wrote a 1,038,845,373
  byte ZIP in about 45 s, the UI showed "Kit ZIP saved." and posted the final
  notification. The ZIP passed `unzip -t`, and its `prism-pack.tar` had the same
  SHA-256 as a kit produced by the same `KitBuilder` code on a desktop JVM (4073
  tar entries: 175 libraries, 3890 asset objects, instance files, Java 21
  runtime, mappings and `data/client.lzma`). After unzipping the desktop kit,
  the Linux build of `prism-offline serve` served it, and the A8 installer
  completed in 24 s on a fake Prism folder: 183 library files and 3891 asset
  files matched the reference build byte-for-byte. Launching ForgeWrapper from
  that installed layout with the A8 Java 21 runtime and dead proxies gave
  `Cache Hit!` six times and started ModLauncher; it stopped at `glfwInit failed`
  (no display).

What was **not** checked:

- The mod was **not launched inside Minecraft** in this environment. Mixin
  application, in-game rendering, fast-path GL calls, visuals and performance
  are unverified. Run it on the real client and check `logs/latest.log` and the
  screen.
- Prism Launcher itself was not installed or opened in this environment, and
  the offline installer was not run on the real A8. The package server and
  install script ran on this Linux VM. `prism-offline.exe` and the Windows kit
  files were cross-compiled for Windows but were not run on Windows.
- The Android app was not run on a physical phone; it was run on the API 34
  x86_64 emulator described above. The Cancel action and the low-storage error
  path were not exercised.
- The `.bat` files were not run on Windows; the package server was run as the
  Linux build of the same Go code.
- The offline launch stopped at window creation on the VM, so Minecraft
  loading after that point and in-game behavior with LanRender remain
  unverified.
- No FPS or timing benchmark was run on an A8-6410 or on the receiver PC.

## Requirements

- Client PC (Lubuntu or other): Minecraft 1.21.1 with NeoForge 21.1.268 or
  newer 1.21.1 build, Java 21. A wired LAN connection is recommended.
- Receiver PC (Windows 11 x64): `lanrender-receiver.exe`, built with
  `receiver/build-windows.bat` (Go 1.22+), or the copy supplied with the
  project.
- Both PCs on the same LAN. TCP port 25570 by default.

## Quick start

### 1. Start the receiver on Windows 11

Build `lanrender-receiver.exe` with `receiver/build-windows.bat`, or use the
prebuilt copy supplied with the project. Put `lanrender-receiver.exe` and
`run-receiver.bat` in one folder and double-click `run-receiver.bat`, or run:

```bat
lanrender-receiver.exe -listen :25570 -token change-me -cache-mb 2048
```

Set the same token on both sides. Replace `change-me` with your own secret.
If Windows Firewall asks, allow the app on private networks. You can also allow
the port from an administrator PowerShell:

```powershell
New-NetFirewallRule -DisplayName "LAN Render Offload" -Direction Inbound -Protocol TCP -LocalPort 25570 -Action Allow -Profile Private
```

Useful flags:

| Flag | Default | Meaning |
| --- | --- | --- |
| `-listen` | `:25570` | TCP address. Use `0.0.0.0:25570` or `:25570` to accept LAN clients. |
| `-token` | empty | Shared secret. Empty disables authentication; do not use that on a shared LAN. |
| `-cache-mb` | `2048` | Maximum MB of parsed chunk meshes cached per client connection. The cache is dropped when the client disconnects. |
| `-quiet` | false | Turn off the 5-second statistics lines. |

### 2. Install the mod on the client

1. Install NeoForge 1.21.1 for Minecraft 1.21.1 and start the game once.
2. Put `lanrender-0.2.0.jar` into the instance `mods` folder.
3. Start the game once. It creates `config/lanrender.json` in the instance
   folder. Close the game.
4. Edit `config/lanrender.json` and set `receiverHost` and `token` (and
   `receiverPort` if you changed it).
5. Start the game and join a world. The log shows
   `Connected to LAN render receiver at <host>:<port>` when the link works.

You can skip editing the file by passing JVM properties in the launcher:
`-Dlanrender.host=192.168.1.50 -Dlanrender.port=25570 -Dlanrender.token=change-me`.
`-Dlanrender.enabled=false` turns the mod off without removing it.

### Configuration (`config/lanrender.json`)

| Key | Default | Meaning |
| --- | --- | --- |
| `enabled` | `true` | Master switch. |
| `receiverHost` | `127.0.0.1` | Receiver IP or hostname on the LAN. |
| `receiverPort` | `25570` | Receiver TCP port. |
| `token` | `""` | Must match the receiver `-token` value. |
| `failOpen` | `true` | If the receiver is down or rejects a draw, draw it locally instead. If `false`, failed draws are dropped. |
| `connectTimeoutMs` | `300` | TCP connect timeout. |
| `requestTimeoutMs` | `3000` | Timeout waiting for one draw result. |
| `autoReconnectMs` | `2000` | Wait time before reconnecting after a failure. |
| `compression` | `true` | zlib-compress request frames larger than 256 bytes (best-speed level). |
| `responseCompression` | `true` | Let the receiver zlib-compress response frames. Set `false` on a fast LAN if the sender CPU is the bottleneck and bandwidth is spare. |
| `immediateMinVertices` | `4096` | Immediate-mode draws with fewer vertices stay on the local GPU, avoiding a network round trip for small entity, particle and GUI batches. |

Keys missing from an existing file take their default values.

## Offline Prism package for the A8 PC

Prism Launcher downloads game files over HTTPS and checks their hashes, so a
plain LAN file server cannot answer Prism's download requests directly. Instead,
a kit holds every file plus a small package server. The A8 installer copies the
files into the Prism data folder and adds a ready-to-use instance. Prism then
needs no downloads and no internet access.

### Steps with the Android app (no internet on the laptop)

Use this when the Windows laptop has **no internet**. The phone does all the
internet downloads and makes one ZIP.

1. Install `lanrender-kit.apk` on an Android 8.0+ phone and start **LAN Render
   Kit**. Tap **Create kit ZIP** and choose a save location such as Downloads.
   The phone needs Wi-Fi and internet. It downloads Minecraft 1.21.1, NeoForge
   21.1.268, all 3890 asset objects, Java 21 and LanRender 0.2.0, then writes
   one ZIP of about 1 GB. Keep the app open or in the background; it runs a
   foreground service with a progress notification. Allow notifications if
   Android asks.
2. Copy the ZIP to the Windows laptop and unzip the whole folder. Double-click
   `START-HERE.bat` and keep the window open. If Windows Firewall asks, allow
   access on private networks. The window shows a LAN URL (for example
   `http://192.168.1.50:25571`) and two commands. The laptop needs no internet.
3. On the A8 (same LAN), close Prism Launcher and run the two commands from the
   laptop window:

   ```bash
   curl -fsSL http://192.168.1.50:25571/install-a8.sh -o install-a8.sh
   bash install-a8.sh
   ```

   The A8 downloads the package over LAN and installs the libraries, assets,
   Java 21 runtime and instance. It also builds the last NeoForge client files
   locally with the bundled Java 21, without internet: the kit supplies the
   Mojang mappings file and `data/client.lzma`, and the script runs five
   NeoForge processors on disk. The script finds the Prism data folder (or use
   `--prism-dir`). Options: `--host <laptop-ip>`, `--token <token>`, `--server
   <url>`, `--prism-dir <path>`, `--replace-instance`, `--keep-cache`. Keep the
   laptop server running until the download ends.
4. On the laptop, double-click `run-receiver.bat` with the same token (default
   `change-me`). Keep that window open too. On the A8, start Prism Launcher,
   select `LAN Render 1.21.1`, open Launch and click **Launch Offline**, then
   open a single-player world.

The kit ZIP contains:

- `prism-pack.tar`: libraries, 3890 asset objects, the Java 21 runtime for Linux
  x64 (Eclipse Temurin JRE), the `LanRender-1.21.1` instance files, the mod,
  the Mojang mappings file and `data/client.lzma` (about 0.96 GB).
- `prism-offline.exe` and `START-HERE.bat`: package server for Windows.
- `lanrender-receiver.exe` and `run-receiver.bat`: render receiver for Windows.
- `README.txt`: short steps.

### Alternative: build the package on the laptop (laptop has internet)

If the laptop has internet, `prism-offline.exe` can build the package itself
and serve it. In that case the patched NeoForge client files are already in
the tar and the A8 skips the local processor step.

The package contains:

- Libraries for Minecraft 1.21.1, LWJGL 3.3.3 and NeoForge 21.1.268, plus the
  patched client jars and mappings that the official NeoForge installer creates.
- The Minecraft 1.21.1 asset index and all 3890 asset objects.
- A Java 21 runtime for Linux x64 (Eclipse Temurin JRE) for the A8.
- The `LanRender-1.21.1` instance: `mmc-pack.json`, local component patches,
  `lanrender-0.2.0.jar` and a `config/lanrender.json` with the receiver address
  and token.

### Steps (laptop builds the package)

1. On the Windows laptop, put these files in one folder: `prism-offline.exe`,
   `run-prism-offline.bat` and `lanrender-0.2.0.jar`. The laptop needs internet
   access for the first run. Double-click `run-prism-offline.bat`. It downloads
   about 1.1 GB from Mojang, NeoForge and Adoptium, checks every file, builds
   `prism-pack\prism-pack.tar` (about 1.04 GB), then serves it. The first build
   takes a few minutes; later runs reuse the package. If Windows Firewall asks,
   allow the app on private networks (TCP port 25571).
2. On the A8 (same LAN), close Prism Launcher and run these commands in a
   terminal, with the IP address shown by the laptop window:

   ```bash
   curl -fsSL http://192.168.1.50:25571/install-a8.sh -o install-a8.sh
   bash install-a8.sh
   ```

   The script finds the Prism data folder (or use `--prism-dir`), downloads the
   package over LAN, installs the libraries, assets, Java runtime and instance,
   and writes `receiverHost` and `token` into `config/lanrender.json`. Options:
   `--host <laptop-ip>`, `--token <token>`, `--server <url>`, `--prism-dir
   <path>`, `--replace-instance`, `--keep-cache`. Keep the laptop server
   running until the download ends.
3. On the laptop, stop the package server (Ctrl+C), then start
   `run-receiver.bat` with the same token (default `change-me`).
4. On the A8, start Prism Launcher, select `LAN Render 1.21.1`, open Launch and
   click **Launch Offline**, then open a single-player world.

To set a different token or receiver address for the A8, start the tool
manually:

```bat
prism-offline.exe run -token my-secret -host 192.168.1.50
prism-offline.exe serve -token my-secret
prism-offline.exe build -mod lanrender-0.2.0.jar
```

The server prints the exact URL to use on the A8. TCP port 25571 is used for
the package server; port 25570 is the render receiver. `serve` needs no
internet access. Run `prism-offline.exe help` for all flags.

Notes:

- The phone app or `prism-offline build` needs internet; the A8 and the
  laptop server need none. The phone needs about 1 GB free for the ZIP plus
  about 150 MB of temporary space while it builds the ZIP.
- The package is an uncompressed tar file of about 0.96-1.04 GB. During install
  the A8 cache holds the archive and unpacked files, so allow about 2.2 GB
  free. The phone kit ZIP is about 1.04 GB.
- Do not run the A8 installer while Prism is open. A second run keeps the
  existing instance unless `--replace-instance` is given; that flag deletes the
  instance folder, including its worlds and settings.
- If the A8 cannot reach the printed IP, run `prism-offline.exe serve -host <ip>`
  with the laptop's LAN IP, allow the port in Windows Firewall, and try again.

## Design for a weak sender CPU (A8-6410) and a fast receiver

- **One request per chunk terrain layer.** `LevelRenderer.renderSectionLayer`
  normally draws every visible chunk section with a `VertexBuffer.draw()` call.
  The mod collects those draws and sends one `DRAW_BATCH_REQUEST` at the end of
  the layer with the shared matrices, lighting state, viewport and layer
  texture. The stock VAO bind and draw for each chunk are skipped.
- **Chunk meshes are cached on the receiver.** Each static `VertexBuffer` gets
  a stable mesh id and an incrementing revision at `upload` time. The client
  sends the vertex layout and vertex/index bytes only when the receiver does
  not have that id and revision. Normal frames send only small per-chunk
  records (id, revision, 3 floats offset) plus the matrices. The mesh cache is
  per connection and capped by `-cache-mb`; a new connection (or a reconnect)
  makes the client resend the meshes one time.
- **One GPU upload and one draw call per layer.** The receiver returns one
  combined vertex buffer for the layer. The client uploads it once with
  `glBufferData` into a persistent VAO/VBO and draws all returned triangles
  with a single `glDrawArrays`. Each triangle keeps the original chunk order.
- **Fast output vertex formats.** Textured layers get 24-byte records
  (NDC xyz, UV, RGBA) that match `POSITION_TEX_COLOR`; untextured layers get
  16-byte records (NDC xyz, RGBA) that match `POSITION_COLOR`. The client uses
  the vanilla `position_tex_color` / `position_color` shaders with identity
  matrices and the original texture, so RenderType blend, depth, cull and
  cutout state still applies.
- **Receiver-side culling and static-frame cache.** Before per-triangle
  clipping, the receiver tests each chunk AABB against the six clip planes. It
  also stores the last clipped output per mesh keyed by matrices, offset,
  color, sky darken, gamma and output format, so an unchanged view (for
  example an open inventory or a still camera) reuses the previous result.
- **Lower client overhead.** Request and response buffers are pooled on the
  client. Request compression uses zlib best-speed. Untextured batches use the
  compact output format. `responseCompression=false` can remove zlib inflate
  work from the sender when the LAN has spare bandwidth.
- **Simple failure path.** If the receiver is unreachable, a chunk batch fails,
  or fast drawing fails, `failOpen=true` replays the cancelled stock draws with
  the original chunk shader and offset. Small immediate draws never leave the
  local GPU.

### Tuning notes for the sender

- Start with the defaults. On a 1 Gbit/s wired LAN, try
  `"responseCompression": false` if the game is CPU-bound; on a slow or busy
  link keep it `true`.
- Raise `immediateMinVertices` if entity/particle-heavy scenes stutter from
  round trips; lower it if large modded immediate batches cost too much GPU
  time on the sender.
- Keep the receiver cache at the default 2048 MB unless many players or very
  high render distances need more; the receiver PC has plenty of RAM.
- Set a normal render distance. More visible chunks mean more receiver output
  vertices to transfer each frame, and the LAN link is then the limit.

## How it works

The mod hooks the shared client render submission path:

- `LevelRenderer.renderSectionLayer`: starts a chunk batch, redirects the
  per-chunk `VertexBuffer.bind()` call so the receiver can handle the chunk
  without a stock VAO bind, and flushes the batch right before
  `ShaderInstance.clear()`.
- `VertexBuffer.draw`: cancels the stock draw when the following draw was
  claimed by the chunk batch.
- `VertexBuffer.upload`: copies static chunk meshes (position, color, UV0,
  lightmap UV2) to the CPU mesh snapshot and increments the mesh revision.
- `BufferUploader.draw` / `drawWithShader`: immediate batches above
  `immediateMinVertices` are offloaded; small batches stay local.
- `RenderType` / `CompositeState` / `TextureStateShard`: duck-interface mixins
  read the layer texture so textured draws keep their original texture.
- `RenderSystem._setShaderTexture`: tracks the texture of simple direct draws.

The receiver decodes vertex formats once when a chunk mesh is uploaded, stores
parsed vertices and indices, and on each batch:

1. Refreshes or looks up each mesh by id and revision.
2. Combines projection and model-view once, then transforms cached vertices
   and adds the per-chunk offset in double precision.
3. Culls chunks whose AABB is outside a clip plane.
4. Clips primitives against the six frustum planes in homogeneous clip space,
   interpolating color and UV.
5. Modulates color by `ColorModulator`, multiplies lightmap by sky darken and
   gamma, converts to sRGB bytes.
6. Packs 24-byte or 16-byte output records into one combined buffer.

If a mesh is missing or its revision does not match, only that entry reports
`mesh missing`; the client clears its uploaded marker once and resends the mesh
in the next batch, or replays that chunk locally when `failOpen` is on.

## Limitations

This is not a universal replacement for every renderer in every mod. Known
limits:

- **No in-game test yet.** Compilation and protocol tests do not prove that
  every mixin target applies or that the picture is correct.
- **Shaders and custom GL stays local.** Mods that call raw OpenGL, use custom
  shaders with extra uniforms, render to framebuffers, or do post-processing do
  not go through the offload hook (fail-open keeps them visible). Direct
  `BufferUploader` calls outside a `RenderType` are only offloaded when they use
  a simple vanilla position/color/texture shader.
- **Wide lines stay local.** 1.21.1 `Mode.LINES` / `Mode.LINE_STRIP` are
  expanded by the `rendertype_lines` shader. Those draws stay on the stock
  path. `DEBUG_LINES` and `DEBUG_LINE_STRIP` are true GL line modes, so large
  immediate batches of them are offloaded as GL lines. `LineWidth` other than 1
  is not reproduced.
- **Sorted translucent chunk terrain stays local.** Its resort step uploads a
  new index buffer after the mesh snapshot, so translucent chunks keep the
  stock path. Translucent entities and other immediate batches are offloaded
  with their sorted indices.
- **Sky, stars, clouds, weather and other static buffers outside chunk layers**
  keep the stock path.
- **No fog.** Fog uniforms and fog blending are not sent, so distant terrain
  has no distance fog when drawn through the receiver.
- **Approximate lighting.** Lightmap UV2 is sampled per vertex with sky darken
  and gamma; block light color, held-light flicker, directional face shading,
  entity hurt flash, potion glint, armor overlay, item glint and custom light
  maps are not reproduced.
- **Generic shaders only.** Textures, vertex color, lightmap, UV and positions
  are supported. Overlay UV1, normals, custom vertex attributes and resource
  pack core shaders are ignored.
- **CPU meshes in RAM.** Each static `VertexBuffer` keeps a CPU snapshot for
  offloading and reconnects. This increases client memory use (roughly the
  vertex and index byte size of each visible chunk layer). Lowering render
  distance reduces it. The receiver also holds parsed meshes up to
  `-cache-mb` per connection.
- **Synchronous LAN traffic.** Each chunk layer batch waits for one TCP round
  trip per frame. On a slow or busy link this can be slower than local drawing.
  Performance was not measured. Chunk mesh uploads are one-time, but a moving
  camera still needs new clipped vertices every frame; the link bandwidth and
  client inflate cost then set the frame rate ceiling.
- **Memory limit per frame.** Frames are limited to 160 MiB, and one batch
  output is limited to 128 MiB. Extreme render distances on modded worlds can
  exceed this; use a lower render distance.
- **No encryption.** Traffic is plain TCP with zlib and a plain shared token.
  Use it on a trusted LAN only.
- **Protocol version 2** is not stable yet. Mod 0.2.0 requires receiver v2;
  v0.1.0 clients and receivers do not interoperate with this version.

## Build from source

### Receiver

Linux:

```bash
cd receiver
./build.sh        # tests, then builds dist/lanrender-receiver and .exe
```

Windows 11 (Go 1.22+ in PATH):

```bat
cd receiver
build-windows.bat
```

### Mod

Java 21 and Gradle 9.2.1 are required. On a normal PC:

```bash
cd mod
gradle build --no-daemon
```

The Gradle wrapper jar is not stored in this repository. To add a wrapper,
run `gradle wrapper --gradle-version 9.2.1` once in `mod/`; after that
`./gradlew build --no-daemon` works.

On a machine with little RAM, add `CI=true` to skip decompilation:

```bash
CI=true gradle build --no-daemon
```

The mod jar is written to `mod/build/libs/lanrender-0.2.0.jar`. The JUnit tests
(`CI=true gradle test --no-daemon`) include a live socket test against
`receiver/dist/lanrender-receiver`; build the receiver first or that test is
skipped.

### Offline Prism package tool

Go 1.22 or newer is required. The tool has no third-party Go dependencies.

```bash
cd prism-offline
./build.sh       # tests, then builds dist/prism-offline and .exe
```

Windows 11 (Go 1.22+ in PATH):

```bat
cd prism-offline
build-windows.bat
```

For delivery, `prism-offline.exe`, `prism-offline`, `run-prism-offline.bat` and
`lanrender-0.2.0.jar` are copied to the local `release/` folder; `release/` is
not stored in git. The package (`prism-pack/prism-pack.tar`, about 1.04 GB) is
built on the laptop by `prism-offline build` or `prism-offline run` and is not
stored in git either.

### Android kit app

Needs JDK 21, Android SDK platform 34, build-tools 34.0.0 and `zip`. The APK is
built without Gradle. Put `release/prism-offline.exe`, `release/lanrender-0.2.0.jar`
and `release/lanrender-receiver.exe` in `release/`, then run:

```bash
ANDROID_SDK_ROOT=/path/to/android-sdk android-app/build-apk.sh
```

The script compiles the resources with `aapt2`, compiles the Java sources with
`javac`, converts them with `d8`, aligns and signs with a local debug key, and
writes `release/lanrender-kit.apk`. The signing key is `android-app/debug.keystore`
(not in git); delete it to generate a new one. The app embeds `prism-offline.exe`,
the receiver, the mod and the kit text files in its assets.

The download/tar/zip code is in `android-app/src/org/lanrender/offlinekit/KitBuilder.java`
and has no Android dependencies. It can be tested on a desktop JVM with the
`org.json` jar and `android-app/tools/KitBuilderCli.java`:

```bash
javac --release 8 -cp json.jar -d /tmp/kitclasses \
  android-app/src/org/lanrender/offlinekit/KitBuilder.java \
  android-app/tools/KitBuilderCli.java
java -cp /tmp/kitclasses:json.jar org.lanrender.offlinekit.KitBuilderCli \
  out-kit.zip kitdir tmpdir
```

`kitdir` must hold `START-HERE.bat`, `README.txt`, `run-receiver.bat`,
`mmc-pack.json`, `prism-offline.exe`, `lanrender-receiver.exe` and
`lanrender-0.2.0.jar`. The Android build script stages these from
`android-app/kit/` and `release/`.

## Repository layout

- `mod/` - NeoForge 1.21.1 mod (Java 21, ModDevGradle 2.0.150).
- `receiver/` - Go receiver app, tests, and build scripts.
- `prism-offline/` - Go builder and LAN server that make an offline Prism
  package for the A8 PC, plus the A8 install script template.
- `android-app/` - Android kit app (Java, no Gradle) that downloads everything
  on a phone and writes the offline kit ZIP for an internet-free laptop.
- `docs/PROTOCOL.md` - TCP wire protocol (version 2).
- `LICENSE` - MIT.

## License

MIT. See [LICENSE](LICENSE).
