package main

import (
	"encoding/binary"
	"errors"
	"fmt"
	"math"
)

const (
	maxInputVertices  = 8_000_000
	maxOutputVertices = 32_000_000
	maxStride         = 512
)

// Mat4 is a column-major 4x4 matrix, matching JOML and OpenGL.
type Mat4 [16]float64

func mulVec(m *Mat4, x, y, z, w float64) [4]float64 {
	return [4]float64{
		m[0]*x + m[4]*y + m[8]*z + m[12]*w,
		m[1]*x + m[5]*y + m[9]*z + m[13]*w,
		m[2]*x + m[6]*y + m[10]*z + m[14]*w,
		m[3]*x + m[7]*y + m[11]*z + m[15]*w,
	}
}

// clipVertex carries homogeneous clip-space coordinates and interpolated
// attributes used during clipping.
type clipVertex struct {
	X, Y, Z, W float64
	U, V       float64
	R, G, B, A float64
}

type layout struct {
	posOff, colorOff, uvOff, lightOff int
	colorType, uvType, lightType      uint8
	hasPos, hasColor, hasUV, hasLight bool
}

func buildLayout(elements []Element) layout {
	var l layout
	for _, e := range elements {
		switch e.Usage {
		case usagePosition:
			if e.Type == typeFloat && e.Count >= 3 {
				l.posOff = int(e.Offset)
				l.hasPos = true
			}
		case usageColor:
			if !l.hasColor {
				l.colorOff = int(e.Offset)
				l.colorType = e.Type
				l.hasColor = true
			}
		case usageUV:
			switch e.UVIndex {
			case 0:
				if !l.hasUV {
					l.uvOff = int(e.Offset)
					l.uvType = e.Type
					l.hasUV = true
				}
			case 2:
				if !l.hasLight {
					l.lightOff = int(e.Offset)
					l.lightType = e.Type
					l.hasLight = true
				}
			}
		}
	}
	return l
}

func readLE16(b []byte) uint16 { return binary.LittleEndian.Uint16(b) }
func readLE32(b []byte) uint32 { return binary.LittleEndian.Uint32(b) }

func componentSize(typ uint8) int {
	switch typ {
	case typeUByte, typeByte:
		return 1
	case typeUShort, typeShort:
		return 2
	case typeUInt, typeInt, typeFloat:
		return 4
	default:
		return 0
	}
}

// normalizedComponent reads component idx of a vertex attribute and maps it to
// roughly [0, 1] (or [-1, 1] for signed types).
func normalizedComponent(data []byte, base, off int, typ uint8, idx, count int) (float64, bool) {
	size := componentSize(typ)
	if size == 0 || idx < 0 || idx >= count {
		return 0, false
	}
	p := base + off + idx*size
	if p < 0 || p+size > len(data) {
		return 0, false
	}
	switch typ {
	case typeFloat:
		return float64(math.Float32frombits(readLE32(data[p:]))), true
	case typeUByte:
		return float64(data[p]) / 255.0, true
	case typeByte:
		return float64(int8(data[p])) / 127.0, true
	case typeUShort:
		return float64(readLE16(data[p:])) / 65535.0, true
	case typeShort:
		return float64(int16(readLE16(data[p:]))) / 32767.0, true
	case typeUInt:
		return float64(readLE32(data[p:])) / 4294967295.0, true
	case typeInt:
		return float64(int32(readLE32(data[p:]))) / 2147483647.0, true
	}
	return 0, false
}

func clamp01(v float64) float64 {
	if v < 0 {
		return 0
	}
	if v > 1 {
		return 1
	}
	return v
}

