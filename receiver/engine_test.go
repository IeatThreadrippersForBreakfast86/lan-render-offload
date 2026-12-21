package main

import (
	"bytes"
	"encoding/binary"
	"math"
	"testing"
)

func identityMat() Mat4 {
	return Mat4{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1}
}

func makeRequest(mode string, stride int, vertices []float32, elements []Element) *DrawRequest {
	data := make([]byte, len(vertices)*4)
	for i, v := range vertices {
		binary.LittleEndian.PutUint32(data[i*4:], math.Float32bits(v))
	}
	return &DrawRequest{
		DrawID:         1,
		SkyDarken:      1,
		Gamma:          0,
		ColorModulator: [4]float64{1, 1, 1, 1},
		ModelView:      identityMat(),
		Projection:     identityMat(),
		PrimitiveMode:  mode,
		IndexMode:      "NONE",
		VertexCount:    len(vertices) / (stride / 4),
		VertexStride:   stride,
		Elements:       elements,
		VertexData:     data,
	}
}

var posColorElems = []Element{
	{Offset: 0, Type: typeFloat, Usage: usagePosition, Count: 3},
	{Offset: 12, Type: typeUByte, Usage: usageColor, Count: 4},
}

func readOutput(t *testing.T, data []byte, i int) (x, y, z, u, v float32, r, g, b, a byte) {
	t.Helper()
	if len(data) < (i+1)*24 {
		t.Fatalf("output too short for vertex %d", i)
	}
	rec := data[i*24:]
	x = math.Float32frombits(binary.LittleEndian.Uint32(rec[0:4]))
	y = math.Float32frombits(binary.LittleEndian.Uint32(rec[4:8]))
	z = math.Float32frombits(binary.LittleEndian.Uint32(rec[8:12]))
	u = math.Float32frombits(binary.LittleEndian.Uint32(rec[12:16]))
	v = math.Float32frombits(binary.LittleEndian.Uint32(rec[16:20]))
	return x, y, z, u, v, rec[20], rec[21], rec[22], rec[23]
}

func putPosColor(buf []float32, idx int, x, y, z float32, r, g, b, a byte) {
	// Stride 16 bytes: 12 bytes position then 4 color bytes. Float slice view
	// would be awkward, so this helper is unused; tests build byte slices.
}

func TestProjectionAndColorModulator(t *testing.T) {
	// One triangle in NDC already. Color is white; modulator halves red and
	// scales alpha by 0.5. No light attribute means no lighting change.
	req := &DrawRequest{
		DrawID:         7,
		SkyDarken:      1,
		ColorModulator: [4]float64{0.5, 1, 1, 0.5},
		ModelView:      identityMat(),
		Projection:     identityMat(),
		PrimitiveMode:  "TRIANGLES",
		IndexMode:      "NONE",
		VertexCount:    3,
		VertexStride:   16,
		Elements:       posColorElems,
		VertexData:     make([]byte, 3*16),
	}
	coords := [][3]float32{{-1, -1, 0}, {1, -1, 0}, {0, 1, 0}}
	for i, c := range coords {
		base := i * 16
		for j, f := range c {
			binary.LittleEndian.PutUint32(req.VertexData[base+j*4:], math.Float32bits(f))
		}
		copy(req.VertexData[base+12:base+16], []byte{255, 200, 100, 255})
	}
	res, err := ProcessDraw(req)
	if err != nil {
		t.Fatal(err)
	}
	if res.OutputMode != outTriangles || res.VertexCount != 3 {
		t.Fatalf("got mode=%d verts=%d, want 3 triangle vertices", res.OutputMode, res.VertexCount)
	}
	x, y, _, _, _, r, g, b, a := readOutput(t, res.VertexData, 0)
	if math.Abs(float64(x+1)) > 1e-6 || math.Abs(float64(y+1)) > 1e-6 {
		t.Fatalf("vertex 0 = (%v,%v), want (-1,-1)", x, y)
	}
	if r != 128 || g != 200 || b != 100 || a != 128 {
		t.Fatalf("color = %d,%d,%d,%d, want 128,200,100,128", r, g, b, a)
	}
}

