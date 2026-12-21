# LAN Render Offload protocol (version 1)

This document describes the TCP protocol between the Minecraft mod
(`dev.lanrender.protocol.Protocol` / `Frames`) and the Go receiver
(`receiver/protocol.go`). Both sides implement the same version number (`1`).

## Transport

- TCP, one connection per Minecraft client, default port 25570.
- The client sends `HELLO` first; the receiver answers `WELCOME`.
- After a successful handshake, the client sends `DRAW_REQUEST` and `PING`
  messages and the receiver answers with `DRAW_RESPONSE` and `PONG`.
- Requests are strictly sequential: one request is in flight at a time.
- No TLS or encryption. Use on a trusted LAN with a non-empty token.

## Frame format

Every message is one frame. All integers in the frame header and in protocol
payloads are **big-endian**, except vertex/index data blobs and output vertices,
which use **little-endian** (same bytes as the GPU buffers).

| Offset | Size | Field |
| --- | --- | --- |
| 0 | 4 | `totalLength`: frame length including the 10-byte header, unsigned |
| 4 | 1 | `type`: message type |
| 5 | 1 | `flags`: bit 0 set means zlib-compressed payload |
| 6 | 4 | `uncompressedLength`: payload size before compression |
| 10 | `totalLength - 6` | payload (compressed when `flags & 1`) |

Compression is zlib with the default/best-speed level. The sender compresses
only when the payload is at least 256 bytes and compression makes it smaller.
The reader rejects frames over 160 MiB, unknown flag bits, malformed
decompression, and compressed payloads whose size does not match
`uncompressedLength`.

Strings are encoded as an `int32` byte length followed by UTF-8 bytes.

## Message types

| Type | Name | Direction |
| --- | --- | --- |
| 1 | `HELLO` | client -> receiver |
| 2 | `WELCOME` | receiver -> client |
| 3 | `DRAW_REQUEST` | client -> receiver |
| 4 | `DRAW_RESPONSE` | receiver -> client |
| 5 | `PING` | client -> receiver |
| 6 | `PONG` | receiver -> client |

### HELLO payload

| Field | Type |
| --- | --- |
| `version` | `int32` (1) |
| `token` | string |
| `clientName` | string |

### WELCOME payload

| Field | Type |
| --- | --- |
| `status` | `uint8`: 0 = OK, 1 = authentication failed, 2 = version mismatch |
| `message` | string |

After a failed welcome the receiver closes the connection.

### PING / PONG payload

8 bytes, a nonce. The receiver echoes the same 8 bytes in `PONG` without
interpreting them.

### DRAW_REQUEST payload

| Field | Type | Meaning |
| --- | --- | --- |
| `drawId` | `int64` | Set by the client, echoed in the response |
| `flags` | `int32` | Reserved, 0 |
| `viewportWidth`, `viewportHeight` | `int32` | Framebuffer size used for line direction and offsets |
| `skyDarken` | `float32` | World sky darken, 0..1 |
| `gamma` | `float32` | Client gamma option value |
| `colorModulator` | 4 x `float32` | `RenderSystem.getShaderColor()` |
| `modelView` | 16 x `float32` | Column-major model-view matrix |
| `projection` | 16 x `float32` | Column-major projection matrix |
| `chunkOffsetX/Y/Z` | `float32` | `ChunkOffset` uniform for chunk sections, else 0 |
| `texture` | string | Resource location, or empty |
| `renderType` | string | Render layer name for diagnostics, may be empty |
| `primitiveMode` | string | Vertex format draw mode (see below) |
| `indexMode` | string | `NONE`, `SHORT`, or `INT` |
| `vertexCount` | `int32` | Number of vertices in the vertex blob |
| `vertexStride` | `int32` | Bytes per vertex, 1..512 |
| `explicitIndexCount` | `int32` | Number of indices when an index blob follows |
| `elementCount` | `int32` | Number of vertex elements, 0..32 |
| `elements` | `elementCount` x 5 bytes | Vertex format elements |
| `vertexDataLength` | `int32` | Byte length of the vertex blob |
| `vertexData` | bytes | Tightly packed vertices, little-endian components |
| `indexDataLength` | `int32` | Byte length of the index blob, 0 when no explicit indices |
| `indexData` | bytes | Indices, little-endian `uint16` or `uint32` |

