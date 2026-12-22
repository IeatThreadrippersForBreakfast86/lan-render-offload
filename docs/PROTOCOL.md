# LAN Render Offload protocol (version 2)

This document describes the TCP protocol between the Minecraft mod
(`dev.lanrender.protocol.Protocol` / `Frames`) and the Go receiver
(`receiver/protocol.go`). Both sides implement the same version number (`2`).

## Transport

- TCP, one connection per Minecraft client, default port 25570.
- The client sends `HELLO` first; the receiver answers `WELCOME`.
- After a successful handshake, the client sends `DRAW_REQUEST`,
  `DRAW_BATCH_REQUEST` and `PING` messages. The receiver answers with
  `DRAW_RESPONSE`, `DRAW_BATCH_RESPONSE` and `PONG`.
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

Compression is zlib with the best-speed level. The sender compresses only when
the payload is at least 256 bytes and compression makes it smaller. The reader
rejects frames over 160 MiB, unknown flag bits, malformed decompression, and
compressed payloads whose size does not match `uncompressedLength`.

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
| 7 | `DRAW_BATCH_REQUEST` | client -> receiver |
| 8 | `DRAW_BATCH_RESPONSE` | receiver -> client |

### HELLO payload

| Field | Type |
| --- | --- |
| `version` | `int32` (2) |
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

## Flags

### Request flags (`DrawRequest.flags`, `BatchRequest.flags`)

| Bit | Value | Name | Meaning |
| --- | --- | --- | --- |
| 0 | 1 | `FLAG_OUTPUT_UNTEXTURED` | Batch response uses 16-byte untextured output records. Single `DRAW_REQUEST` always returns 24-byte records. |
| 1 | 2 | `FLAG_RESPONSE_UNCOMPRESSED` | Send the matching response frame without zlib compression. |

### Batch entry flags (`BatchEntry.flags`)

| Bit | Value | Name | Meaning |
| --- | --- | --- | --- |
| 0 | 1 | `FLAG_BATCH_ENTRY_INLINE` | Inline mesh body follows the entry header. When clear, the entry only references a cached mesh by id and revision. |

Other bits are reserved and must be zero.

## Mesh body

A mesh body appears in a single `DRAW_REQUEST` (after its header, unconditionally)
and in a `DRAW_BATCH_REQUEST` entry when `FLAG_BATCH_ENTRY_INLINE` is set.

| Field | Type | Meaning |
| --- | --- | --- |
| `primitiveMode` | string | Vertex format draw mode (see below) |
| `indexMode` | string | `NONE`, `SHORT`, or `INT` |
| `vertexCount` | `int32` | Number of vertices in the vertex blob |
| `vertexStride` | `int32` | Bytes per vertex, 1..512 |
| `explicitIndexCount` | `int32` | Number of indices when an index blob follows |
| `elementCount` | `int32` | Number of vertex elements, 0..32 |
| `elements` | `elementCount` x 5 bytes | Vertex format elements |
| `vertexDataLength` | `int32` | Byte length of the vertex blob (up to 96 MiB in a single request, 32 MiB per batch entry) |
| `vertexData` | bytes | Tightly packed vertices, little-endian components |
| `indexDataLength` | `int32` | Byte length of the index blob, 0 when no explicit indices (up to 32 MiB single, 16 MiB per batch entry) |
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
(lightmap) are used by version 2. Normal and generic elements are ignored.

### Primitive modes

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

## DRAW_REQUEST payload

| Field | Type | Meaning |
| --- | --- | --- |
| `drawId` | `int64` | Set by the client, echoed in the response |
| `flags` | `int32` | Request flags (bit 1 only; single draws always return 24-byte records) |
| `viewportWidth`, `viewportHeight` | `int32` | Framebuffer size used for line direction and offsets |
| `skyDarken` | `float32` | World sky darken, 0..1 |
| `gamma` | `float32` | Client gamma option value |
| `colorModulator` | 4 x `float32` | `RenderSystem.getShaderColor()` |
| `modelView` | 16 x `float32` | Column-major model-view matrix |
| `projection` | 16 x `float32` | Column-major projection matrix |
| `chunkOffsetX/Y/Z` | `float32` | `ChunkOffset` uniform for chunk sections, else 0 |
| `texture` | string | Resource location, or empty |
| `renderType` | string | Render layer name for diagnostics, may be empty |
| mesh body | variable | Primitive mode, indices, elements, vertex/index blobs (see above) |

`DRAW_REQUEST` is used for immediate-mode draws above the client threshold.
It is stateless and does not touch the mesh cache.

## DRAW_RESPONSE payload

| Field | Type | Meaning |
| --- | --- | --- |
| `drawId` | `int64` | Echo of the request id |
| `error` | `uint8` | 0 = success, nonzero = error |
| `outputMode` | `uint8` | 0 = GL triangles, 1 = GL lines |
| `recordBytes` | `uint8` | 24 or 16 |
| `vertexCount` | `int32` | Number of output vertices |
| `vertexDataLength` | `int32` | Must equal `vertexCount * recordBytes` on success |
| `vertexData` | bytes | Output vertices |
| `message` | string | Empty on success, error text otherwise |

Output vertex record, 24 bytes (textured; matches `POSITION_TEX_COLOR`),
little-endian:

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

Output vertex record, 16 bytes (untextured batch output; matches
`POSITION_COLOR`), little-endian:

| Offset | Size | Field |
| --- | --- | --- |
| 0 | 4 | `x` float32, NDC |
| 4 | 4 | `y` float32, NDC |
| 8 | 4 | `z` float32, NDC |
| 12 | 1 | `r` uint8 |
| 13 | 1 | `g` uint8 |
| 14 | 1 | `b` uint8 |
| 15 | 1 | `a` uint8 |

