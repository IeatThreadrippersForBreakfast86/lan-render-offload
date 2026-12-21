# LAN Render Offload

A Minecraft **1.21.1 NeoForge** client mod that moves render math off the game
PC. Geometry that the client wants to draw is sent over LAN to a small receiver
app on another PC (target: Windows 11). The receiver does the model-view and
projection math, clipping, color modulation, approximate lighting and vertex
assembly, then sends back final vertices. The mod only draws those returned
vertices with vanilla shaders.

The receiver is a dependency-free Go program. It builds as one `.exe` and needs
no installer or runtime.

## Verification status

What was checked in the build environment (Lubuntu VM, no display):

- The NeoForge 21.1.268 / Minecraft 1.21.1 mod builds with Gradle 9.2.1 and
  Java 21 (`CI=true ./gradlew build --no-daemon`).
- Go receiver tests pass (`go test ./...`).
- The compiled mod's Java client classes talk to the compiled Linux receiver
  over a real TCP socket: handshake, ping, geometry draw, second draw on the
  same connection, and wrong-token rejection (5 JUnit tests pass).

What was **not** checked:

- The mod was **not launched inside Minecraft** in this environment. Mixin
  application, in-game rendering, performance and visual output are unverified.
  Run it on the real client and check `logs/latest.log` and the screen.

## Requirements

- Client PC (Lubuntu or other): Minecraft 1.21.1 with NeoForge 21.1.268 or
  newer 1.21.1 build, Java 21.
- Receiver PC (Windows 11 x64): `lanrender-receiver.exe`, built with
  `receiver/build-windows.bat` (Go 1.22+), or a copy supplied with the project.
  Linux is also supported for testing.
- Both PCs on the same LAN. TCP port 25570 by default.

## Quick start

### 1. Start the receiver on Windows 11

Build `lanrender-receiver.exe` with `receiver/build-windows.bat`, or use the
prebuilt copy supplied with the project. Put `lanrender-receiver.exe` and
`run-receiver.bat` in one folder and double-click `run-receiver.bat`, or run:

```bat
lanrender-receiver.exe -listen :25570 -token change-me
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
| `-quiet` | false | Turn off the 5-second statistics lines. |

### 2. Install the mod on the client

1. Install NeoForge 1.21.1 for Minecraft 1.21.1 and start the game once.
2. Put `lanrender-0.1.0.jar` into the instance `mods` folder.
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
| `compression` | `true` | zlib-compress frames larger than 256 bytes. |

## How it works

The mod hooks the shared client render submission path:

- `BufferUploader.draw` / `drawWithShader`: every immediate batch that goes
  through a `RenderType` (blocks, entities, particles, text, GUI, and mods that
  use vanilla buffers), plus simple direct draws such as GUI blits.
- Chunk section layers in `LevelRenderer.renderSectionLayer`: static
  `VertexBuffer` draws for opaque and cutout chunk terrain. The CPU mesh is
  saved at `VertexBuffer.upload` time. Results are cached per matrix, chunk
  offset, color, light and layer key.
- `RenderType` / `CompositeState` / `TextureStateShard`: duck-interface mixins
  read the layer texture so textured draws keep their original texture.
- `RenderSystem._setShaderTexture`: tracks the texture of direct draws.

For each hooked draw, the mod copies the vertex data and sends a `DRAW_REQUEST`
with matrices, chunk offset, viewport, color modulator, sky darken, gamma,
texture name, vertex layout and indices. The receiver:

1. Decodes the vertex format (position, color, UV0, lightmap UV2).
2. Converts the draw mode to triangles (or GL lines for `DEBUG_LINES`).
3. Builds position in world space (chunk positions plus `ChunkOffset`), applies
   `ModelView` and `Projection` in double precision.
4. Clips primitives against the six frustum planes in homogeneous clip space,
   interpolating color and UV.
5. Modulates color by `ColorModulator`, multiplies lightmap by sky darken and
   gamma, converts to sRGB bytes.
6. Returns 24-byte vertices: NDC xyz, UV, RGBA.

The mod then draws the returned buffer on the same GL state that the original
draw set up (blend, depth, cull, scissor), using the vanilla
`position_color` or `position_tex_color` shader with identity matrices and the
original texture. The original stock draw is cancelled. If the link fails and
`failOpen` is true, the stock draw runs unchanged.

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
  path. `DEBUG_LINES` and `DEBUG_LINE_STRIP` are true GL line modes, so they
  are offloaded as GL lines. `LineWidth` other than 1 is not reproduced.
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
- **CPU meshes in RAM.** Static `VertexBuffer` meshes keep a CPU copy for
  offloading, so chunk memory use increases.
- **Synchronous LAN traffic.** Each immediate draw waits for one TCP round
  trip. On a slow or busy link this can be slower than local drawing.
  Performance was not measured. Static chunk results are cached, but a camera
  move changes the matrix key and recomputes them.
- **No encryption.** Traffic is plain TCP with zlib and a plain shared token.
  Use it on a trusted LAN only.
- **Protocol version 1** is not stable yet.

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

The mod jar is written to `mod/build/libs/lanrender-0.1.0.jar`. The JUnit tests
(`CI=true gradle test --no-daemon`) include a live socket test against
`receiver/dist/lanrender-receiver`; build the receiver first or that test is
skipped.

## Repository layout

- `mod/` - NeoForge 1.21.1 mod (Java 21, ModDevGradle 2.0.150).
- `receiver/` - Go receiver app, tests, and build scripts.
- `docs/PROTOCOL.md` - TCP wire protocol.
- `LICENSE` - MIT.

## License

MIT. See [LICENSE](LICENSE).
