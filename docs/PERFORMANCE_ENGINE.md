# LanRender custom local engine

The LanRender mod now contains its own local engine for standalone play on the
Lubuntu A8 laptop (`enabled=false`). It is not a bundle of third-party
performance mods. The engine code ships inside `lanrender-0.2.0.jar`, and the
offline package contains no extra performance jars.

The design target is the AMD A8-6410: four weak Jaguar cores, a shared-memory
Radeon R5 GPU and a small RAM budget. The engine moves work away from the CPU
and GPU driver without lowering the video settings. The current rewrite is
described in [`RENDER_ENGINE_REWRITE.md`](RENDER_ENGINE_REWRITE.md).

## 1. What the custom engine changes

| Part | What it does | Why it helps the A8 |
| --- | --- | --- |
| Arena engine (default) | Packs vanilla 32-byte BLOCK vertices into 16-byte vertices (50% smaller, four integer attributes). Groups sections into 8 x 4 x 8 regions (128 x 64 x 128 blocks). Each region and layer owns one growable VBO/VAO that starts at 256 KiB, doubles across a GPU copy when needed, and is capped at 16 MiB. | One draw call per visible region, less CPU memory, less GPU bandwidth and fewer driver binds. No 32-byte CPU snapshot is kept in local mode. |
| Classic engine (fallback) | Set `"terrainEngine": "classic"` to use the simplified 20-byte page engine: 8,192-vertex pages (160 KiB), right-sized pages for large chunks, the same primitive allocator and the same array queue and linked lists. | Keeps a conservative fallback path if the arena shader or buffer growth misbehaves on a driver. |
| Multi-draw submission | Every arena and every classic page shares one quad index buffer and draws all visible chunks in it with one `glMultiDrawElementsBaseVertex` call. | One draw call per region (arena) or per page (classic) instead of one per chunk. |
| Custom GLSL 150 shaders | Decode the compact vertex words and match vanilla matrices, colour modulation, lightmap, fog and alpha cutoffs. The arena shader uses four attributes and 1/128 block position steps. | Keeps the vanilla look while using the smaller format and a simpler decode. |
| Adaptive upload pacing | Tracks a moving average of the full frame interval between level render starts. New compact chunk pages get a per-frame byte budget: 2 MiB when frames are fast, 1 MiB above 17.5 ms, 512 KiB above 19 ms and 128 KiB above 28 ms. A chunk that waits keeps its normal Minecraft VBO and draws with the stock path for that frame. | Avoids upload spikes when many chunks appear after a teleport or world load, even when the render step itself was short. The picture does not change. |
| Background throttle | Pauses world drawing while the game window has no focus. Game logic still runs. | Stops an alt-tabbed game from burning CPU and shared GPU bandwidth. |
| Hot-path cleanup | Volatile config copies on render-thread paths, cached region keys, one translucent-layer check per layer, no render-type stack work when offload is off. Both local engines group visible chunks with intrusive linked lists and reusable arrays instead of per-frame sets or entry lists. | Removes per-chunk and per-frame overhead and object work. |
| G1GC launch flags | Tuned G1GC flags in `instance.cfg`, with no fixed `-Xms`/`-Xmx`. | Shorter pauses and fewer full collections on a 4-core laptop. |

The local terrain path covers the vanilla layers `solid`, `cutout` and
`cutout_mipped`. Translucent terrain and all other layers stay on the stock
Minecraft path.

## 2. How to enable it

- From the kit ZIP: `bash install-local.sh` (default is local mode).
- From the package server: `bash install-a8.sh --local-engine`.
- In an existing instance: set `"enabled": false` in
  `minecraft/config/lanrender.json`, keep `"localOptimizations": true` and
  `"localTerrainBatching": true`, then restart.

The installer writes these config keys:

```json
{
  "enabled": false,
  "localOptimizations": true,
  "localTerrainBatching": true,
  "backgroundThrottle": true,
  "adaptiveUploadBudget": true,
  "uploadBudgetKiB": 2048
}
```

- `localOptimizations` is the master switch for the local engine.
- `localTerrainBatching` turns on the compact terrain renderer.
- `terrainEngine` selects `"arena"` (default, 16-byte growable arenas) or
  `"classic"` (simplified 20-byte pages). Other values use `"arena"`. The
  installers do not write this key; a missing key uses `"arena"`.
- `backgroundThrottle` pauses world drawing when the window loses focus.
- `adaptiveUploadBudget` shrinks the upload budget when frames are slow.
- `uploadBudgetKiB` is the fast-frame upload budget (64 to 65536 KiB).

Set `localOptimizations` or `localTerrainBatching` to `false` to return to pure
stock local rendering.

The mod also reads `abTiming` (default `false`). The installers do not write
it; add `"abTiming": true` to the config to turn on the A/B timing check below.

### A/B timing check

Set `"abTiming": true` in `config/lanrender.json` and restart. In local terrain
mode the game draws 10 seconds with the custom terrain engine, then 10 seconds
with stock terrain, and repeats. Each phase writes one line to
`logs/latest.log`, and a cumulative summary follows the stock phase:

