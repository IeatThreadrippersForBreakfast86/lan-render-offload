package main

import (
	"encoding/binary"
	"math"
	"testing"
)

func testQuadEntry(meshID int64, revision int32, red byte) BatchEntry {
	const stride = 24
	data := make([]byte, 4*stride)
	coords := [][2]float32{{-1, -1}, {1, -1}, {1, 1}, {-1, 1}}
	for i, c := range coords {
		base := i * stride
		binary.LittleEndian.PutUint32(data[base:], math.Float32bits(c[0]))
		binary.LittleEndian.PutUint32(data[base+4:], math.Float32bits(c[1]))
		binary.LittleEndian.PutUint32(data[8:], math.Float32bits(0))
		u := float32(0)
		v := float32(0)
		if c[0] > 0 {
			u = 1
		}
		if c[1] > 0 {
			v = 1
		}
		binary.LittleEndian.PutUint32(data[base+12:], math.Float32bits(u))
		binary.LittleEndian.PutUint32(data[base+16:], math.Float32bits(v))
		data[base+20] = red
		data[base+21] = 200
		data[base+22] = 100
		data[base+23] = 255
	}
	return BatchEntry{
		MeshID:        meshID,
		MeshRevision:  revision,
		Flags:         flagBatchEntryInline,
		PrimitiveMode: "QUADS",
		IndexMode:     "NONE",
		VertexCount:   4,
		VertexStride:  stride,
		Elements: []Element{
			{Offset: 0, Type: typeFloat, Usage: usagePosition, Count: 3},
			{Offset: 12, Type: typeFloat, Usage: usageUV, UVIndex: 0, Count: 2},
			{Offset: 20, Type: typeUByte, Usage: usageColor, Count: 4},
		},
		VertexData: data,
	}
}

func testBatchRequest(entries ...BatchEntry) *DrawBatchRequest {
	return &DrawBatchRequest{
		DrawID:         5,
		ViewportWidth:  1280,
		ViewportHeight: 720,
		SkyDarken:      1,
		ColorModulator: [4]float64{1, 1, 1, 1},
		ModelView:      identityMat(),
		Projection:     identityMat(),
		Texture:        "minecraft:textures/atlas/blocks.png",
		RenderType:     "solid",
		Entries:        entries,
	}
}

func TestBatchCachesMeshAndReusesOutput(t *testing.T) {
	cache := newMeshCache(16 * 1024 * 1024)
	inline := testQuadEntry(11, 1, 255)
	first, err := ProcessBatch(testBatchRequest(inline), cache)
	if err != nil {
		t.Fatal(err)
	}
	if first.RecordBytes != 24 || len(first.Entries) != 1 {
		t.Fatalf("unexpected batch header: %+v", first)
	}
	e0 := first.Entries[0]
	if e0.Status != statusOK || e0.VertexStart != 0 || e0.VertexCount != 6 {
		t.Fatalf("inline entry result = %+v, want 6 vertices", e0)
	}
	if len(first.VertexData) != 6*24 {
		t.Fatalf("vertex data length %d, want %d", len(first.VertexData), 6*24)
	}
	x := math.Float32frombits(binary.LittleEndian.Uint32(first.VertexData[0:4]))
	y := math.Float32frombits(binary.LittleEndian.Uint32(first.VertexData[4:8]))
	if math.Abs(float64(x+1)) > 1e-6 || math.Abs(float64(y+1)) > 1e-6 {
		t.Fatalf("first vertex = (%v,%v), want (-1,-1)", x, y)
	}
	if first.VertexData[20] != 255 || first.VertexData[21] != 200 || first.VertexData[22] != 100 {
		t.Fatalf("unexpected color bytes %v", first.VertexData[20:24])
	}

	// Same mesh without inline data: receiver must use its cached mesh and
	// cached frame result, returning identical bytes.
	cached := BatchEntry{MeshID: 11, MeshRevision: 1}
	second, err := ProcessBatch(testBatchRequest(cached), cache)
	if err != nil {
		t.Fatal(err)
	}
	if second.Entries[0].Status != statusOK || second.Entries[0].VertexCount != 6 {
		t.Fatalf("cached entry result = %+v", second.Entries[0])
	}
	if string(second.VertexData) != string(first.VertexData) {
		t.Fatalf("cached output differs from inline output")
	}

	// Compact untextured output is 16 bytes per vertex.
	req := testBatchRequest(cached)
	req.Flags = flagOutputUntextured
	compact, err := ProcessBatch(req, cache)
	if err != nil {
		t.Fatal(err)
	}
	if compact.RecordBytes != 16 || len(compact.VertexData) != 6*16 {
		t.Fatalf("compact record=%d len=%d, want 16 and 96", compact.RecordBytes, len(compact.VertexData))
	}
	if compact.VertexData[12] != 255 || compact.VertexData[13] != 200 || compact.VertexData[14] != 100 || compact.VertexData[15] != 255 {
		t.Fatalf("compact color bytes %v", compact.VertexData[12:16])
	}

	// A different revision that was never uploaded reports missing so the
	// client can resend it.
	missing, err := ProcessBatch(testBatchRequest(BatchEntry{MeshID: 11, MeshRevision: 2}), cache)
	if err != nil {
		t.Fatal(err)
	}
	if missing.Entries[0].Status != statusMeshMissing || len(missing.VertexData) != 0 {
		t.Fatalf("missing revision result = %+v", missing.Entries[0])
	}

	// A new inline revision replaces the cached mesh and changes the color.
	updated, err := ProcessBatch(testBatchRequest(testQuadEntry(11, 2, 10)), cache)
	if err != nil {
		t.Fatal(err)
	}
	if updated.Entries[0].Status != statusOK || updated.VertexData[20] != 10 {
		t.Fatalf("updated mesh not used: %+v color=%d", updated.Entries[0], updated.VertexData[20])
	}
	again, err := ProcessBatch(testBatchRequest(BatchEntry{MeshID: 11, MeshRevision: 2}), cache)
	if err != nil {
		t.Fatal(err)
	}
	if again.Entries[0].Status != statusOK || again.VertexData[20] != 10 {
		t.Fatalf("cached updated mesh not reused: %+v color=%d", again.Entries[0], again.VertexData[20])
	}
}