// readColor returns straight (unlit) vertex color in [0,1].
func readColor(data []byte, base int, l layout) (r, g, b, a float64, ok bool) {
	if !l.hasColor || componentSize(l.colorType) == 0 {
		return 1, 1, 1, 1, true
	}
	// Determine the channel count from the element. COLOR is normally 4.
	// The caller passes hasColor only for real color elements, so require four.
	cr, ok1 := normalizedComponent(data, base, l.colorOff, l.colorType, 0, 4)
	cg, ok2 := normalizedComponent(data, base, l.colorOff, l.colorType, 1, 4)
	cb, ok3 := normalizedComponent(data, base, l.colorOff, l.colorType, 2, 4)
	ca, ok4 := normalizedComponent(data, base, l.colorOff, l.colorType, 3, 4)
	if !ok1 || !ok2 || !ok3 || !ok4 {
		return 0, 0, 0, 0, false
	}
	if l.colorType == typeUByte || l.colorType == typeUShort || l.colorType == typeUInt {
		return clamp01(cr), clamp01(cg), clamp01(cb), clamp01(ca), true
	}
	// Float/signed color formats can exceed 1. Clamp to a sane range.
	return clamp01(cr), clamp01(cg), clamp01(cb), clamp01(ca), true
}

// readLight returns the raw lightmap coordinates. Vanilla stores them as
// 0..240 shorts. Float light coordinates are assumed normalized when <= 1.5.
func readLight(data []byte, base int, l layout) (u, v float64, ok bool) {
	if !l.hasLight {
		return 240, 240, true
	}
	size := componentSize(l.lightType)
	if size == 0 {
		return 0, 0, false
	}
	p0 := base + l.lightOff
	p1 := p0 + size
	if p0 < 0 || p1+size > len(data) {
		return 0, 0, false
	}
	readRaw := func(p int) float64 {
		switch l.lightType {
		case typeUShort:
			return float64(readLE16(data[p:]))
		case typeShort:
			return float64(int16(readLE16(data[p:])))
		case typeUByte:
			return float64(data[p])
		case typeByte:
			return float64(data[p])
		case typeFloat:
			return float64(math.Float32frombits(readLE32(data[p:])))
		case typeUInt, typeInt:
			return float64(readLE32(data[p:]))
		}
		return 0
	}
	lu, lv := readRaw(p0), readRaw(p1)
	if l.lightType == typeFloat && lu <= 1.5 && lv <= 1.5 {
		lu *= 240.0
		lv *= 240.0
	}
	return lu, lv, true
}

func curve(level float64) float64 {
	level = clamp01(level)
	// Close to Minecraft's nonlinear brightness curve: 0 -> 0, 0.5 -> ~0.2, 1 -> 1.
	return level / (4.0 - 3.0*level)
}

// lightFactor is computed on the receiver. It is an approximation of the
// vanilla lightmap, not a pixel-exact copy.
func lightFactor(lightU, lightV, skyDarken, gamma float64) float64 {
	block := clamp01(lightU / 240.0)
	sky := clamp01(lightV/240.0) * clamp01(skyDarken)
	f := math.Max(curve(block), curve(sky))
	f = 0.04 + 0.96*f
	g := clamp01(gamma)
	f = math.Pow(f, 1.0-0.5*g)
	return clamp01(f)
}

