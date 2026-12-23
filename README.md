# LAN Render Offload

LAN Render Offload is a Minecraft **1.21.1 NeoForge** client mod and a set of
tools that move render calculations from a **Lubuntu laptop** to a stronger PC
on the same LAN. The mod has an in-game config screen: open **Mods**, select
**LAN Render Offload**, and click **Config**. The Windows 11 PC does all render math and returns the
finished chunk mesh. The Lubuntu laptop only uploads the returned vertices and
draws the final triangles.

The main target pair is a **laptop running Lubuntu** with an **AMD A8-6410**
(the game PC) and a **Windows 11 PC** with an **i7-12700K + RTX 3060** and
**64 GB DDR5** (the receiver PC). This document also calls the Lubuntu laptop
the **A8 laptop**.

The project also solves a delivery problem: the Lubuntu laptop may have **no
internet**, so Prism cannot download its files there. An Android app downloads
a complete offline Prism setup on a phone, writes one ZIP, and the Windows 11
PC serves that ZIP to the Lubuntu laptop over the LAN. After that, the Lubuntu
laptop needs no internet to install Prism or play.

For local play without a receiver, the LanRender mod contains its own custom
engine: a new 16-byte arena terrain renderer with one growable arena per
region, a simplified 20-byte classic fallback, region multi-draw submission,
adaptive chunk upload pacing, a background throttle and tuned G1GC flags. It
keeps vanilla video quality unless you pick lower video settings. The Lubuntu
laptop adds optional NeoForge optimization mods (Sodium and others; see
[Extra optimization mods](#extra-optimization-mods-installed-on-the-laptop)).
See [`docs/PERFORMANCE_ENGINE.md`](docs/PERFORMANCE_ENGINE.md) and
[`docs/RENDER_ENGINE_REWRITE.md`](docs/RENDER_ENGINE_REWRITE.md).

Current versions and targets:

| Part | Version | Target |
| --- | --- | --- |
| Mod | 0.2.0 | Minecraft 1.21.1, NeoForge 21.1.268, Java 21 |
| Receiver | v2 (protocol version 2) | Windows 11 x64 (Go builds for any OS) |
| `prism-offline` | 1.4.0 | Windows 11 builder/server and pairing helper; Linux x64 binary also builds |
| LAN Render Kit (Android app) | 1.4.0 | Android 8.0+ (API 26+), package `org.lanrender.offlinekit` |

GitHub repository:
`https://github.com/IeatThreadrippersForBreakfast86/lan-render-offload`

For setup, build and usage steps, see [`INSTRUCTIONS.md`](INSTRUCTIONS.md).
For the full wire format, see [`docs/PROTOCOL.md`](docs/PROTOCOL.md).

---

## 1. What the project does

The project has two linked goals.

### Move render calculations to the Windows 11 PC

Minecraft on the Lubuntu laptop has a large amount of geometry every frame.
LAN Render Offload lets the mod collect that geometry, send it over TCP to the
receiver on the Windows 11 PC, and draw the finished chunk mesh that comes
back. The Windows 11 PC does all the calculations:

- Combines model-view and projection matrices.
- Transforms chunk vertices in double precision.
- Culls chunks outside the view with an AABB test.
- Clips triangles and lines against the view volume.
- Applies color modulation and approximate lightmap/sky/gamma lighting.
- Assembles one combined vertex buffer in chunk draw order.

The returned chunk mesh goes to the Lubuntu laptop GPU, which only uploads and
draws the final triangles. The mod keeps Minecraft's normal blend, depth, cull
and cutout state. The per-frame geometry and vertex processing that is
expensive on the A8-6410 runs on the Windows 11 PC.

### Deliver an offline Prism instance to the Lubuntu laptop

Prism and Minecraft run on the Lubuntu laptop. When that laptop has no
internet, Prism cannot download its game files. The Android app **LAN Render
Kit** does all internet downloads on a phone. It downloads Minecraft 1.21.1,
LWJGL 3.3.3, NeoForge 21.1.268, the asset index and all asset objects, the
Linux x64 Java 21 runtime, the LanRender mod with its custom local engine and
the data needed to build the patched NeoForge client files. It writes one kit
ZIP.

The kit contains the files for a Windows package server. The Windows 11 PC runs
that server, which offers the package and an install script to the Lubuntu
laptop over the LAN. The install script runs on the Lubuntu laptop, copies the
files into Prism there, and builds the remaining NeoForge client files locally
with the bundled Java 21. Prism on the Lubuntu laptop then has every library,
asset, mapping and patched client jar on disk, so it can launch the instance
offline.

---

## 2. What it can do

### Rendering capabilities

- Batch all visible chunk sections of a terrain layer into one request.
- Cache parsed chunk meshes on the receiver per connection, so normal frames
  send only small mesh references and offsets.
- Send each changed chunk mesh only once per connection and revision.
- Draw a whole chunk layer with one GPU buffer upload and one draw call.
- Offload large immediate-mode draws that use the vanilla position/color or
  position/texture/color shaders.
- Offload triangles, triangle strips, triangle fans, quads, debug lines and
  debug line strips.
- Choose a compact 16-byte untextured output or a 24-byte textured output.
- Turn off response compression on a fast LAN to save sender CPU time.
- Reuse the last clipped result for a layer when the view and state did not
  change, for example with an open inventory or a still camera.
- Keep playing with normal local Minecraft rendering when the receiver is
  missing or a draw fails (`failOpen`).
- Act as a fully local mod with no connection attempts when `enabled` is false.
- Edit and apply the mod settings in the game from the NeoForge Mods menu
  (**LAN Render Offload** > **Config**). The screen writes
  `config/lanrender.json` and applies the new values on Save.
- In local mode, draw `solid`, `cutout` and `cutout_mipped` terrain with the
  new 16-byte arena engine: 8 x 4 x 8 section regions, one growable GPU arena
  per region and layer, one shared quad index buffer and one multi-draw call
  per visible region. Set `"terrainEngine": "classic"` to use the simplified
  20-byte page engine instead.
- Pack new chunk meshes directly into the compact 16-byte form at upload time in
  local mode (20 bytes with the classic fallback). The temporary copy is
  dropped after GPU upload; no 32-byte CPU snapshot is kept, and cached chunk
  draws do not allocate a region key.
- Ship a custom local engine in the mod for the A8: 16-byte arena engine,
  growable region arenas, multi-draw, simplified classic fallback, adaptive
  upload pacing, background throttle and hot-path cleanup. The mod by itself
  needs no third-party performance mods. On the A8 laptop, optional NeoForge
  optimization mods (Sodium and others) are installed and low video settings
  are used to reach playable frame rates.
- Limit compact terrain uploads per frame based on a moving average frame time.
  A chunk that waits draws with its stock VBO until the next frame has room.
- Pause world drawing while the window has no focus. Game logic still ticks.
- Keep a safety guard for external Sodium or Embeddium installs.

### Offline delivery capabilities

- Download and verify every file needed for an offline Prism instance on an
  Android phone.
- Write the result as one ZIP directly to a user-chosen file (for example
  Downloads) with the Android Storage Access Framework.
- Run as an Android foreground service with progress and a final notification.
- Cancel a build and remove the partial ZIP.
- Serve the offline package from the Windows 11 PC with no internet on that PC.
- Start the render receiver and the package server together in one window with
  one token, so pairing needs no second program or token copy.
- Render the Lubuntu laptop install script and pairing command on the fly with
  the Windows 11 PC's LAN address, receiver port and chosen token.
- Pair an existing LanRender instance with one `--pair-only` line without a
  download or reinstall; worlds and valid flat config keys stay unchanged.
- Resume interrupted package downloads over HTTP Range.
- Build the patched NeoForge client files on the Lubuntu laptop without
  internet by running five NeoForge processors with the bundled Java 21.
- Create a ready Prism instance named **LAN Render 1.21.1** on the Lubuntu
  laptop with the mod and a `lanrender.json` config already in place.
- Write the custom engine config keys and tuned G1GC Java flags into each
  instance without forcing a fixed heap size.
- Switch between local engine mode (`enabled: false`) and LAN offload
  (`enabled: true`) by installer flag or one config edit.
- Build the full package on the Windows 11 PC instead when that PC has
  internet.

### Reliability and safety features

- HTTPS-only downloads in the Android app with up to 8 redirects.
- Size and SHA-1 or SHA-256 verification of every downloaded file.
- Up to four download attempts with backoff, and HTTP Range resume on the
  phone, the Windows 11 package builder and the Lubuntu laptop install script.
- Per-connection mesh cache with least-recently-used eviction and a size limit.
- Frame size limit of 160 MiB and batch output limit of 128 MiB on the
  receiver.
- Path traversal checks in the Go package tool and the Android tar writer.
- Clear failure path in the mod: stock draws are replayed locally when
  `failOpen` is on.

---

## 3. Architecture and data flow

### Parts of the system

| Part | Where it runs | Role |
| --- | --- | --- |
| `mod/` | Lubuntu laptop (A8), inside Minecraft 1.21.1 NeoForge | Collects Minecraft draw calls, sends requests to the receiver, uploads and draws the returned chunk meshes, draws compact terrain locally when offload is off, replays local draws on failure |
| `receiver/` | Windows 11 PC (receiver PC) | Receives draw requests, caches meshes, does all render calculations, returns finished vertex buffers to the Lubuntu laptop |
| `prism-offline/` | Windows 11 PC | Builds the offline Prism package when that PC has internet; serves the package and install script to the Lubuntu laptop over LAN with no internet |
| `android-app/` | Phone (Android 8+) | Downloads all game files over the internet and writes the offline kit ZIP for the Windows 11 PC to serve |
| `prism-offline/install-a8.sh.tmpl` | Lubuntu laptop (A8), downloaded from the Windows 11 PC | Installs the package into Prism on the Lubuntu laptop, installs Java 21, builds local NeoForge client files, creates the instance |

### Two loops

**Gameplay loop (while playing):**

```
Lubuntu laptop (A8): Minecraft + LanRender mod
      |  collects chunk draws and large immediate draws
      |  DRAW_BATCH_REQUEST / DRAW_REQUEST  (TCP 25570)
      v
Windows 11 PC: lanrender-receiver
      |  does all calculations: mesh cache, matrix math, culling, clipping, lighting
      |  builds the finished chunk mesh (vertices)
      |  DRAW_BATCH_RESPONSE / DRAW_RESPONSE  (TCP 25570)
      v
Lubuntu laptop (A8): Minecraft + LanRender mod
      |  receives the finished chunk mesh
      |  one GPU upload and one draw per layer, vanilla shaders
      v
Screen
```

The Windows 11 PC does the calculations. The Lubuntu laptop receives the
finished chunk mesh from it and only draws it.

**Offline delivery loop (one time):**

```
Phone (internet)
  LAN Render Kit downloads 4066 files from Prism meta, Mojang, NeoForge,
  Adoptium and the APK assets
      |
      |  writes lanrender-offline-kit.zip
      v
Windows 11 PC (no internet)
  Unzipped kit: prism-pack.tar + prism-offline.exe + receiver + scripts
  START-HERE.bat runs prism-offline serve with -receiver
  one window listens on TCP 25570 (receiver) and TCP 25571 (package server)
      |
      |  /install-a8.sh and /prism-pack.tar over HTTP on the LAN
      v
Lubuntu laptop (A8, no internet)
  one-line install downloads and pairs, or --pair-only updates an existing config
  install-a8.sh copies libraries and assets into Prism on this laptop
  installs bundled Java 21 into Prism
  runs 5 NeoForge processors locally to build patched client files
  creates Prism instance LanRender-1.21.1 with the mod and config
      |
      v
Prism on the Lubuntu laptop launches the instance offline; the gameplay loop uses TCP 25570
```

Ports: **25571/tcp** for the package server on the Windows 11 PC, **25570/tcp**
for the render receiver on the Windows 11 PC.

---

## 4. How the render offload works

The mod runs on the Lubuntu laptop. The receiver runs on the Windows 11 PC and
does all the calculations.

### Mod hooks

The mod is a client-only NeoForge mod. Its mixins attach to the shared render
submission path used by most Minecraft rendering:

- `LevelRenderer.renderSectionLayer`
  - At the start of a terrain layer, the mod pushes the render type and starts
    a chunk batch. It also starts the local compact terrain layer, which
    flushes supported layers through region arenas when offload is off.
  - A redirect on each chunk `VertexBuffer.bind()` call gives the mod a chance
    to queue the chunk and skip the stock VAO bind.
  - Before `ShaderInstance.clear()`, the mod sends the collected batch and
    draws the returned vertices.
  - At the end of the layer, the batch state is cleared.
  - Sodium and Embeddium overwrite `renderSectionLayer`. The injectors use
    `require = 0`, and `RemoteEngine` turns these hooks off when it detects
    Sodium or Embeddium, so an external renderer still works.
- `LevelRenderer.renderLevel`: starts and ends the custom engine frame timer
  and skips world drawing while the window is unfocused (background throttle).
- `VertexBuffer.draw`: cancels the stock draw when the following draw belongs
  to the queued batch.
- `VertexBuffer.upload`: when offload is on, keeps a CPU snapshot of each
  static mesh (position, color, UV0, lightmap UV2 and index data), assigns a
  stable mesh id and increments the mesh revision. When offload is off and
  local terrain is on, it packs the BLOCK mesh directly into a compact array
  (16 bytes for the arena engine, 20 bytes for the classic engine) and drops
  that array after the chunk is uploaded to GPU memory; no full snapshot is
  kept. Snapshot work is skipped while a `RenderType` is active because those
  uploads belong to immediate draws.
- `BufferUploader.draw` and `BufferUploader.drawWithShader`: large immediate
  draws go to the receiver; small draws stay local.
- `RenderType`, `CompositeState`, `TextureStateShard`: duck-interface mixins
  read the layer texture so textured draws keep their original texture.
- `RenderSystem._setShaderTexture`: tracks the texture of simple direct draws
  when offload is on; the hook skips its work when offload is off.

### Chunk batches and mesh cache

For one chunk terrain layer, the mod collects every chunk that the receiver can
handle. If the receiver is not connected yet and `failOpen` is true, the mod
lets the stock path draw the chunk immediately. If no connection is possible,
the whole layer stays local.

When connected, the mod builds one `DRAW_BATCH_REQUEST` with:

- Shared matrices, viewport, sky darken, gamma, color modulator and texture.
- One entry per chunk: mesh id, revision, flags and chunk offset.
- Inline mesh data only when the receiver does not yet have that mesh id and
  revision for the current connection epoch.

The receiver keeps chunk meshes in a per-connection cache. A new connection
starts with an empty cache and a higher connection epoch, so the client sends
each mesh again once after a reconnect. Each inline mesh replaces an older
revision with the same id. Cache entries are evicted least-recently-used when
the cache reaches `-cache-mb` (default 2048 MB). A non-inline entry with a
missing mesh or old revision returns `mesh missing`; the client clears its
uploaded marker so that mesh is sent inline in the next batch. When `failOpen`
is true, only the failed chunks are replayed locally.

### Receiver pipeline

For each batch, the receiver (`receiver/engine.go`):

1. Validates and parses inline meshes into cached vertex and index records and
   stores their bounds.
2. Looks up every non-inline entry by mesh id and revision.
3. Computes `Projection * ModelView` once for the whole batch.
4. Checks a per-mesh result cache keyed by matrices, chunk offset, color
   modulator, sky darken, gamma and record size. An unchanged key reuses the
   previous output bytes, including an empty result for culled meshes.
5. Tests each mesh AABB (8 corners transformed to clip space) against the six
   clip planes. Chunks completely outside one plane are skipped.
6. Transforms vertices to clip space in double precision, applies color
   modulation and lightmap/sky/gamma brightness, clamps color, then clips each
   primitive against `-w <= x, y, z <= w`, interpolating `w`, UV and RGBA.
7. Divides surviving vertices by `w`, packs them into output records, appends
   them to one combined buffer and records each entry's vertex range.

The receiver does not apply fog, overlays, normals, custom shaders or full
block-light color. It is designed for the generic position/color/texture
rendering that vanilla chunk terrain and many simple draws use.

### Output formats and drawing

| Layer type | Record size | Contents | Client shader |
| --- | --- | --- | --- |
| Textured | 24 bytes | NDC xyz, UV, RGBA | vanilla `position_tex_color` |
| Untextured | 16 bytes | NDC xyz, RGBA | vanilla `position_color` |

Records are little-endian, matching GPU buffers. The client uploads the
combined buffer into a persistent VAO/VBO once and draws the whole batch with
one `glDrawArrays` call for triangles or GL lines. Blend, depth, cull and
cutout state from the original `RenderType` still applies. The texture is the
original layer texture; matrices are identity because the vertices are already
in normalized device coordinates.

### Immediate draws

`BufferUploader` draws below `immediateMinVertices` (default 4096) stay on the
local GPU to avoid network round trips for small entity, particle and GUI
batches. Larger immediate draws are sent as stateless `DRAW_REQUEST` messages.
A direct `BufferUploader` call without an active `RenderType` is offloaded only
when it uses a vanilla position/color or position/texture/color shader.
`Mode.LINES` and `Mode.LINE_STRIP` stay local because the 1.21.1 line shader
expands them. `DEBUG_LINES` and `DEBUG_LINE_STRIP` are true GL line modes and
can be offloaded.

### Fallback and standalone operation

- If `enabled` is false (`config/lanrender.json` or JVM property
  `lanrender.enabled`), the mod skips offload rules and never connects.
  With the default `localOptimizations` and `localTerrainBatching` true and no
  external terrain renderer, the local terrain fast path renders supported
  terrain layers with the custom engine. With either toggle false and no
  external renderer, Minecraft renders normally; no 32-byte CPU snapshots are
  kept in local mode. When Sodium or Embeddium is installed, it draws terrain
  and LanRender turns its own terrain and offload hooks off.
- If `failOpen` is true and the receiver is unreachable or rejects a draw, the
  cancelled stock draws are replayed with the original shader and chunk offset.
  The mod retries the connection every `autoReconnectMs` (default 2000 ms); a
  failed attempt can block the render thread for up to `connectTimeoutMs`
  (default 300 ms).
- If a mesh or entry fails inside an otherwise successful batch, only those
  chunks are replayed locally.
- If fast drawing itself throws an error, the batch is replayed locally and the
  error is logged (rate-limited to one log line per 10 seconds).

### Local terrain fast path (offload off)

When `enabled` is false and `localOptimizations` and `localTerrainBatching` are
true (the defaults), the mod does not contact the receiver. `solid`, `cutout`
and `cutout_mipped` chunk terrain goes through `TerrainEngine`. The default
`"terrainEngine": "arena"` uses the new arena engine:

- Chunk meshes are packed from vanilla 32-byte BLOCK vertices into 16-byte
  vertices (50% smaller) in one pass at upload time. The packed array is
  released after it is copied to a GPU arena. The vertex has four integer
  attributes instead of five.
- Sections are grouped into 8 x 4 x 8 section regions (128 x 64 x 128 blocks).
  Each region and layer owns one growable VBO and VAO. A new arena starts at
  256 KiB, grows by doubling when a chunk does not fit, and is capped at
  16 MiB per region. Growth copies the old contents on the GPU; no full CPU
  copy of the arena is kept.
- One shared quad index buffer serves every region. Each visible region draws
  all of its chunks with one `glMultiDrawElementsBaseVertex` call and a local
  GLSL 150 shader that matches vanilla matrices, lightmap, fog, colour
  modulation and alpha cutoffs.
- Visible chunks are grouped per region with intrusive linked lists and a
  reusable array queue. Cached chunk draws create no `RegionKey`, no page set
  and no per-page list.
- The `classic` fallback (`"terrainEngine": "classic"`) uses the simplified
  20-byte page engine: 8192-vertex pages (160 KiB), the same primitive
  allocator and one multi-draw call per page. It uses the same array queue and
  linked lists as the arena engine.
- Translucent and other unsupported layers keep the stock Minecraft draw. If a
  mesh is not a supported QUADS layout, has out-of-range geometry, allocation
  fails, or the shader/draw fails, those chunks replay the stock
  `VertexBuffer` draw. A shader failure turns the arena engine off for the
  session and logs a warning.
- Vanilla chunk generation and meshing are unchanged. The mod only packs the
  finished mesh once on the render thread instead of copying a full snapshot.
- When Sodium or Embeddium is installed, `RemoteEngine` disables this path and
  the offload hooks. The hooks return early and do no per-frame work.
- Adaptive upload pacing limits new compact terrain bytes per frame. A chunk
  that is over budget keeps its normal Minecraft VBO and draws with the stock
  path for that frame; its compact mesh stays queued for the next frame.
- Background throttle skips `renderLevel` while the game window has no focus,
  so an idle alt-tabbed game does not use CPU or shared GPU bandwidth.

Config keys in `config/lanrender.json`:

| Key | Default | Meaning |
| --- | --- | --- |
| `localOptimizations` | `true` | Master switch for the custom local engine when `enabled` is false. |
| `localTerrainBatching` | `true` | Compact region-batched terrain renderer for `solid`, `cutout` and `cutout_mipped` layers. Needs `localOptimizations=true`. |
| `terrainEngine` | `"arena"` | Local terrain engine: `"arena"` for the 16-byte growable arena engine, or `"classic"` for the 20-byte page engine. Other values use `"arena"`. |
| `backgroundThrottle` | `true` | Pause world drawing while the game window has no focus. |
| `adaptiveUploadBudget` | `true` | Shrink the compact terrain upload budget when frame time rises. |
| `uploadBudgetKiB` | `2048` | Fast-frame compact terrain upload budget per frame (64 to 65536 KiB). |
| `abTiming` | `false` | Alternate 10 s of custom terrain and 10 s of stock terrain, then log frame times. Local mode only. |
| `chunkyAutoPregen` | `true` | Run Chunky once when a new singleplayer world is created and show a cover screen until it finishes. Needs the Chunky mod. |
| `chunkyAutoRadius` | `500` | Radius in blocks around spawn for automatic Chunky pre-generation (16 to 30000). |

### Chunky auto pre-generation for new worlds

When you create a new singleplayer world and the Chunky mod is installed, the
mod starts a Chunky task for the Overworld: a circle with radius
`chunkyAutoRadius` blocks (default 500) around spawn, concentric pattern. A
cover screen fills the game window and shows progress, chunks per second and
the estimated time left. It blocks keyboard, mouse and scroll input and ignores
Esc, so you cannot play until the task finishes. It is not a pause screen, so
the integrated server and Chunky keep working while it is shown. When Chunky
reports completion, the screen shows `World ready` for a moment and then opens
the world.

- New worlds are detected from the world creation screen. Existing worlds do
  not start automatically and their files stay unchanged.
- The marker `.lanrender-chunky.json` in the world folder stores `pending` with
  the radius while generation is active and `done` when it finishes. A done
  world opens normally next time.
- If you leave a world while Chunky is still running, the pending marker makes
  the next entry resume pre-generation from scratch for the same radius.
- If the Chunky task stops before completion, the cover screen closes after
  about 3 seconds and the world opens; the pending marker tries again on the
  next entry. If Chunky is not installed, the world opens normally and the log
  writes a warning.
- Both keys are in the in-game config screen under **New world Chunky
  pre-generation**.
- While the cover screen is up, the mod skips world drawing (the same frame
  skip used by the background throttle), so CPU and GPU time go to generation
  instead of the hidden world.

### Extra optimization mods (installed on the laptop)

The Lubuntu laptop also has a set of NeoForge 1.21.1 optimization mods. The
jars are kept in `release/optimization-mods/` with hashes in `meta.json`.

| Mod | Version | Role |
| --- | --- | --- |
| Sodium | 0.8.15 | Fast chunk renderer, mesh builder and culling. |
| Sodium Extra | 0.9.7 | Extra Sodium video options. Needs Sodium 0.8.15. |
| Better Block Entities | 1.3.4 | Static mesh rendering for chests, signs, beds, bells and pots. Needs Sodium. |
| EntityCulling | 1.12.3 | Skips entities and block entities hidden behind blocks. |
| More Culling | 1.0.11 | Culls hidden block faces, signs, clouds, rain and item frames. Needs Cloth Config. |
| BadOptimizations | 3.0.1 | Lightmap/sky caching and small render-path savings. |
| Lithium | 0.15.4 | Faster game logic, physics, AI and chunk work. |
| FerriteCore | 7.0.3 | Lower memory use for models and block states. |
| ModernFix | 5.29.0 | Faster startup, dynamic resources and bug fixes. |
| Noisium | 2.3.0 | Faster world generation noise. |
| Ksyxis | 1.4.6 | Stops the 5 x 5 spawn chunks from staying loaded. |
| Clumps | 19.0.0.1 | Merges nearby XP orbs to cut server work. |
| Chunky | 1.4.23 | Chunk pre-generation, started by the cover screen. |
| Spark | 1.10.124 | Profiler for finding slow game code. |

When Sodium is installed, it draws terrain and LanRender turns off its own offload
and local terrain hooks (the log shows `Sodium/Embeddium detected`). The
LanRender config stays in local mode and the Chunky cover screen still works.
If you remove Sodium, the LanRender arena engine turns on again at the next
start.

Keep these video options for the A8 laptop: `renderDistance:2`,
`simulationDistance:5`, `graphicsMode:0` (Fast), `particles:0`, `ao:false`,
`renderClouds:"false"`, `biomeBlendRadius:0`, `mipmapLevels:2`,
`entityDistanceScaling:0.5`, `entityShadows:false`, `fullscreen:false`, `maxFps:60`
and `enableVsync:false`. Do not raise Render Distance or pick Fancy graphics in
Video Settings; each step costs many frames on this CPU and GPU.

Set `localOptimizations` or `localTerrainBatching` to `false` to return to pure
stock local rendering. Restart the game after a change. A new version of
`lanrender-0.2.0.jar` can replace the old jar in the Prism instance
`minecraft/mods` folder (Flatpak:
`~/.var/app/org.prismlauncher.PrismLauncher/data/PrismLauncher/instances/LanRender-1.21.1/minecraft/mods/`).
The file name is unchanged; delete or overwrite the old jar and restart Prism.
On first use the log shows `LanRender custom engine ready` and then
`Arena terrain engine active: 16-byte vertices, growable region arenas, one multi-draw per region`
for the default engine, or
`Local terrain renderer active: 20-byte vertices, region multi-draw` for
`"terrainEngine": "classic"`.
See [`docs/LOCAL_OPTIMIZATION.md`](docs/LOCAL_OPTIMIZATION.md),
[`docs/PERFORMANCE_ENGINE.md`](docs/PERFORMANCE_ENGINE.md) and
[`docs/RENDER_ENGINE_REWRITE.md`](docs/RENDER_ENGINE_REWRITE.md) for the
research notes and full design.

### Custom local engine (offload off)

The custom engine is part of `lanrender-0.2.0.jar`; the offline package does not
contain Sodium or support mods. The installer selects local mode in two ways:

- `install-local.sh` uses local mode by default (kit ZIP path, no Windows PC).
- `install-a8.sh --local-engine` uses it from the package server.

In local mode the mod does not contact the receiver. The engine combines:

- The terrain renderer: the default arena engine uses 16-byte vertices, 8 x 4
  x 8 regions with one growable arena per region and layer, one shared quad
  index buffer and one multi-draw call per visible region. The `classic`
  fallback uses the simplified 20-byte page engine.
- Adaptive upload pacing from `PerformanceEngine`: 2 MiB per frame on fast
  frames, 1 MiB above 17.5 ms frame time, 512 KiB above 19 ms and 128 KiB
  above 28 ms. Frame time is the full interval between level render starts,
  so dropped frames lower the budget. One chunk is always allowed to make
  progress. Delayed chunks draw with the stock path, so the picture is
  unchanged.
- Background throttle: world drawing pauses while the window is unfocused.
- Hot-path cleanup: cached region keys, volatile config copies, no render-type
  stack work when offload is off, and no 32-byte CPU snapshot in local mode.
- Tuned G1GC flags in `instance.cfg`, with no forced `-Xms`/`-Xmx` and no
  lowered video settings.

To compare both terrain paths on the A8, set `"abTiming": true` in
`config/lanrender.json` and restart. The game alternates 10 s of the custom
engine and 10 s of stock terrain, writes `A/B timing custom engine: ...` and
`A/B timing stock terrain: ...` lines to `logs/latest.log`, then a cumulative
`A/B summary: ...` line. The measured value is the gap between `renderLevel`
starts. Gaps of 1 second or more are ignored. This works only in local terrain
mode.

Both installers write `"enabled": false`, `"localOptimizations": true`,
`"localTerrainBatching": true`, `"backgroundThrottle": true`,
`"adaptiveUploadBudget": true` and `"uploadBudgetKiB": 2048` in local mode.
They do not write `terrainEngine`; when the key is missing, the mod uses
`"arena"` and writes it on the next config save.
LAN offload mode (`install-a8.sh` without `--local-engine`, or
`install-local.sh --host <ip>`) writes `"enabled": true`; the custom terrain
renderer turns off for offload because both use the same terrain draw path,
but upload pacing and background throttle still run. No extra jars are added
or removed to switch modes.

If another mod installs Sodium or Embeddium, LanRender detects it through
NeoForge `ModList` and turns off its offload and local terrain hooks.
`LevelRendererMixin` injectors use `require = 0` so the game still starts when
Sodium overwrites `renderSectionLayer`. The mod logs
`Sodium/Embeddium detected: the external renderer draws terrain; LanRender`
`offload and local terrain hooks are off.` See
[`docs/PERFORMANCE_ENGINE.md`](docs/PERFORMANCE_ENGINE.md) for design, JVM
flags, quality notes and limits.

Performance was **not** measured on an A8-6410. No frame rate is guaranteed;
world, render distance, driver and memory set the result.

### Wire protocol

The protocol is documented in full in [`docs/PROTOCOL.md`](docs/PROTOCOL.md).
In short:

- TCP, one connection per Minecraft client, protocol version 2.
- `HELLO` / `WELCOME` handshake carries the protocol version, a shared token
  and a client name.
- Messages are `DRAW_REQUEST` (id 3), `DRAW_RESPONSE` (4), `PING` (5), `PONG`
  (6), `DRAW_BATCH_REQUEST` (7) and `DRAW_BATCH_RESPONSE` (8).
- Requests are strictly sequential: one request is in flight at a time.
- Frame header: 4-byte total length, 1-byte type, 1-byte flags, 4-byte
  uncompressed length. Header integers are big-endian; vertex and index blobs
  are little-endian.
- Payloads of at least 256 bytes use zlib best-speed compression when it makes
  the payload smaller. Responses can be forced uncompressed with a request flag.
- Frames are limited to 160 MiB, batch output to 128 MiB, a single request mesh
  to 96 MiB and one batch entry mesh to 32 MiB.
- Mesh bodies describe the vertex format as element records (offset, type,
  usage, UV index, component count), plus primitive mode, index mode, vertex
  blob and optional index blob.
- There is no TLS. The token is the only access check.

### Design intent for performance

The mod is built around reducing work on the sender CPU and GPU driver:

- One request per terrain layer instead of one network operation per chunk.
- Receiver mesh cache so mesh bytes are not resent every frame.
- One GPU upload and one draw per layer instead of one bind and draw per chunk.
- Compact vertex records and optional response compression.
- Static-frame result cache and AABB culling on the receiver to skip unchanged
  or off-screen work.
- Fail-open replay so the game stays usable when the receiver is missing.

Performance was **not** measured on an A8-6410 or on the receiver PC. The link
bandwidth and client zlib inflate cost set a ceiling; see the limits section.

---

## 5. How the offline Prism delivery works

### Why a package server is needed

Prism Launcher normally downloads game files from Mojang, NeoForge and
Adoptium over HTTPS. A plain LAN file share cannot answer those requests. Also
NeoForge's first launch normally tries to download the Mojang mappings file
before it builds the patched client. The offline design avoids both problems:

1. Every file Prism and NeoForge need is collected into one package tar.
2. A small server on the Windows 11 PC serves that tar and an install script
   over HTTP on the LAN.
3. The install script on the Lubuntu laptop copies the files directly into
   Prism's data folder and creates a local-patch instance, so Prism needs no
   meta server.
4. The remaining NeoForge client files are built on the Lubuntu laptop from
   local inputs only, with the bundled Java 21.

### The Android app (LAN Render Kit)

The app is written in Java with no AndroidX and no Gradle.

- **MainActivity**: single screen built in code, notification permission
  request on Android 13+, system file picker (`ACTION_CREATE_DOCUMENT`),
  progress display, Cancel action, and polling of shared state.
- **KitService**: foreground service of type `dataSync`. It extracts seven kit
  files from APK assets into app cache, opens the chosen output file through
  the Storage Access Framework, streams the ZIP, and posts progress and final
  notifications. On failure or cancel it deletes the partial ZIP and temp
  files.
- **KitState**: thread-safe state shared by the UI and service.
- **KitBuilder**: pure Java downloader, tar writer and ZIP writer with no
  Android imports. It also runs on a desktop JVM.
- **KitBuilderCli** (`android-app/tools/`): desktop test harness for
  `KitBuilder`.

`KitBuilder` flow:

1. Fetch the three Prism metadata files and check uid/version.
2. Build a deduplicated, sorted list of libraries from `libraries`,
   `mavenFiles` and `mainJar`. The NeoForge installer jar must be present.
3. Fetch asset index `17`, verify its SHA-1 and size, and build a sorted list
   of unique asset objects from its 3890 hashes.
4. Add the Java 21 runtime (SHA-256) and the Mojang mappings file (SHA-1).
5. Stream the ZIP: small kit files first, then `prism-pack.tar` stored without
   deflate. The tar writer adds instance files, the asset index and the mod,
   then downloads and adds assets, mappings, libraries and the runtime in
   batches.
6. In the library batches, after downloading the NeoForge installer jar, it
   extracts `data/client.lzma` and adds it to the tar.

Download details: HTTPS only, up to 8 redirects, 30 s connect and 60 s read
timeouts, `Accept-Encoding: identity`, four attempts with 1/2/3 s backoff,
HTTP Range resume for partial files, and SHA-1/SHA-256/size checks before a
file enters the tar. Eight download threads run at a time. Temporary batch
files live in the app cache and are deleted after each batch. Before starting,
the app requires at least 400 MiB free in its temp area.

### What the kit contains

The phone kit ZIP (and the ZIP made on Windows by `MAKE-KIT-ZIP.bat`):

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

`install-local.sh` installs the Prism profile from `prism-pack.tar` without
the Windows PC. `lanrender-0.2.0.jar` is the latest mod jar and is also inside
`prism-pack.tar` at `instance/minecraft/mods/lanrender-0.2.0.jar`.

On Windows with internet, `MAKE-KIT-ZIP.bat` builds a fresh `prism-pack.tar`
with the latest mod jar and packs the same ZIP. It works from the repository
root or the `release/` folder.

`prism-pack.tar` (4073 entries, about 1.00 GB):

- `instance/mmc-pack.json` and three local patch files in
  `instance/patches/` for `net.minecraft`, `org.lwjgl3` and `net.neoforged`.
  Prism reads these local patches instead of the online meta server.
- `instance/minecraft/mods/lanrender-0.2.0.jar` with the custom local engine and the in-game config screen.
- `assets/indexes/17.json` and 3890 objects under `assets/objects/`.
- 174 library artifacts plus the Mojang mappings file under `libraries/`.
- `jre/OpenJDK21U-jre_x64_linux_hotspot_21.0.13.1_2.tar.gz`.
- `data/client.lzma`, the NeoForge client binary patch.

The kit does not include the patched NeoForge client outputs. The installer on
the Lubuntu laptop builds them locally.

### Package building on the Windows 11 PC with internet

`prism-offline build` does the same collection on the Windows 11 PC when it has
internet, with these differences:

- It runs the official NeoForge installer headless once, merges every produced
  library file (patched client jars, mappings, caches) into the package, and
  still extracts `data/client.lzma` into the package.
- The resulting `prism-pack.tar` has 4081 entries. Because the seven
  patched outputs are already present, the installer on the Lubuntu laptop
  skips the local processor step.
- It downloads a Windows Java runtime as well when the host is Windows, for
  the installer step only. The package always contains the Linux x64 Java 21
  runtime for the Lubuntu laptop.

### The package server

`prism-offline serve` is a small Go HTTP server on port 25571. It needs no
internet and serves:

- `/` - plain text status page with package name and size, package server URL,
  receiver address and token, and two one-line A8 commands (install and
  `--pair-only`).
- `/install-a8.sh` - the install template rendered with the server URL, Windows
  11 PC host, receiver port and token.
- `/prism-pack.tar` - the package file through `http.ServeFile`, which
  supports HTTP Range for resumed downloads.

With `-receiver <exe>`, the same process starts the render receiver with the
same token on `-receiver-port` (default 25570), keeps its logs in the same
window, and stops it on exit. If the receiver port is already in use, `serve`
fails with a clear message and closes the package server port again. The kit's
`START-HERE.bat` passes `-receiver` and `-receiver-port`, so pairing needs one
window and no token copy.

The server detects LAN IPv4 addresses without sending internet traffic: a UDP
dial to a documentation address finds the outgoing interface address, and
interface addresses are added as fallbacks. Private addresses are preferred.
`-host` overrides detection. `-token` must match `[A-Za-z0-9._-]{1,128}` and is
written into the install script, passed to the receiver, and printed. The HTTP
server itself has no password and no TLS.

### The Lubuntu laptop install script

`install-a8.sh` runs on the Lubuntu laptop (the A8). It is rendered from
`prism-offline/install-a8.sh.tmpl`. Its defaults come from the Windows 11 PC
server; options override them. Main behavior:

1. Validate the token, receiver host, receiver port and server URL. Require
   `awk`, `tar` and `curl` or `wget`. With `--pair-only`, require only an
   existing `LanRender-1.21.1` instance and skip the package download.
2. Find the Prism data folder (`$XDG_DATA_HOME/PrismLauncher`,
   `~/.local/share/PrismLauncher`, or the Flatpak data path), or accept
   `--prism-dir`. Refuse to overwrite an existing instance unless
   `--replace-instance` is given.
3. Download the package into
   `${XDG_CACHE_HOME:-~/.cache}/lanrender-prism/prism-pack.tar`, and resumes a
   partial download.
4. Unpack the tar into a cache `unpack` folder, check that `libraries`,
   `assets`, `instance` and `jre` exist, and copy libraries and assets into
   the Prism data folder.
5. Extract the single Java runtime archive into
   `<Prism data>/lanrender-jre21` and run `bin/java -version`.
6. If any of the seven patched NeoForge outputs are missing, build them
   locally with the bundled Java 21 and the installed libraries:
   - `MCP_DATA`: extract NeoForm mappings from
     `neoform-1.21.1-20240808.144430.zip`.
   - `MERGE_MAPPING`: merge NeoForm mappings with the shipped client mappings.
   - `jarsplitter`: split `minecraft-1.21.1-client.jar` into slim and extra
     jars.
   - `AutoRenamingTool` (`net.neoforged.art.Main`): rename slim classes to SRG
     names with annotation, id, source and record fixes.
   - `binarypatcher`: apply `data/client.lzma` to the SRG jar and produce
     `neoforge-21.1.268-client.jar`.
   It does not run `DOWNLOAD_MOJMAPS`; the mappings file is shipped in the
   package. All processor libraries are already in `libraries/`.
7. Copy the instance files into `<Prism data>/instances/LanRender-1.21.1`,
   write `instance.cfg` with the bundled `JavaPath` and tuned G1GC `JvmArgs`,
   and write `minecraft/config/lanrender.json` with the receiver host, receiver
   port (default 25570), token, `failOpen: true` and the custom engine keys.
   With `--local-engine`, set `enabled: false`.
8. Remove the unpack folder and, unless `--keep-cache` is given, the tar.

With `--pair-only`, the script skips steps 3 to 8. It finds the existing
instance, updates only `enabled` (set to `true`), `receiverHost`, `receiverPort`
and `token` in `minecraft/config/lanrender.json`, and prints the config path. A
small POSIX awk parser keeps the other flat scalar JSON keys and their values.
If the config is missing, it writes a fresh default config with the pairing
values. If the file cannot be parsed (for example nested objects, arrays, broken
JSON or trailing content), it says so and writes a fresh config, so other keys
return to defaults. No package download happens and worlds are not touched.

### Why five local processors are enough

The NeoForge installer normally runs six steps while installing the client.
Only one of them, `DOWNLOAD_MOJMAPS`, needs internet: it fetches the Mojang
client mappings file. The phone kit and the Windows package builder both ship
that file at `libraries/net/minecraft/client/1.21.1-20240808.144430/client-1.21.1-20240808.144430-mappings.txt`.
The other five steps run from files that are already on disk after the package
is copied into Prism. The install script on the Lubuntu laptop reproduces
their exact command lines with the bundled Java 21 and the libraries from the
package. On the build VM, the five steps produced files byte-identical to the
official installer, including the `.cache` files that ForgeWrapper checks.

---

## 6. Capabilities, limits and design notes

### Draw paths

Offloaded when connected:

- Opaque and cutout chunk terrain layers, one batch per `renderSectionLayer`.
- Large immediate draws above `immediateMinVertices` with vanilla
  position/color or position/texture/color shaders.
- Triangles, triangle strips, triangle fans, quads, debug lines and debug line
  strips.
- Textured and untextured batches; compact output for untextured batches.

Kept on the local Minecraft path:

- Sorted translucent chunk terrain. Its resort step uploads a new index buffer
  after the mesh snapshot, so it stays local.
- Sky, stars, clouds, weather and static buffers outside chunk layers.
- Small immediate draws below the threshold.
- Direct `BufferUploader` draws with custom shaders.
- Mods that call raw OpenGL, use custom shaders with extra uniforms, render to
  framebuffers or do post-processing.
- `Mode.LINES`, `Mode.LINE_STRIP` and line widths other than 1.

Not reproduced remotely:

- Fog uniforms and fog blending.
- Exact block-light color, held-light flicker, directional face shading, entity
  hurt flash, potion glint, armor overlay, item glint and custom light maps.
  The remote path uses lightmap UV2 with sky darken and gamma.
- Overlay UV1, normals, custom vertex attributes and resource-pack core
  shaders.

### Known limits

- **No in-game test yet.** Compilation and protocol tests do not prove every
  mixin applies or that the picture is correct.
- **The custom terrain engine and LAN offload use the same hook.** They do not
  run together. With `enabled=true`, LanRender turns off its local terrain
  renderer and uses the receiver; upload pacing and background throttle stay
  on. No extra mods are needed for either mode.
- **External Sodium or Embeddium.** If installed separately, LanRender detects
  it and turns off its own offload and local terrain hooks so the external
  renderer can draw terrain.
- **No frame-drop guarantee.** The custom engine removes large CPU, memory and
  driver costs without lowering video quality, but the A8-6410 has four weak
  cores and a shared-memory GPU. World content, render distance, temperature
  and the Mesa driver still set the result. No FPS was measured on an A8.
- **CPU meshes in RAM.** With `enabled=true`, every static `VertexBuffer`
  keeps a 32-byte CPU snapshot for offloading and reconnects. With
  `enabled=false`, local terrain mode keeps only a temporary compact copy
  until it is uploaded to GPU memory. The arena engine holds 16-byte vertices
  in growable region arenas (up to 16 MiB per region); the classic fallback
  holds 20-byte vertices in pages. Unsupported chunks keep no copy. Lower
  render distance still reduces memory use.
- **Synchronous LAN traffic.** Each chunk layer batch waits for one TCP round
  trip per frame. On a slow or busy link this can be slower than local drawing.
  A moving camera needs new clipped vertices every frame; link bandwidth and
  client inflate cost set the frame rate ceiling.
- **Server cache memory.** The receiver holds parsed meshes up to `-cache-mb`
  per connection (default 2048 MB). The cache is dropped on disconnect.
- **Frame and batch limits.** Frames are limited to 160 MiB and one batch
  output to 128 MiB. Very high render distances on modded worlds can exceed
  this.
- **No encryption.** Both the render protocol and the package server use plain
  TCP/HTTP. The receiver uses a plain shared token. Use on a trusted LAN only.
- **Protocol version 2 is not stable.** Mod 0.2.0 requires receiver v2;
  version 0.1.0 clients and receivers do not interoperate with it.
- **Android signing.** The APK is signed with a debug key, suitable for
  sideloading.
- **Android background limits.** Android can stop a foreground service under
  extreme memory pressure or if the user force-stops the app. The partial ZIP
  is then removed and the build starts again.

### Protocol and memory constants

| Constant | Value |
| --- | --- |
| Protocol version | 2 |
| Render receiver port | 25570/tcp |
| Package server port | 25571/tcp |
| Frame size limit | 160 MiB |
| Single request mesh limit | 96 MiB vertex, 32 MiB index |
| Batch entry mesh limit | 32 MiB vertex, 16 MiB index |
| Batch output limit | 128 MiB |
| Batch entry count limit | 100000 |
| Compression threshold | 256 bytes (zlib best speed) |
| Receiver mesh cache default | 2048 MB per connection |

---

## 7. Verification status

Checked in the build environment (Lubuntu VM, no display):

- The mod builds with Gradle 9.2.1 and Java 21. Its 30 JUnit tests pass: 6
  classic `TerrainVertexCodecTest` tests (32-to-20-byte packing, clamping,
  rejection, region wrapping and section-index layout), 5 `ArenaAllocatorTest`
  tests (first fit, coalescing, growth and invalid release), 8 new arena codec
  and region tests (16-byte packing, 1/128 block position precision, UV/light
  clamping, rejection rules and negative section wrapping), 5 protocol unit
  tests and 3 live socket tests against the compiled Linux receiver, plus 3
  config tests for file read, save and clamp. The custom engine code
  (`PerformanceEngine`, `LocalTerrainRenderer`, `NextTerrainRenderer`,
  `TerrainEngine`) and the `LevelRendererMixin` `renderLevel` frame hooks and
  the A/B timing mode compile; they were not run in Minecraft. The in-game
  config screen (`LanRenderConfigScreen`) compiles and its file save/load logic
  passes JUnit tests; it was not opened inside Minecraft in this environment.
- The receiver's 12 Go tests pass: projection, clipping, lighting, quad
  expansion, frame compression, request codecs, batch request and response
  codecs, mesh cache reuse, mesh revision replacement, AABB culling and compact
  output.
- `prism-offline` 1.4.0 builds and its 11 Go tests pass: Maven mapping, safe
  path join, rendered install script checks (including `--local-engine`,
  `--pair-only`, receiver port, custom engine config keys, JVM args, the five
  offline processor steps, absence of `DOWNLOAD_MOJMAPS` and absence of bundled
  performance mods), token/host validation, receiver/serve option validation,
  the `--pair-only` script against pretty, compact and missing configs, invalid
  configs (nested objects, arrays, broken JSON, trailing content) and a missing
  instance, ZIP entry extraction and tar path traversal rejection.
- The Linux `prism-offline` 1.4.0 build ran with the real Linux receiver and a
  fake 101 MiB package. `serve -receiver` started both on custom ports in one
  window, served the one-line install and `--pair-only` commands, and stopped
  the receiver on exit. Killing the receiver made `serve` close the package
  port and exit with an error. `install-a8.sh --pair-only` updated a fake Prism
  config and kept `terrainEngine`, `abTiming` and unknown flat keys. It also
  handled a compact flat JSON config, wrote a fresh config when the file was
  missing, warned and wrote fresh defaults when the config had a nested object,
  array, broken JSON or trailing content, failed clearly when the instance was
  missing, and rejected `--local-engine` with `--pair-only`. A receiver port
  already in use made `serve` fail with a
  clear error and close the package server port again.
- A full package build ran on the VM. All libraries and 3890 asset objects
  were downloaded and checked, the official NeoForge installer ran headless,
  and `prism-pack.tar` was created (4081 files, 1043 MiB). The tar contains
  `instance/minecraft/mods/lanrender-0.2.0.jar` with the custom engine and no
  `performance-mods` folder. The latest jar adds the in-game config screen;
  the screen compiles and its config file save/load logic passes JUnit tests,
  but the screen was not opened in Minecraft in this environment.
- The real built package was installed into fake Prism folders with
  `install-local.sh` in both modes. Local mode put only
  `lanrender-0.2.0.jar` in `mods/`, wrote `enabled: false`, the new engine keys
  and the G1GC `JvmArgs`, with no `performance-mods` folder. Offload mode put
  only `lanrender-0.2.0.jar` in `mods/` and wrote `enabled: true` with the
  receiver host and token. The rendered `install-a8.sh --local-engine` did the
  same local install from the served package.
- The updated `android-app/build-apk.sh` built `release/lanrender-kit.apk`
  1.4.0, versionCode 5 (4,805,660 bytes, SHA-256
  `084b00a55400a32378b00d35903b46ae331e12ec4bcb15d2cff138ac796c32bf`,
  debug-signed, v2/v3 signature verified). Its `START-HERE.bat`, `README.txt`,
  `install-local.sh`, `lanrender-receiver.exe`, `prism-offline.exe` and
  `lanrender-0.2.0.jar` assets match the release files and kit sources. The
  latest mod jar (SHA-256
  `88a390fe1f1b4f4aff6b9cfdcf0d6984c454f4a4d0d3fccb93a799ad69e5c387`)
  contains the in-game config screen and passes the mod JUnit tests. The APK
  does not download third-party performance mods. It was not installed on an
  emulator or a phone.
- The desktop `KitBuilderCli` completed a full kit run before the kit gained
  the standalone `install-local.sh` and `lanrender-0.2.0.jar` entries: it
  downloaded 4066 files (976 MiB), wrote a 1,038,871,829-byte ZIP in 22 s, and
  produced a 4073-entry `prism-pack.tar` with no `performance-mods` folder and
  the then-current LanRender jar. Installing that kit tar into a fake Prism
  folder ran the five NeoForge processors and put only `lanrender-0.2.0.jar`
  in `mods/`, with `enabled: false` and the custom engine keys. The updated
  `KitBuilder` and kit assets compiled into the 1.4.0 APK. A full new
  `KitBuilderCli` download was not rerun for the two added ZIP entries.
- Earlier verification (unchanged components): ForgeWrapper gave `Cache Hit!`
  for all six NeoForge processors and started ModLauncher with dead proxies;
  the five offline processor steps took about 14 s and produced files
  byte-identical to the official installer. The launch stopped at
  `glfwInit failed` because the VM has no display.

Not checked:

- The mod was not launched inside Minecraft in this environment. Mixin
  application, the `renderLevel` frame hooks, A/B timing alternation and log
  summaries, adaptive upload pacing, background throttle, GLSL shader on the
  A8 driver, visuals and performance are unverified. Check `logs/latest.log`
  on the real client.
- Prism Launcher was not installed or opened in this environment, and the
  installers were not run on the real Lubuntu laptop. The package server and
  install scripts ran on the Linux VM. `prism-offline.exe` and the Windows kit
  files were cross-compiled for Windows but were not run on Windows.
- The `.bat` files were not run on Windows; the package server and receiver
  start path were run as the Linux builds of the same Go code. Quoting in
  `START-HERE.bat`, `run-prism-offline.bat` and `MAKE-KIT-ZIP.bat`, and Ctrl+C
  cleanup of the child receiver on Windows, remain unverified. The in-game
  config screen compiles and its config save/load logic passes JUnit tests,
  but it was not opened inside Minecraft here.
- The new APK was not installed on an emulator or a physical phone. The Cancel
  action and the low-storage error path were not exercised.
- The offline launch stopped at window creation on the VM, so Minecraft loading
  after that point and in-game behavior with LanRender remain unverified.
- **No FPS or timing benchmark was run on an A8-6410 or on the receiver PC.**
  No frame-drop or frame-rate result is claimed.

---

## 8. Repository layout

```text
.
├── android-app/
│   ├── AndroidManifest.xml
│   ├── README.md
│   ├── build-apk.sh
│   ├── kit/                   # START-HERE.bat, README.txt, run-receiver.bat, mmc-pack.json
│   ├── res/                   # strings, styles, launcher icon
│   ├── src/org/lanrender/offlinekit/
│   │   ├── KitBuilder.java    # pure Java downloader, tar writer, ZIP writer
│   │   ├── KitService.java    # foreground service
│   │   ├── KitState.java      # shared state
│   │   └── MainActivity.java  # UI
│   └── tools/KitBuilderCli.java
├── docs/PROTOCOL.md           # TCP wire protocol version 2
├── docs/LOCAL_OPTIMIZATION.md # local terrain fast path research and design
├── docs/PERFORMANCE_ENGINE.md # custom local engine design, config and limits
├── docs/RENDER_ENGINE_REWRITE.md # arena engine research, design and limits
├── mod/
│   ├── build.gradle
│   ├── settings.gradle
│   └── src/
│       ├── main/java/dev/lanrender/
│       │   ├── LanRenderConfig.java, LanRenderMod.java
│       │   ├── client/        # LanRenderClient, LanRenderConfigScreen, PerformanceEngine,
│       │   │                  # RemoteRenderer, FastVertexRenderer, LocalTerrainRenderer,
│       │   │                  # TerrainEngine, codecs, ...
│       │   ├── client/arena/  # NextTerrainRenderer, NextTerrainMesh, ArenaVertexCodec,
│       │   │                  # ArenaRegionMath, ArenaAllocator
│       │   ├── mixin/         # LevelRenderer, VertexBuffer, BufferUploader, ...
│       │   ├── net/           # RemoteEngine, ReceiverClient
│       │   └── protocol/      # Protocol, Frames
│       ├── main/resources/lanrender.mixins.json
│       ├── main/templates/META-INF/neoforge.mods.toml
│       └── test/java/dev/lanrender/
│           ├── LanRenderConfigTest.java
│           ├── client/TerrainVertexCodecTest.java
│           ├── client/arena/ArenaAllocatorTest.java, ArenaVertexCodecTest.java
│           └── protocol/
│               ├── ProtocolTest.java
│               └── ReceiverIntegrationTest.java
├── prism-offline/
│   ├── build.go, download.go, jre.go, main.go, serve.go
│   ├── main_test.go, main_helpers_test.go
│   ├── install-a8.sh.tmpl
│   ├── build.sh, build-windows.bat
│   └── go.mod
├── receiver/
│   ├── main.go, protocol.go, engine.go, render.go
│   ├── batch_test.go, engine_test.go
│   ├── run-receiver.bat
│   ├── build.sh, build-windows.bat
│   └── go.mod
├── INSTRUCTIONS.md            # setup, build and usage guide
├── MAKE-KIT-ZIP.bat           # Windows script: build latest prism-pack.tar and kit ZIP
├── README.md
└── LICENSE
```

The local `release/` folder, build output, Gradle wrapper, debug keystore and
downloaded packages are ignored by git. `release/` holds local deliverables
such as `prism-offline.exe`, `prism-offline`, `lanrender-receiver.exe`,
`lanrender-0.2.0.jar`, `lanrender-kit.apk`, batch scripts and copies of the
docs.

---

## 9. Related documents

- [`INSTRUCTIONS.md`](INSTRUCTIONS.md) - setup, build, run and troubleshoot
  steps for every flow.
- [`docs/PROTOCOL.md`](docs/PROTOCOL.md) - complete protocol version 2 wire
  format and receiver processing rules.
- [`docs/LOCAL_OPTIMIZATION.md`](docs/LOCAL_OPTIMIZATION.md) - research notes,
  local terrain fast path design, config keys and verification limits.
- [`docs/PERFORMANCE_ENGINE.md`](docs/PERFORMANCE_ENGINE.md) - custom local
  engine design, config keys, JVM flags, quality notes and limits.
- [`docs/RENDER_ENGINE_REWRITE.md`](docs/RENDER_ENGINE_REWRITE.md) - arena
  engine research, 16-byte vertex design, growth, fallback and limits.
- [`android-app/README.md`](android-app/README.md) - Android app source layout,
  build and limits.
- `android-app/kit/README.txt` - short steps placed inside the kit ZIP.

---

## 10. License

MIT. See [LICENSE](LICENSE).
