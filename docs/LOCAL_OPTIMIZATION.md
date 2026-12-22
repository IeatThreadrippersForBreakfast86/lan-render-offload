# Local terrain rendering optimisation

This document records the research and design behind the local fast path added
to the mod for standalone play on the Lubuntu A8 laptop (`enabled=false`).
Research paths used: **Exa** (search, page contents and highlights),
**Firecrawl** (search and page scrape), GitHub repository search, and web
search of Khronos / Mesa documentation and Minecraft 1.21.1 API references.

> **Custom engine note:** The LanRender mod now contains its own custom local
> engine. The offline package does not install Sodium or support mods. A later
> rewrite added the original **arena engine** as the default: 16-byte vertices,
> one growable GPU arena per region and layer, and one multi-draw call per
> visible region. The 20-byte page design below is now the `classic` fallback
> (`"terrainEngine": "classic"`), simplified with the same primitive allocator
> and array-based frame queue. See
> [`RENDER_ENGINE_REWRITE.md`](RENDER_ENGINE_REWRITE.md) for the new design and
> research notes. Adaptive upload pacing and background throttle from
> [`PERFORMANCE_ENGINE.md`](PERFORMANCE_ENGINE.md) apply to both local engines.
> `RemoteEngine` still detects Sodium or Embeddium if another install adds it,
> and turns the local terrain path and LAN offload hooks off;
> `LevelRendererMixin` injectors use `require = 0` because Sodium overwrites
> `renderSectionLayer`.

## 1. Research findings

