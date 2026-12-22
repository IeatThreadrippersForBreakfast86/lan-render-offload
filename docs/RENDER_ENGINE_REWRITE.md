# Render engine rewrite: arena engine and simpler classic path

This document records the research, the redesign of the old local terrain
renderer and the new arena terrain engine in `lanrender-0.2.0.jar`.

The work used four research paths:

- Exa search and page highlights for the Sodium rendering pipeline, compact
  vertex format, GPU memory management and Mesa buffer mapping notes.
- Firecrawl search and a DeepWiki scrape for Sodium renderer architecture and
  buffer arena management.
- GitHub repository search for Minecraft rendering projects (CaffeineMC/sodium,
  MCRcortex/nvidium, FiniteReality/embeddium).
- Web search and Khronos / Mesa documentation for multi-draw and buffer
  mapping rules, plus Minecraft 1.21.1 `LevelRenderer` API references.

**No code was copied from those projects.** The sources gave ideas only: small
vertices, regions with shared GPU storage, fewer draw commands and a simpler
frame path. The 16-byte layout, the growable arena, the allocator, the queue
and the GLSL shaders in `mod/src/main/java/dev/lanrender/client/arena/` are new
code written for this mod.

## 1. What the research suggested

| Finding | Design response |
| --- | --- |
| Smaller vertices lower CPU memory use and GPU bandwidth. Sodium uses a 20-byte compact vertex against vanilla 32-byte BLOCK vertices. | Keep the 20-byte format as the classic fallback and design a new 16-byte format for the arena engine. |
| Grouping sections into regions and sharing index data reduces driver work. Sodium uses 8 x 4 x 8 section regions and shared arenas. | Use 8 x 4 x 8 regions with one growable vertex buffer and one VAO per region and layer. |
| Combining adjacent draws into fewer commands helps most when CPU or driver overhead is the limit. Sodium PR #2421 reports large but hardware-dependent gains. | Draw all visible chunks of a region with one `glMultiDrawElementsBaseVertex` call. No FPS number is claimed for the A8. |
| Mesa notes say interleaved `glBufferSubData` can stall a non-blitting driver unless storage is reallocated or managed in separate ranges. | Uploads go into allocated free ranges of a pre-sized buffer, only when a chunk mesh is new or changed. Growth allocates a new buffer and copies on the GPU instead of uploading the whole arena again. |
| Greedy meshing conflicts with vanilla per-vertex attributes and UV/light rules (Sodium issue #3149). | Do not change geometry or the vanilla chunk meshing pipeline. Only pack, store and submit the finished mesh. |
| Asynchronous meshing gives large gains but replaces the vanilla chunk build pipeline (Sodium, Nvidium). | Not used. It is high risk for a small standalone mod and would change world update timing. Translucent sorting also stays vanilla. |

## 2. Problems in the old local engine

The classic `LocalTerrainRenderer` already reduced draw calls, but its frame
path had extra work:

- Fixed 8192-vertex pages split a dense region into several pages. Each page
  needed another VAO bind, another region-origin uniform update and another
  multi-draw call.
- Every layer built a `LinkedHashSet<Page>` and an `ArrayList<ChunkEntry>` for
  each touched page, then cleared both after the layer.
- `Page.allocate` created a new `int[]` for every split or released range, and
  `allocate` created an `Allocation` record for every new chunk mesh.
- The vertex format used 20 bytes and five vertex attributes.

## 3. New arena engine

The arena engine lives in `dev.lanrender.client.arena`. It is the default local
terrain engine (`"terrainEngine": "arena"`).

### 3.1 Sixteen-byte vertex

Each vertex is four little-endian 32-bit words:

| Word | Bits | Contents |
| --- | --- | --- |
| 0 | `0..11` | x position, 12 bits |
| 0 | `12..23` | y position, 12 bits |
| 0 | `24..31` | z position low 8 bits |
| 1 | `0..3` | z position high 4 bits |
| 1 | `4..11` | block light, 8 bits |
| 1 | `12..19` | sky light, 8 bits |
| 1 | `24..31` | section index, 8 bits (byte 7 of the vertex) |
| 2 | `0..31` | RGBA colour bytes |
| 3 | `0..15` | u texture coordinate, 16 bits |
| 3 | `16..31` | v texture coordinate, 16 bits |

Positions cover [-8, 24] blocks with steps of 1/128 block. This is finer than
the 1/16 block model grid, so normal block geometry maps back without a visible
shift. Other geometry is rounded to 1/128 block. The old classic format used
20 bits per axis; it stays available as the fallback.

The vertex is 16 bytes against 20 bytes in the classic engine and 32 bytes in
vanilla BLOCK format:

| Format | Bytes per vertex | Attributes | Relative size |
| --- | --- | --- | --- |
| Vanilla BLOCK | 32 | position, colour, UV0, UV2, normal | 100% |
| Classic page engine | 20 | 5 integer attributes | 62.5% |
| Arena engine | 16 | 4 integer attributes | 50% |

The arena vertex shader unpacks the four words, adds the section offset and
one region origin uniform, and then uses the same matrices, fog shape, lightmap
sampling, colour modulation and alpha cutoffs as the classic and vanilla
terrain shaders.

### 3.2 One growable arena per region and layer

- Sections are grouped in 8 x 4 x 8 regions (128 x 64 x 128 blocks).
- Each region and layer owns one VBO and one VAO. A new arena starts with
  16,384 vertices (256 KiB) or the size of the first chunk if it is larger.
- If a chunk does not fit, the VBO doubles in size (or grows enough for that
  chunk) up to a safety cap of 1,048,576 vertices (16 MiB per region). The old
  contents are copied on the GPU with `glCopyBufferSubData`, the VAO is pointed
  at the new VBO, and the old VBO is deleted. The CPU does not keep a copy of
  the arena.
- The shared quad index buffer is attached to every region VAO. One
  `glMultiDrawElementsBaseVertex` call draws every visible chunk in the region.
- The `ArenaAllocator` keeps sorted free ranges in primitive arrays. Adjacent
  ranges merge on release and on growth.

### 3.3 Frame path cleanup

- Each chunk stores its region entry. A cached visible chunk only appends to
  an intrusive linked list for its region.
- The queue of visible entries and the list of touched regions are reusable
  arrays, not per-frame sets or lists.
- No `RegionKey` is created for a cached chunk.
- The classic engine now uses the same primitive allocator and the same
  intrusive-list frame path for 8192-vertex pages. This removes the
  `LinkedHashSet`, per-page entry lists, range arrays and `Allocation` records
  from the old code.

### 3.4 Fallback and safety

- Only `solid`, `cutout` and `cutout_mipped` QUADS meshes without explicit
  indices are used. Other meshes and layers keep the stock draw.
- If the per-frame upload budget is used up, the chunk stays on its stock VBO
  until a later frame has room.
- If allocation fails, the chunk is drawn with the stock path.
- If shader compile/link or a draw fails, queued chunks not yet drawn for
  that layer are replayed with the stock shader and VBO. A shader failure
  turns the arena engine off for the session and logs a warning once per
  10 seconds. Chunks already uploaded to an arena draw with the stock VBO
  after that until they are rebuilt, and new uploads use the classic engine
  when `terrainEngine` is `"arena"`. If the arena `next` path is unavailable,
  the classic engine handles new uploads and old chunks stay on stock draws.
- The current GL program, VAO and active texture unit are saved and restored
  around the arena draw.
- Vanilla still receives its normal `VertexBuffer.upload`; the compact copy is
  additive. Vanilla chunk generation and meshing are not changed.

## 4. Configuration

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

- `terrainEngine`: `"arena"` (default) uses the new 16-byte growable arena
  engine. `"classic"` uses the simplified 20-byte page engine. Other values
  fall back to `"arena"`.
- Missing config keys take their defaults. The installers do not write
  `terrainEngine`, so an existing or new config uses `"arena"` after the mod
  first loads it unless the user adds `"terrainEngine": "classic"`.
- Restart the game after changing this key.
- `abTiming` compares whichever local engine is selected against stock terrain.
- If the arena engine logs a shader failure, set `"terrainEngine": "classic"`
  and restart to use the old path again.

## 5. Verification and limits

Checked in the build environment:

- `gradle cleanTest test build` passes with Java 21.
- 27 JUnit tests pass: 6 classic `TerrainVertexCodecTest` tests, 5
  `ArenaAllocatorTest` tests (first fit, coalescing, growth, invalid release),
  8 new arena codec and region tests (16-byte word layout, position precision,
  UV/light clamping, rejection rules, region wrapping), 5 protocol tests and 3
  receiver socket tests.
- The mod jar was rebuilt. The APK was rebuilt and its embedded jar hash was
  checked against the release jar.

Not checked:

- The mod was not launched inside Minecraft in this environment. The arena
  shader on the A8 Mesa driver, `glCopyBufferSubData` growth, mixin
  application, rendered visuals and frame times remain unverified on hardware.
- **No speedup or frame-rate guarantee.** The new format and draw path remove
  bytes and driver work, but no FPS was measured on an A8-6410. World, render
  distance, entities, temperature and driver still set the result.
- The full research notes and older classic design are in
  [`LOCAL_OPTIMIZATION.md`](LOCAL_OPTIMIZATION.md) and
  [`PERFORMANCE_ENGINE.md`](PERFORMANCE_ENGINE.md).