func decodeVertices(req *DrawRequest) ([]clipVertex, layout, error) {
	if req.VertexStride <= 0 || req.VertexStride > maxStride {
		return nil, layout{}, fmt.Errorf("invalid vertex stride %d", req.VertexStride)
	}
	if req.VertexCount < 0 || req.VertexCount > maxInputVertices {
		return nil, layout{}, fmt.Errorf("invalid vertex count %d", req.VertexCount)
	}
	need := req.VertexCount * req.VertexStride
	if len(req.VertexData) < need {
		return nil, layout{}, fmt.Errorf("vertex buffer too short: %d < %d", len(req.VertexData), need)
	}
	l := buildLayout(req.Elements)
	if !l.hasPos {
		return nil, l, errors.New("draw request has no POSITION element")
	}
	if l.posOff+12 > req.VertexStride {
		return nil, l, errors.New("POSITION element exceeds vertex stride")
	}

	verts := make([]clipVertex, req.VertexCount)
	offX, offY, offZ := req.ChunkOffset[0], req.ChunkOffset[1], req.ChunkOffset[2]
	skyDarken, gamma := req.SkyDarken, req.Gamma
	mod := req.ColorModulator

	for i := 0; i < req.VertexCount; i++ {
		base := i * req.VertexStride
		p := base + l.posOff
		if p+12 > len(req.VertexData) {
			return nil, l, errors.New("vertex position out of bounds")
		}
		px := float64(math.Float32frombits(readLE32(req.VertexData[p:])))
		py := float64(math.Float32frombits(readLE32(req.VertexData[p+4:])))
		pz := float64(math.Float32frombits(readLE32(req.VertexData[p+8:])))
		view := mulVec(&req.ModelView, px+offX, py+offY, pz+offZ, 1.0)
		clip := mulVec(&req.Projection, view[0], view[1], view[2], view[3])

		r, g, b, a, ok := readColor(req.VertexData, base, l)
		if !ok {
			return nil, l, errors.New("vertex color out of bounds")
		}
		u, v := 0.0, 0.0
		if l.hasUV {
			uu, okU := normalizedComponent(req.VertexData, base, l.uvOff, l.uvType, 0, 2)
			vv, okV := normalizedComponent(req.VertexData, base, l.uvOff, l.uvType, 1, 2)
			if !okU || !okV {
				return nil, l, errors.New("vertex UV out of bounds")
			}
			u, v = uu, vv
		}
		r *= mod[0]
		g *= mod[1]
		b *= mod[2]
		a *= mod[3]
		if l.hasLight {
			lu, lv, okL := readLight(req.VertexData, base, l)
			if !okL {
				return nil, l, errors.New("vertex light coordinates out of bounds")
			}
			f := lightFactor(lu, lv, skyDarken, gamma)
			r *= f
			g *= f
			b *= f
		}
		verts[i] = clipVertex{
			X: clip[0], Y: clip[1], Z: clip[2], W: clip[3],
			U: u, V: v,
			R: clamp01(r), G: clamp01(g), B: clamp01(b), A: clamp01(a),
		}
	}
	return verts, l, nil
}

func decodeIndices(req *DrawRequest) ([]int, error) {
	if req.ExplicitIndexCount <= 0 {
		idx := make([]int, req.VertexCount)
		for i := range idx {
			idx[i] = i
		}
		return idx, nil
	}
	if req.ExplicitIndexCount > 32_000_000 {
		return nil, fmt.Errorf("too many indices: %d", req.ExplicitIndexCount)
	}
	n := req.ExplicitIndexCount
	idx := make([]int, n)
	switch req.IndexMode {
	case "SHORT":
		if len(req.IndexData) < n*2 {
			return nil, errors.New("short index buffer too short")
		}
		for i := 0; i < n; i++ {
			idx[i] = int(readLE16(req.IndexData[i*2:]))
		}
	case "INT":
		if len(req.IndexData) < n*4 {
			return nil, errors.New("int index buffer too short")
		}
		for i := 0; i < n; i++ {
			idx[i] = int(readLE32(req.IndexData[i*4:]))
		}
	default:
		return nil, fmt.Errorf("unsupported index mode %q", req.IndexMode)
	}
	for _, v := range idx {
		if v < 0 || v >= req.VertexCount {
			return nil, fmt.Errorf("index %d out of range for %d vertices", v, req.VertexCount)
		}
	}
	return idx, nil
}

// Six frustum planes in homogeneous clip space: x>=-w, x<=w, y>=-w, y<=w,
// z>=-w, z<=w. A vertex is inside when the dot product is non-negative.
var clipPlanes = [6][4]float64{
	{1, 0, 0, 1},
	{-1, 0, 0, 1},
	{0, 1, 0, 1},
	{0, -1, 0, 1},
	{0, 0, 1, 1},
	{0, 0, -1, 1},
}