func TestNearPlaneClipping(t *testing.T) {
	// Triangle straddles the near plane in clip space: one vertex behind the
	// camera (z=-2, w=1), two in front (z=0, w=1). Projection identity. Output
	// must have at least 3 vertices, all with w=1 after clipping so z >= -1.
	req := &DrawRequest{
		DrawID:         8,
		SkyDarken:      1,
		ColorModulator: [4]float64{1, 1, 1, 1},
		ModelView:      identityMat(),
		Projection:     identityMat(),
		PrimitiveMode:  "TRIANGLES",
		IndexMode:      "NONE",
		VertexCount:    3,
		VertexStride:   16,
		Elements:       posColorElems,
		VertexData:     make([]byte, 3*16),
	}
	coords := [][3]float32{{0, 0, -2}, {-1, -1, 0}, {1, -1, 0}}
	for i, c := range coords {
		base := i * 16
		for j, f := range c {
			binary.LittleEndian.PutUint32(req.VertexData[base+j*4:], math.Float32bits(f))
		}
		copy(req.VertexData[base+12:base+16], []byte{255, 255, 255, 255})
	}
	res, err := ProcessDraw(req)
	if err != nil {
		t.Fatal(err)
	}
	if res.VertexCount < 3 || res.VertexCount%3 != 0 {
		t.Fatalf("expected clipped triangles, got %d vertices", res.VertexCount)
	}
	for i := 0; i < res.VertexCount; i++ {
		_, _, z, _, _, _, _, _, _ := readOutput(t, res.VertexData, i)
		if z < -1.0001 || z > 1.0001 {
			t.Fatalf("output z=%v outside NDC range", z)
		}
	}
}

func TestQuadExpansionAndIndexedTriangles(t *testing.T) {
	makeQuad := func(mode string, indexed bool) *DrawRequest {
		req := &DrawRequest{
			DrawID:         9,
			SkyDarken:      1,
			ColorModulator: [4]float64{1, 1, 1, 1},
			ModelView:      identityMat(),
			Projection:     identityMat(),
			PrimitiveMode:  mode,
			IndexMode:      "NONE",
			VertexCount:    4,
			VertexStride:   16,
			Elements:       posColorElems,
			VertexData:     make([]byte, 4*16),
		}
		coords := [][3]float32{{-1, -1, 0}, {1, -1, 0}, {1, 1, 0}, {-1, 1, 0}}
		for i, c := range coords {
			base := i * 16
			for j, f := range c {
				binary.LittleEndian.PutUint32(req.VertexData[base+j*4:], math.Float32bits(f))
			}
			copy(req.VertexData[base+12:base+16], []byte{255, 255, 255, 255})
		}
		if indexed {
			req.IndexMode = "SHORT"
			req.ExplicitIndexCount = 6
			req.IndexData = make([]byte, 12)
			for i, v := range []uint16{0, 1, 2, 0, 2, 3} {
				binary.LittleEndian.PutUint16(req.IndexData[i*2:], v)
			}
		}
		return req
	}
	for _, indexed := range []bool{false, true} {
		res, err := ProcessDraw(makeQuad("QUADS", indexed))
		if err != nil {
			t.Fatalf("indexed=%v: %v", indexed, err)
		}
		if res.VertexCount != 6 {
			t.Fatalf("indexed=%v: got %d vertices, want 6", indexed, res.VertexCount)
		}
	}
}

func TestDebugLinesClipAndEmitLines(t *testing.T) {
	req := &DrawRequest{
		DrawID:         10,
		SkyDarken:      1,
		ColorModulator: [4]float64{1, 1, 1, 1},
		ModelView:      identityMat(),
		Projection:     identityMat(),
		PrimitiveMode:  "DEBUG_LINES",
		IndexMode:      "NONE",
		VertexCount:    2,
		VertexStride:   16,
		Elements:       posColorElems,
		VertexData:     make([]byte, 2*16),
	}
	coords := [][3]float32{{0, 0, -2}, {0.5, 0.5, 0}}
	for i, c := range coords {
		base := i * 16
		for j, f := range c {
			binary.LittleEndian.PutUint32(req.VertexData[base+j*4:], math.Float32bits(f))
		}
		copy(req.VertexData[base+12:base+16], []byte{255, 255, 255, 255})
	}
	res, err := ProcessDraw(req)
	if err != nil {
		t.Fatal(err)
	}
	if res.OutputMode != outLines || res.VertexCount != 2 {
		t.Fatalf("got mode=%d verts=%d, want 1 clipped line", res.OutputMode, res.VertexCount)
	}
	_, _, z, _, _, _, _, _, _ := readOutput(t, res.VertexData, 0)
	if math.Abs(float64(z+1)) > 1e-5 {
		t.Fatalf("clipped line start z=%v, want -1", z)
	}
}