| Source | Finding | Effect on this design |
| --- | --- | --- |
| [Sodium rendering engine (DeepWiki)](https://deepwiki.com/CaffeineMC/sodium/3-rendering-engine), [chunk rendering pipeline](https://deepwiki.com/CaffeineMC/sodium/3.1-chunk-rendering-pipeline), [GPU memory management](https://deepwiki.com/CaffeineMC/sodium/3.4-gpu-memory-management) | Sodium cuts terrain CPU and driver cost with compact chunk vertices, region-based shared GPU buffers, multi-draw submission and asynchronous chunk meshing. | Main model for the local fast path: compact vertices, regions, shared index buffer and multi-draw. Async meshing was left out because it touches the vanilla chunk build pipeline and is much higher risk. |
| [Sodium compact chunk vertex format](https://github.com/CaffeineMC/sodium) | Sodium packs a terrain vertex into 20 bytes against vanilla's 32-byte `DefaultVertexFormat.BLOCK` (about 37.5% less data). | New 20-byte vertex layout with quantised position, RGBA8 colour, 16-bit UVs, 8-bit block/sky light and an 8-bit section index. |
| [Sodium PR #2421](https://github.com/CaffeineMC/sodium-fabric/pull/2421) | Combining adjacent chunk draws into fewer draw commands gave large but highly variable FPS gains (GPU and driver dependent). | Draw chunks through one `glMultiDrawElementsBaseVertex` per region page. No FPS number is claimed for the A8. |
| [Sodium issue #3149](https://github.com/CaffeineMC/sodium/issues/3149) | Greedy meshing needs per-vertex attributes removed or moved into textures; it is not practical while keeping the vanilla shader attribute path. | Greedy meshing is not used. The mod keeps vanilla face geometry and only changes storage and submission. |
| [ImmediatelyFast](https://github.com/raphimc/immediatelyfast) | Batching immediate-mode draws and efficient buffer uploads reduce overhead; `glBufferSubData` versus `glBufferData` is driver-dependent. | Immediate draws stay vanilla in local mode. Compact chunk pages upload once per new/changed mesh with `glBufferSubData`; the stock upload path is unchanged so no blind buffer-usage switch is made. |
| [Mojira MC-295893](https://mojira.dev/MC-295893) | `glBufferSubData` can flush the pipeline on some drivers. | Uploads happen only when a chunk mesh is built or rebuilt, never per frame, and the stock path remains available if a driver misbehaves. |
| [Mecurizer](https://github.com/ModderZellior/Mecurizer) | Low-end tuning (chunk builder/upload settings and merging identical faces) cut triangles by 23-31% and gave about +18% FPS on Intel UHD 630; it helps weak GPUs most. | Supports targeting the low-end laptop and confirms geometry reduction matters there. Triangle merging was not adopted because it changes the vanilla vertex/UV layout (see Sodium #3149). |
| [Mesa buffer mapping notes](https://docs.mesa3d.org/gallium/buffermapping.html) | Interleaved `glBufferSubData` can stall a non-blitting driver unless storage is reallocated or valid ranges are tracked. | The arena engine uploads into free ranges of a pre-sized buffer and grows by copying on the GPU; classic pages use `glBufferSubData` per changed chunk only. |
| [OpenGL Wiki: Vertex Rendering](https://wikis.khronos.org/opengl/Vertex_Rendering), [Sodium PR #2421](https://github.com/CaffeineMC/sodium-fabric/pull/2421) | Multi-draw cuts CPU and driver overhead; gains depend on scene, GPU and driver. | One shared index buffer and one multi-draw call per region (arena) or page (classic). No FPS figure is claimed. |

## 2. Local fast path

Enabled when LAN offload is off (no receiver host or `enabled=false`) and both
`localOptimizations` and `localTerrainBatching` are true. It replaces the stock
per-section `VertexBuffer.bind()` + shader uniform update + draw only for the
vanilla terrain layers `solid`, `cutout` and `cutout_mipped`. Translucent and
all other layers stay on the stock path.

### Arena engine (default)

The default `"terrainEngine": "arena"` path lives in
`dev.lanrender.client.arena`:

- Vertices are packed into four 32-bit words (16 bytes): 12 bits per position
  axis at 1/128 block steps over [-8, 24], RGBA8 colour, 16-bit UVs, 8-bit
  block and sky light, and an 8-bit section index in byte 7. The vertex has
  four attributes instead of five.
- Each 8 x 4 x 8 region and layer owns one VBO and one VAO. A new arena starts
  at 16,384 vertices (256 KiB) and doubles by a GPU copy when a chunk does not
  fit, up to 1,048,576 vertices (16 MiB per region). One shared quad index
  buffer serves every region.
- All visible chunks in a region draw with one `glMultiDrawElementsBaseVertex`
  call. A primitive first-fit allocator keeps sorted free ranges and merges
  neighbours on release and growth.
- Visible chunks are grouped per region with an intrusive linked list and a
  reusable array queue. No per-frame set or per-page list is created.

The rest of this section describes the classic 20-byte page engine, which is
still available with `"terrainEngine": "classic"`. It uses the same allocator,
array queue and linked-list frame path.

### Classic engine compact vertices (20 bytes)

Five little-endian 32-bit words per vertex:

| Word | Contents |
| --- | --- |
| 0 | position high bits: `x>>10`, `y>>10`, `z>>10` (10 bits each) |
| 1 | position low bits: `x&1023`, `y&1023`, `z&1023` (10 bits each) |
| 2 | RGBA vertex colour (4 x uint8) |
| 3 | UV0 (u uint16, v uint16) |
| 4 | block light uint8, sky light uint8, section index uint8, 8 reserved bits |

Position is quantised over [-8, 24] blocks with 20 bits per axis, which covers
a 16x16x16 chunk section plus small model overhangs. The local GLSL 150 vertex
shader decodes the words, adds the section offset and one `RegionOrigin`
uniform, then reproduces the vanilla terrain vertex shader: `ModelViewMat`,
`ProjMat`, `FogShape` fog distance, lightmap sampling from `Sampler2`, colour
modulation and UV0. The fragment shader matches vanilla `linear_fog` and the
three alpha cutoffs: none for solid, `0.1` for cutout, `0.5` for cutout_mipped.

### Classic pages and multi-draw

- Sections are grouped into 8 x 4 x 8 section regions (128 x 64 x 128 blocks).
  One region origin uniform replaces the per-chunk `ChunkOffset` update.
- Each region/layer owns shared GPU pages. Normal pages hold 8192 vertices
  (160 KiB) so sparse regions do not reserve large empty buffers; chunks larger
  than 8192 vertices get a right-sized page up to the 65,536-vertex quad limit.
- Pages are allocated lazily with a free-range list and coalescing. A page and
  its VBO/VAO are deleted when its last chunk is released, and all pages are
  released on world join/leave.
- One shared quad index buffer (same triangle order and winding as vanilla's
  `sharedSequentialQuad`) is attached to every page VAO. Each page draws all
  its queued chunks with one `GL32.glMultiDrawElementsBaseVertex` call using
  vertex counts and base-vertex offsets.

### Fallback and safety

- If Sodium or Embeddium is installed, `RemoteEngine` disables this path and
  the LAN offload hooks; the external renderer draws terrain. If neither mod
  is present, this compact terrain path runs as designed.
- Vanilla still receives the normal `VertexBuffer.upload`; the compact copy is
  additive. If a chunk is not a QUADS mesh without explicit indices, has an
  unexpected vertex layout, is too large, or page allocation fails, that chunk
  is drawn immediately with the stock path.
- If shader compile/link or the compact draw fails, queued chunks not yet
  drawn for the layer are replayed with the stock shader and VBO. A shader
  failure disables retries for the session and logs once per 10 seconds.
- The current GL program, VAO and active texture unit are saved and restored
  around the compact draw, so vanilla shader state stays consistent.

### Hot-path overhead removed in local mode

- `RemoteEngine` keeps volatile copies of the config values read on the render
  thread (`isEnabled`, `failOpen`, `responseCompression`,
  `immediateMinVertices`, local terrain flag). These checks no longer take the
  engine lock on every chunk bind and immediate draw.
- `RenderSystem._setShaderTexture` texture tracking and immediate-draw offload
  checks are skipped when offload is disabled.
- Static chunk snapshots are not captured at all when offload is off and local
  terrain optimisations are off.
- In local terrain mode, `VertexBuffer.upload` packs the BLOCK mesh straight
  into a compact array and does not create a `MeshSnapshot` (no 32-byte copy,
  protocol element list or index copy). The arena engine uses the 16-byte
  `ArenaVertexCodec`; the classic engine uses the 20-byte
  `TerrainVertexCodec.compressBlock`. The compact array is released after the
  chunk is uploaded to GPU memory.
- Cached chunk draws look up `ChunkEntry` by buffer, revision, layer and section
  coordinates. A `RegionKey` is created only for a new or changed mesh, never
  per chunk per frame.
- The translucent-layer check (`toString().toLowerCase()`) is computed once per
  layer instead of once per chunk draw, and the render-type stack uses a small
  array instead of allocating an `Optional` per layer.
- Vanilla chunk generation and meshing are not changed or skipped. Only the
  mod-side upload and draw hooks are lighter.

## 3. Configuration

`config/lanrender.json`:

```json
{
  "enabled": false,
  "localOptimizations": true,
  "localTerrainBatching": true,
  "terrainEngine": "arena",
  "backgroundThrottle": true,
  "adaptiveUploadBudget": true,
  "uploadBudgetKiB": 2048
}
```

- `localOptimizations`: master switch for the local fast path.
- `localTerrainBatching`: enables the compact region/multi-draw terrain path.
- `terrainEngine`: `"arena"` (default, 16-byte growable arenas) or
  `"classic"` (simplified 20-byte pages). The installers do not write this
  key; a missing key uses `"arena"`.
- `backgroundThrottle`: pauses world drawing while the window has no focus.
- `adaptiveUploadBudget`: shrinks the upload budget when frames get slow.
- `uploadBudgetKiB`: fast-frame upload budget for compact terrain pages.
- `abTiming` (default `false`): alternate 10 s of custom terrain and 10 s of
  stock terrain, then log frame times. See
  [`PERFORMANCE_ENGINE.md`](PERFORMANCE_ENGINE.md).
- Set `localOptimizations` or `localTerrainBatching` to `false` to return to
  pure stock local rendering.
- Restart the game after changing the config. A new version of
  `lanrender-0.2.0.jar` can replace the old jar in the Prism instance
  `minecraft/mods` folder.

## 4. Verification

Checked in the build environment:

- `gradle cleanTest test build` succeeds with Java 21 and all 27 JUnit tests
  pass: 6 classic `TerrainVertexCodecTest` tests, 5 `ArenaAllocatorTest` tests
  (first fit, coalescing, growth, invalid release), 8 new
  `ArenaVertexCodecTest` tests (16-byte word layout, position precision, UV and
  light clamping, rejection rules, region wrapping), 5 protocol tests and 3
  receiver socket tests. Existing protocol and receiver tests also pass.
- The shader logic was checked against the vanilla 1.21.1 shader sources
  (`rendertype_solid.vsh`, `rendertype_solid.fsh`, `rendertype_cutout.fsh`,
  `rendertype_cutout_mipped.fsh`, `fog.glsl`, `light.glsl`) and the shared quad
  index generator in `RenderSystem`.

Not checked:

- The mod was not run inside a Minecraft client here. GLSL compilation on the
  A8 driver, `glCopyBufferSubData` arena growth, mixin application, rendered
  visuals, alpha cutout, fog and real frame rate remain unverified on hardware.