func planeDistance(v clipVertex, p [4]float64) float64 {
	return v.X*p[0] + v.Y*p[1] + v.Z*p[2] + v.W*p[3]
}

func lerpVertex(a, b clipVertex, t float64) clipVertex {
	return clipVertex{
		X: a.X + (b.X-a.X)*t,
		Y: a.Y + (b.Y-a.Y)*t,
		Z: a.Z + (b.Z-a.Z)*t,
		W: a.W + (b.W-a.W)*t,
		U: a.U + (b.U-a.U)*t,
		V: a.V + (b.V-a.V)*t,
		R: a.R + (b.R-a.R)*t,
		G: a.G + (b.G-a.G)*t,
		B: a.B + (b.B-a.B)*t,
		A: a.A + (b.A-a.A)*t,
	}
}

// clipPolygon applies Sutherland-Hodgman clipping against all six planes.
func clipPolygon(poly []clipVertex) []clipVertex {
	in := poly
	out := make([]clipVertex, 0, 16)
	for _, plane := range clipPlanes {
		if len(in) == 0 {
			return nil
		}
		out = out[:0]
		prev := in[len(in)-1]
		dPrev := planeDistance(prev, plane)
		for _, cur := range in {
			dCur := planeDistance(cur, plane)
			if dCur >= 0 {
				if dPrev < 0 {
					t := dPrev / (dPrev - dCur)
					out = append(out, lerpVertex(prev, cur, t))
				}
				out = append(out, cur)
			} else if dPrev >= 0 {
				t := dPrev / (dPrev - dCur)
				out = append(out, lerpVertex(prev, cur, t))
			}
			prev, dPrev = cur, dCur
		}
		in, out = out, in
	}
	return in
}

func encodeOutputVertex(v clipVertex) ([outputVertexBytes]byte, bool) {
	var rec [outputVertexBytes]byte
	if v.W <= 1e-9 {
		return rec, false
	}
	inv := 1.0 / v.W
	x := float32(v.X * inv)
	y := float32(v.Y * inv)
	z := float32(v.Z * inv)
	binary.LittleEndian.PutUint32(rec[0:4], math.Float32bits(x))
	binary.LittleEndian.PutUint32(rec[4:8], math.Float32bits(y))
	binary.LittleEndian.PutUint32(rec[8:12], math.Float32bits(z))
	binary.LittleEndian.PutUint32(rec[12:16], math.Float32bits(float32(v.U)))
	binary.LittleEndian.PutUint32(rec[16:20], math.Float32bits(float32(v.V)))
	rec[20] = byte(clamp01(v.R)*255.0 + 0.5)
	rec[21] = byte(clamp01(v.G)*255.0 + 0.5)
	rec[22] = byte(clamp01(v.B)*255.0 + 0.5)
	rec[23] = byte(clamp01(v.A)*255.0 + 0.5)
	return rec, true
}

func clipSegment(a, b clipVertex) (clipVertex, clipVertex, bool) {
	t0, t1 := 0.0, 1.0
	for _, plane := range clipPlanes {
		da := planeDistance(a, plane)
		db := planeDistance(b, plane)
		if da < 0 && db < 0 {
			return clipVertex{}, clipVertex{}, false
		}
		if da < 0 {
			t := da / (da - db)
			if t > t0 {
				t0 = t
			}
		} else if db < 0 {
			t := da / (da - db)
			if t < t1 {
				t1 = t
			}
		}
		if t0 >= t1 {
			return clipVertex{}, clipVertex{}, false
		}
	}
	if t0 == 0 && t1 == 1 {
		return a, b, true
	}
	return lerpVertex(a, b, t0), lerpVertex(a, b, t1), true
}