func TestLightingDimming(t *testing.T) {
	light := lightFactor(240, 240, 1.0, 0.0)
	if math.Abs(light-1.0) > 1e-9 {
		t.Fatalf("full light factor=%v, want 1", light)
	}
	dark := lightFactor(0, 0, 1.0, 0.0)
	if dark >= 0.1 || dark <= 0 {
		t.Fatalf("dark factor=%v, want small positive", dark)
	}
}

func TestCompressedFrameRoundTrip(t *testing.T) {
	payload := bytes.Repeat([]byte("lanrender"), 1000)
	var buf bytes.Buffer
	if err := writeFrame(&buf, tDrawRequest, payload, true); err != nil {
		t.Fatal(err)
	}
	frame, err := readFrame(&buf)
	if err != nil {
		t.Fatal(err)
	}
	if frame.Type != tDrawRequest || !bytes.Equal(frame.Payload, payload) {
		t.Fatalf("round trip mismatch")
	}
}

func TestDrawRequestCodecRoundTrip(t *testing.T) {
	req := &DrawRequest{
		DrawID:         42,
		ViewportWidth:  1920,
		ViewportHeight: 1080,
		SkyDarken:      0.75,
		Gamma:          0.5,
		ColorModulator: [4]float64{1, 0.5, 0.25, 1},
		ModelView:      identityMat(),
		Projection:     identityMat(),
		ChunkOffset:    [3]float64{1, 2, 3},
		Texture:        "minecraft:textures/atlas/blocks.png",
		RenderType:     "solid",
		PrimitiveMode:  "QUADS",
		IndexMode:      "NONE",
		VertexCount:    4,
		VertexStride:   16,
		Elements:       posColorElems,
		VertexData:     make([]byte, 64),
		IndexData:      []byte{},
	}
	payload := encodeTestRequest(req)
	got, err := decodeDrawRequest(payload)
	if err != nil {
		t.Fatal(err)
	}
	if got.DrawID != req.DrawID || got.VertexCount != 4 || got.Texture != req.Texture || got.PrimitiveMode != "QUADS" {
		t.Fatalf("decoded request differs: %+v", got)
	}
}

// encodeTestRequest mirrors Protocol.encodeDrawRequest for tests.
func encodeTestRequest(req *DrawRequest) []byte {
	var w byteWriter
	w.i64(req.DrawID)
	w.i32(req.Flags)
	w.i32(req.ViewportWidth)
	w.i32(req.ViewportHeight)
	w.i32(int32(math.Float32bits(float32(req.SkyDarken))))
	w.i32(int32(math.Float32bits(float32(req.Gamma))))
	for _, v := range req.ColorModulator {
		w.i32(int32(math.Float32bits(float32(v))))
	}
	for _, v := range req.ModelView {
		w.i32(int32(math.Float32bits(float32(v))))
	}
	for _, v := range req.Projection {
		w.i32(int32(math.Float32bits(float32(v))))
	}
	for _, v := range req.ChunkOffset {
		w.i32(int32(math.Float32bits(float32(v))))
	}
	w.str(req.Texture)
	w.str(req.RenderType)
	w.str(req.PrimitiveMode)
	w.str(req.IndexMode)
	w.i32(int32(req.VertexCount))
	w.i32(int32(req.VertexStride))
	w.i32(int32(req.ExplicitIndexCount))
	w.i32(int32(len(req.Elements)))
	for _, e := range req.Elements {
		w.u8((e.Offset))
		w.u8((e.Type))
		w.u8((e.Usage))
		w.u8((e.UVIndex))
		w.u8((e.Count))
	}
	w.i32(int32(len(req.VertexData)))
	w.bytes(req.VertexData)
	w.i32(int32(len(req.IndexData)))
	w.bytes(req.IndexData)
	return w.buf.Bytes()
}