Clipped primitives generate new vertices. Vertices outside the clip volume are
removed. The client draws the result with GL triangles or GL lines. It does not
re-apply viewport, projection or fog.

## DRAW_BATCH_REQUEST payload

Draws many cached chunk meshes with one shared view state (one call per chunk
terrain render layer). All fields before `entryCount` are the same as
`DRAW_REQUEST`, except `chunkOffset` is per entry and each entry carries its own
mesh reference:

| Field | Type | Meaning |
| --- | --- | --- |
| `drawId` | `int64` | Echoed in the response |
| `flags` | `int32` | Request flags (bit 0 compact output, bit 1 uncompressed response) |
| `viewportWidth`, `viewportHeight` | `int32` | Framebuffer size |
| `skyDarken` | `float32` | World sky darken, 0..1 |
| `gamma` | `float32` | Client gamma option value |
| `colorModulator` | 4 x `float32` | `RenderSystem.getShaderColor()` |
| `modelView` | 16 x `float32` | Column-major model-view matrix for the layer |
| `projection` | 16 x `float32` | Column-major projection matrix for the layer |
| `texture` | string | Layer texture resource location, or empty |
| `renderType` | string | Layer name for diagnostics, may be empty |
| `entryCount` | `int32` | Number of entries, 0..100000 |
| `entries` | `entryCount` x variable | Entries in draw order (see below) |

Each entry starts with:

| Field | Type | Meaning |
| --- | --- | --- |
| `meshId` | `int64` | Stable id of the client `VertexBuffer` (nonzero) |
| `meshRevision` | `int32` | Increases on each static mesh upload |
| `flags` | `int32` | Batch entry flags (bit 0 = inline mesh body follows) |
| `chunkOffsetX/Y/Z` | `float32` | Section origin minus camera position |
| mesh body | optional | Present only when bit 0 of `flags` is set |

The client sets the inline flag when its last acknowledged epoch differs from
the current connection epoch, or when its last acknowledged revision differs
from the current buffer revision. In normal frames most entries carry only
`meshId`, `meshRevision`, `flags` and `chunkOffset` (28 bytes).

The receiver mesh cache is **per connection** and is discarded when the
connection closes. The client connection epoch increases on each successful
connect, so after a reconnect the client sends inline meshes again. When the
receiver receives an inline entry, it parses the mesh, stores it under
`meshId` with `meshRevision` (replacing an older revision), and uses it for
that entry. A non-inline entry with an unknown `meshId` or a different
revision produces status 1 (`mesh missing`).

## DRAW_BATCH_RESPONSE payload

| Field | Type | Meaning |
| --- | --- | --- |
| `drawId` | `int64` | Echo of request id |
| `error` | `uint8` | 0 = success, nonzero = global error |
| `message` | string | Global error text, empty on success |
| `recordBytes` | `uint8` | 24 (textured) or 16 (compact untextured) |
| `entryCount` | `int32` | Must equal request entry count on success, 0..100000 |
| `entries` | `entryCount` x variable | Per-entry result, same order as request |
| `vertexDataLength` | `int32` | Byte length of combined vertex buffer |
| `vertexData` | bytes | Combined output vertices for all entries with status 0 |

Per-entry result:

| Field | Type | Meaning |
| --- | --- | --- |
| `status` | `uint8` | 0 = OK, 1 = mesh missing / revision mismatch, 2 = entry error |
| `vertexStart` | `int32` | First vertex index in the combined buffer (status 0 only) |
| `vertexCount` | `int32` | Number of vertices for this entry (0 when culled or not status 0) |
| `message` | string | Entry error text, empty otherwise |

On success, every entry's range must fit inside
`vertexDataLength / recordBytes`. Entries are appended in request order, so
drawing the whole combined buffer with one GL triangles call preserves the
original chunk triangle order. The client replays only entries with nonzero
status on the local GPU (when `failOpen` is true) and clears their uploaded
marker so missing meshes are uploaded again in the next batch. When `error` is
nonzero the client treats the whole batch as failed and replays all chunks
locally.

## Receiver processing

For each batch entry:

1. If inline data is present, validate and parse the layout, vertices and
   indices into cached vertex records and bounds. Store the mesh in the
   per-connection cache (bounded by the receiver `-cache-mb` setting; least
   recently used meshes are evicted when needed). If parsing fails, mark only
   this entry with status 2.
2. Otherwise look up `meshId` + `meshRevision`; mark status 1 when absent.
3. Compute `Projection * ModelView` once for the whole batch. Use a per-mesh
   result cache keyed by both matrices, chunk offset, color modulator, sky
   darken, gamma and record size. An unchanged key reuses the previous clipped
   output bytes (including empty output for culled meshes).
4. Test the mesh AABB (8 corners transformed into clip space) against the six
   clip planes; skip per-vertex work when all corners are outside one plane.
5. Transform cached vertices to clip space in double precision, apply color
   modulation and lightmap/sky/gamma brightness, clamp color, then clip each
   primitive against `-w <= x,y,z <= w`, interpolating `w`, UV and RGBA.
6. Divide surviving vertices by `w`, pack 24-byte or 16-byte output records,
   append them to the combined buffer and record each entry's vertex range.

Positions use camera-relative coordinates exactly as supplied. The receiver
does not use `texture`, `renderType` or `viewportWidth`/`viewportHeight` for
batch geometry math; they are metadata (viewport is used for line drawing in
single requests).