func TestBatchAABBCullingWithOffset(t *testing.T) {
	cache := newMeshCache(16 * 1024 * 1024)
	_, err := ProcessBatch(testBatchRequest(testQuadEntry(21, 1, 255)), cache)
	if err != nil {
		t.Fatal(err)
	}
	// Camera moved left by 10 blocks; all corners are outside x<=w.
	req := testBatchRequest(BatchEntry{MeshID: 21, MeshRevision: 1, ChunkOffset: [3]float64{10, 0, 0}})
	res, err := ProcessBatch(req, cache)
	if err != nil {
		t.Fatal(err)
	}
	if res.Entries[0].Status != statusOK || res.Entries[0].VertexCount != 0 || len(res.VertexData) != 0 {
		t.Fatalf("offscreen chunk not culled: %+v len=%d", res.Entries[0], len(res.VertexData))
	}
}

func TestBatchRequestCodecRoundTrip(t *testing.T) {
	inline := testQuadEntry(31, 4, 200)
	inline.ChunkOffset = [3]float64{1, 2, 3}
	inline.ExplicitIndexCount = 6
	inline.IndexMode = "SHORT"
	inline.IndexData = []byte{0, 0, 1, 0, 2, 0, 0, 0, 2, 0, 3, 0}
	cached := BatchEntry{MeshID: 32, MeshRevision: 7, ChunkOffset: [3]float64{-4, 5, -6}}

	req := testBatchRequest(inline, cached)
	req.DrawID = 987654321
	req.Flags = flagOutputUntextured
	req.Gamma = 0.25
	got, err := decodeBatchRequest(encodeBatchRequest(req))
	if err != nil {
		t.Fatal(err)
	}
	if got.DrawID != req.DrawID || got.Flags != req.Flags || got.Gamma != 0.25 ||
		got.Texture != req.Texture || got.RenderType != req.RenderType || len(got.Entries) != 2 {
		t.Fatalf("batch header mismatch: %+v", got)
	}
	g0 := got.Entries[0]
	if g0.MeshID != 31 || g0.MeshRevision != 4 || g0.ChunkOffset[2] != 3 ||
		g0.PrimitiveMode != "QUADS" || g0.VertexCount != 4 || g0.VertexStride != 24 ||
		g0.ExplicitIndexCount != 6 || g0.IndexMode != "SHORT" || len(g0.Elements) != 3 ||
		string(g0.VertexData) != string(inline.VertexData) || string(g0.IndexData) != string(inline.IndexData) {
		t.Fatalf("inline entry mismatch: %+v", g0)
	}
	g1 := got.Entries[1]
	if g1.HasInlineMesh() || g1.MeshID != 32 || g1.MeshRevision != 7 || g1.ChunkOffset[0] != -4 || g1.ChunkOffset[1] != 5 ||
		g1.VertexCount != 0 || len(g1.Elements) != 0 || len(g1.VertexData) != 0 {
		t.Fatalf("cached entry mismatch: %+v", g1)
	}
}

func TestBatchResponseCodecRoundTrip(t *testing.T) {
	res := &DrawBatchResponse{
		DrawID:      55,
		RecordBytes: 16,
		Entries: []BatchEntryResult{
			{Status: statusOK, VertexStart: 0, VertexCount: 6},
			{Status: statusMeshMissing, Message: "gone"},
		},
		VertexData: make([]byte, 6*16),
	}
	for i := range res.VertexData {
		res.VertexData[i] = byte(i)
	}
	got, err := decodeBatchResponse(encodeBatchResponse(res))
	if err != nil {
		t.Fatal(err)
	}
	if got.DrawID != 55 || got.Error || got.RecordBytes != 16 || len(got.Entries) != 2 ||
		got.Entries[0].Status != statusOK || got.Entries[0].VertexCount != 6 ||
		got.Entries[1].Status != statusMeshMissing || got.Entries[1].Message != "gone" ||
		string(got.VertexData) != string(res.VertexData) {
		t.Fatalf("batch response mismatch: %+v", got)
	}
}

func TestDrawResponseRecordBytesField(t *testing.T) {
	raw := encodeDrawResponse(&DrawResponse{DrawID: 1, OutputMode: outTriangles, RecordBytes: 16})
	if len(raw) < 11 || raw[10] != 16 {
		t.Fatalf("record bytes not encoded at expected offset: %v", raw)
	}
}