```text
A/B timing custom engine: 312 frames, avg 24.10 ms, min 18.00 ms, max 45.20 ms
A/B timing stock terrain: 289 frames, avg 31.25 ms, min 20.10 ms, max 55.30 ms
A/B summary: custom 24.10 ms vs stock 31.25 ms; custom is 7.15 ms lower (22.88% lower) over 312 custom and 289 stock frames
```

The measured value is the gap between the start of one `renderLevel` call and
the next, so it is full frame time. Gaps of 1 second or more are ignored. The
summary is cumulative for the current world. Let it run for several cycles in a
normal scene; the first seconds after world load can be noisy. The custom
phase uses whichever local engine is selected (`arena` by default or
`classic`). `abTiming` works only in local terrain mode (`enabled=false`, both
local toggles true and no Sodium or Embeddium). Otherwise the mod logs a
warning and keeps normal mode. Set `abTiming` back to `false` and restart to
stop it.

## 3. Compatibility with LAN offload

LAN offload (`enabled=true`) still uses the Windows 11 receiver. The custom
terrain renderer is off in that mode because it replaces the same terrain
draw path. The upload pacing and background throttle still run. You do not
need to add or remove any extra mods to switch between local and offload mode.

If another mod installs Sodium or Embeddium, `RemoteEngine` detects it through
NeoForge `ModList` and turns off LanRender's offload and local terrain hooks.
The hooks use `require = 0`, so the game still starts when Sodium overwrites
`renderSectionLayer`. The log shows:

```text
Sodium/Embeddium detected: the external renderer draws terrain; LanRender offload and local terrain hooks are off.
```

The offline package does not install Sodium, Embeddium or support mods.

## 4. Quality

The custom engine keeps vanilla geometry, textures, lightmap, fog, cutout
rules and video settings. It does not lower render distance, resolution,
mipmaps, clouds or particles. The arena vertex rounds positions to 1/128
block (finer than the 1/16 block model grid); the classic path keeps 20 bits
per axis. The upload budget only changes which frame a chunk moves to a region
arena or page; until then that chunk draws with the stock VBO.

## 5. JVM flags

`instance.cfg` gets:

```text
OverrideJavaArgs=true
JvmArgs=-XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=100 -XX:+UnlockExperimentalVMOptions -XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M -XX:G1ReservePercent=15 -XX:InitiatingHeapOccupancyPercent=20 -XX:+DisableExplicitGC
```

Why these flags:

- G1GC is the safest collector for a 4-core laptop. ZGC and Shenandoah use
  more continuous CPU or need more RAM.
- A 30 percent minimum young generation handles Minecraft's short-lived
  render and chunk objects in cheap young collections.
- `InitiatingHeapOccupancyPercent=20` starts background marking earlier to
  avoid long mixed collections.
- `DisableExplicitGC` ignores stray `System.gc()` calls.
- No `-Xms`/`-Xmx` is forced. Set the instance memory in Prism Launcher to a
  value that leaves at least 1 GB free for Lubuntu and the shared GPU. On an
  8 GB laptop, 2-3 GB for Minecraft is a safe starting range; on a 4 GB
  laptop, keep it lower (for example 1.5-2 GB).

## 6. Verification and limits

Checked in the build environment:

- The mod builds with Gradle 9.2.1 and Java 21. Its 27 JUnit tests pass:
  6 classic codec tests, 5 allocator tests, 8 new arena codec and region
  tests, 5 protocol tests and 3 receiver socket tests. The arena engine,
  classic engine, dispatcher and A/B timing code compile.
- `prism-offline` 1.4.0 builds and its Go tests pass.
- The package builder creates the tar without any
  `instance/minecraft/performance-mods/` folder.
- The install scripts were tested against a fake Prism folder in local and
  offload modes.
- The desktop kit builder and the Android APK were rebuilt; the APK signature
  was verified.

Not checked:

- The mod was not launched inside Minecraft in this environment. Mixin
  application, the `renderLevel` frame hooks, A/B timing alternation and log
  summaries, GLSL compilation on the A8 driver, `glCopyBufferSubData` arena
  growth, correct rendering, and real frame times remain unverified on
  hardware. Check `logs/latest.log` on the real client for
  `LanRender custom engine ready`; then look for `Arena terrain engine active`
  for the default engine or `Local terrain renderer active` for `classic`.
- Prism Launcher was not installed or opened in this environment.
- **No frame-drop or frame-rate guarantee.** "Without frame drops" depends on
  the world, render distance, entities, temperature and the Mesa driver. The
  A8-6410 has four weak cores and a shared-memory GPU. The engine removes
  large CPU, memory and driver costs, but it cannot make every scene run at a
  fixed frame rate.
- **Driver check on Lubuntu.** Confirm with `glxinfo -B` that the renderer is
  the AMD Radeon driver, not `llvmpipe` software rendering. Software GL will
  be slow with any engine.
- **Memory.** With `enabled=false`, local terrain mode keeps only a temporary
  compact copy until it is uploaded to GPU memory. The arena engine holds
  16-byte vertices in growable region arenas (up to 16 MiB per region); the
  classic engine holds 20-byte vertices in pages. Lower render distance still
  reduces memory use on an 8 GB laptop.
