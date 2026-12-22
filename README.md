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

What was **not** checked:

- The mod was **not launched inside Minecraft** in this environment. Mixin
  application, in-game rendering, fast-path GL calls, visuals and performance
  are unverified. Run it on the real client and check `logs/latest.log` and the
  screen.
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

## Repository layout

- `mod/` - NeoForge 1.21.1 mod (Java 21, ModDevGradle 2.0.150).
- `receiver/` - Go receiver app, tests, and build scripts.
- `docs/PROTOCOL.md` - TCP wire protocol (version 2).
- `LICENSE` - MIT.

## License

MIT. See [LICENSE](LICENSE).