Element record (5 bytes):

| Offset | Field | Meaning |
| --- | --- | --- |
| 0 | `offset` | Byte offset in the vertex (`uint8`) |
| 1 | `type` | 0 FLOAT, 1 UBYTE, 2 BYTE, 3 USHORT, 4 SHORT, 5 UINT, 6 INT |
| 2 | `usage` | 0 POSITION, 1 NORMAL, 2 COLOR, 3 UV, 4 GENERIC |
| 3 | `uvIndex` | UV set index (0 = texture, 1 = overlay, 2 = lightmap) |
| 4 | `count` | Component count |

Only the first position element, the first color element, UV0 and UV2
(lightmap) are used by version 1. Normal and generic elements are ignored.

#### Primitive modes

The client sends the Minecraft `VertexFormat.Mode` name. The receiver accepts:

- `TRIANGLES`: each 3 vertices form a triangle.
- `TRIANGLE_STRIP`: consecutive triangles with alternating winding, as GL.
- `TRIANGLE_FAN`: first vertex plus consecutive pairs.
- `QUADS`: each 4 vertices expand to triangles `(0,1,2)` and `(0,2,3)`.
- `LINES`: in 1.21.1 this is a triangle mode with four vertices per line
  (expanded by the line shader). The receiver treats each 4-vertex group like a
  quad. The client currently keeps these draws on the stock path.
- `LINE_STRIP`: treated as a triangle strip, matching the 1.21.1 GL mode. The
  client currently keeps these draws on the stock path.
- `DEBUG_LINES`: GL lines, 2 vertices per segment; output mode is GL lines.
- `DEBUG_LINE_STRIP`: GL line strip; output mode is GL lines.

When an explicit index blob is present, its indices select vertices. For
`TRIANGLES`, `QUADS`, `LINES` and `DEBUG_LINES`, the indices are already in
final triangle/line-list order (no fan/strip conversion). For
`TRIANGLE_STRIP`, `TRIANGLE_FAN`, `LINE_STRIP` and `DEBUG_LINE_STRIP`, the
index sequence is treated as a strip/fan. When no index blob is present,
vertices are consumed in sequential order: 3 per triangle, 4 per quad, 2 per
line, and strip/fan rules for the others.

### DRAW_RESPONSE payload

| Field | Type | Meaning |
| --- | --- | --- |
| `drawId` | `int64` | Echo of the request id |
| `error` | `uint8` | 0 = success, nonzero = error |
| `outputMode` | `uint8` | 0 = GL triangles, 1 = GL lines |
| `vertexCount` | `int32` | Number of output vertices |
| `vertexDataLength` | `int32` | Must equal `vertexCount * 24` on success |
| `vertexData` | bytes | Output vertices |
| `message` | string | Empty on success, error text otherwise |

Output vertex record, 24 bytes, little-endian:

| Offset | Size | Field |
| --- | --- | --- |
| 0 | 4 | `x` float32, NDC |
| 4 | 4 | `y` float32, NDC |
| 8 | 4 | `z` float32, NDC |
| 12 | 4 | `u` float32 |
| 16 | 4 | `v` float32 |
| 20 | 1 | `r` uint8 |
| 21 | 1 | `g` uint8 |
| 22 | 1 | `b` uint8 |
| 23 | 1 | `a` uint8 |

Clipped primitives generate new vertices. Vertices outside the clip volume are
removed. The client draws the result with GL triangles or GL lines. It does not
re-apply viewport, projection or fog.

## Processing steps in the receiver

1. Validate lengths, element count, stride and vertex count.
2. Convert input to clip-space vertices: `Projection * ModelView * (Position +
   ChunkOffset)` in double precision.
3. Clip each primitive against the six planes `-w <= x,y,z <= w`, interpolating
   `w`, UV and RGBA.
4. For surviving vertices, divide by `w` to get NDC.
5. Color: normalized vertex color times `colorModulator`. Lightmap: UV2
   normalized, multiplied by sky darken and gamma brightness, clamped to
   `[0,1]`. The two are multiplied and converted to sRGB bytes. Output alpha is
   vertex alpha times `colorModulator.a`.
6. Pack 24-byte output records.

Positions use world/camera-relative coordinates exactly as supplied. The
receiver does not use `texture`, `renderType` or `flags`; they are metadata.