// ProcessDraw performs all geometry and vertex math and returns final NDC
// vertices ready for the client GPU.
func ProcessDraw(req *DrawRequest) (res *DrawResponse, err error) {
	defer func() {
		if r := recover(); r != nil {
			res = nil
			err = fmt.Errorf("receiver panic: %v", r)
		}
	}()

	verts, _, err := decodeVertices(req)
	if err != nil {
		return nil, err
	}
	idx, err := decodeIndices(req)
	if err != nil {
		return nil, err
	}

	out := make([]byte, 0, len(verts)*outputVertexBytes/2)
	outMode := uint8(outTriangles)
	mode := req.PrimitiveMode
	indexed := req.ExplicitIndexCount > 0

	addTriangle := func(ia, ib, ic int) {
		// Bounds are already checked for indices/sequential range.
		poly := [3]clipVertex{verts[ia], verts[ib], verts[ic]}
		clipped := clipPolygon(poly[:])
		if len(clipped) < 3 {
			return
		}
		for i := 1; i+1 < len(clipped); i++ {
			if len(out)+3*outputVertexBytes > maxOutputVertices*outputVertexBytes {
				return
			}
			var tri [3][outputVertexBytes]byte
			ok := true
			for j, v := range [3]clipVertex{clipped[0], clipped[i], clipped[i+1]} {
				var rec [outputVertexBytes]byte
				rec, ok = encodeOutputVertex(v)
				if !ok {
					break
				}
				tri[j] = rec
			}
			if !ok {
				continue // never emit a partial triangle
			}
			for j := 0; j < 3; j++ {
				out = append(out, tri[j][:]...)
			}
		}
	}

	addLine := func(ia, ib int) {
		a, b, ok := clipSegment(verts[ia], verts[ib])
		if !ok {
			return
		}
		if len(out)+2*outputVertexBytes > maxOutputVertices*outputVertexBytes {
			return
		}
		recA, okA := encodeOutputVertex(a)
		recB, okB := encodeOutputVertex(b)
		if !okA || !okB {
			return
		}
		out = append(out, recA[:]...)
		out = append(out, recB[:]...)
	}

	n := len(idx)
	switch mode {
	case "TRIANGLES":
		for i := 0; i+2 < n; i += 3 {
			addTriangle(idx[i], idx[i+1], idx[i+2])
		}
	case "TRIANGLE_STRIP", "LINE_STRIP":
		// In 1.21.1 Mode.LINE_STRIP is expanded by BufferBuilder and drawn as
		// GL_TRIANGLE_STRIP. So both names mean triangle strip here.
		for i := 0; i+2 < n; i++ {
			if i%2 == 0 {
				addTriangle(idx[i], idx[i+1], idx[i+2])
			} else {
				addTriangle(idx[i+1], idx[i], idx[i+2])
			}
		}
	case "TRIANGLE_FAN":
		for i := 1; i+1 < n; i++ {
			addTriangle(idx[0], idx[i], idx[i+1])
		}
	case "QUADS", "LINES":
		// In 1.21.1 both modes draw as GL_TRIANGLES. Without an index buffer
		// the sequential index buffer expands every 4 vertices into two
		// triangles. With a sorted index buffer the indices are already a
		// triangle list.
		if indexed {
			for i := 0; i+2 < n; i += 3 {
				addTriangle(idx[i], idx[i+1], idx[i+2])
			}
		} else {
			for i := 0; i+3 < n; i += 4 {
				addTriangle(idx[i], idx[i+1], idx[i+2])
				addTriangle(idx[i], idx[i+2], idx[i+3])
			}
		}
	case "DEBUG_LINES":
		outMode = outLines
		for i := 0; i+1 < n; i += 2 {
			addLine(idx[i], idx[i+1])
		}
	case "DEBUG_LINE_STRIP":
		outMode = outLines
		for i := 0; i+1 < n; i++ {
			addLine(idx[i], idx[i+1])
		}
	default:
		return nil, fmt.Errorf("unsupported primitive mode %q", mode)
	}

	return &DrawResponse{
		DrawID:      req.DrawID,
		OutputMode:  outMode,
		VertexCount: len(out) / outputVertexBytes,
		VertexData:  out,
	}, nil
}
