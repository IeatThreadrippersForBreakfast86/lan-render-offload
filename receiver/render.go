package main

import (
	"encoding/binary"
	"errors"
	"fmt"
	"math"
)

const (
	defaultCacheMB       = 2048
	maxBatchOutputBytes  = 128 * 1024 * 1024
	maxCachedResultBytes = 1 << 20
)

// appendOutputVertex writes one output record. Textured records are 24 bytes
// (NDC xyz, uv, RGBA) and untextured records are 16 bytes (NDC xyz, RGBA).
func appendOutputVertex(dst []byte, v clipVertex, recordBytes int) ([]byte, bool) {
	if v.W <= 1e-9 {
		return dst, false
	}
	var rec [outputVertexBytes]byte
	inv := 1.0 / v.W
	binary.LittleEndian.PutUint32(rec[0:4], math.Float32bits(float32(v.X*inv)))
	binary.LittleEndian.PutUint32(rec[4:8], math.Float32bits(float32(v.Y*inv)))
	binary.LittleEndian.PutUint32(rec[8:12], math.Float32bits(float32(v.Z*inv)))
	r := byte(clamp01(v.R)*255.0 + 0.5)
	g := byte(clamp01(v.G)*255.0 + 0.5)
	b := byte(clamp01(v.B)*255.0 + 0.5)
	a := byte(clamp01(v.A)*255.0 + 0.5)
	if recordBytes == outputVertexBytesUntextured {
		rec[12], rec[13], rec[14], rec[15] = r, g, b, a
		return append(dst, rec[:outputVertexBytesUntextured]...), true
	}
	binary.LittleEndian.PutUint32(rec[12:16], math.Float32bits(float32(v.U)))
	binary.LittleEndian.PutUint32(rec[16:20], math.Float32bits(float32(v.V)))
	rec[20], rec[21], rec[22], rec[23] = r, g, b, a
	return append(dst, rec[:]...), true
}

// renderGeometry clips and packs already-transformed clip-space vertices.
func renderGeometry(verts []clipVertex, idx []int, mode string, indexed bool,
	recordBytes int, maxBytes int) ([]byte, uint8, error) {
	if recordBytes != outputVertexBytesTextured && recordBytes != outputVertexBytesUntextured {
		return nil, 0, fmt.Errorf("bad output record size %d", recordBytes)
	}
	if maxBytes <= 0 {
		return nil, 0, errors.New("output limit reached")
	}
	out := make([]byte, 0, minInt(len(verts)*recordBytes/2+recordBytes, maxBytes))
	outMode := uint8(outTriangles)

	addTriangle := func(ia, ib, ic int) {
		poly := [3]clipVertex{verts[ia], verts[ib], verts[ic]}
		clipped := clipPolygon(poly[:])
		if len(clipped) < 3 {
			return
		}
		for i := 1; i+1 < len(clipped); i++ {
			if len(out)+3*recordBytes > maxBytes {
				return
			}
			start := len(out)
			tmp := out
			ok := true
			for _, v := range [3]clipVertex{clipped[0], clipped[i], clipped[i+1]} {
				var okV bool
				tmp, okV = appendOutputVertex(tmp, v, recordBytes)
				if !okV {
					ok = false
					break
				}
			}
			if ok {
				out = tmp
			} else {
				out = out[:start]
			}
		}
	}

	addLine := func(ia, ib int) {
		a, b, ok := clipSegment(verts[ia], verts[ib])
		if !ok || len(out)+2*recordBytes > maxBytes {
			return
		}
		start := len(out)
		tmp, okA := appendOutputVertex(out, a, recordBytes)
		if !okA {
			return
		}
		tmp, okB := appendOutputVertex(tmp, b, recordBytes)
		if !okB {
			out = out[:start]
			return
		}
		out = tmp
	}

	n := len(idx)
	switch mode {
	case "TRIANGLES":
		for i := 0; i+2 < n; i += 3 {
			addTriangle(idx[i], idx[i+1], idx[i+2])
		}
	case "TRIANGLE_STRIP", "LINE_STRIP":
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
		return nil, 0, fmt.Errorf("unsupported primitive mode %q", mode)
	}
	return out, outMode, nil
}

func minInt(a, b int) int {
	if a < b {
		return a
	}
	return b
}

func matMul(a, b *Mat4) Mat4 {
	var out Mat4
	for col := 0; col < 4; col++ {
		for row := 0; row < 4; row++ {
			sum := 0.0
			for k := 0; k < 4; k++ {
				sum += a[k*4+row] * b[col*4+k]
			}
			out[col*4+row] = sum
		}
	}
	return out
}

// cachedVertex is the parsed, layout-independent form of one mesh vertex.
type cachedVertex struct {
	px, py, pz float64
	u, v       float64
	r, g, b, a float64
	hasLight   bool
	lightU     float64
	lightV     float64
}

type batchResultKey struct {
	modelView      Mat4
	projection     Mat4
	colorModulator [4]float64
	chunkOffset    [3]float64
	skyDarken      float64
	gamma          float64
	recordBytes    int
}

type cachedMesh struct {
	revision int32
	vertices []cachedVertex
	indices  []int
	mode     string
	indexed  bool

	hasBounds                          bool
	minX, minY, minZ, maxX, maxY, maxZ float64
	cullMaxX, cullMaxY, cullMaxZ       float64

	lastUsed    uint64
	cachedValid bool
	cachedKey   batchResultKey
	cachedOut   []byte
}

func (m *cachedMesh) estimatedBytes() int64 {
	// cachedVertex is 10 float64 plus bool/padding; reserve 96 bytes each.
	return int64(len(m.vertices))*96 + int64(len(m.indices))*8 + 128
}

// meshCache stores parsed chunk meshes for one receiver connection.
type meshCache struct {
	entries   map[int64]*cachedMesh
	maxBytes  int64
	usedBytes int64
	frame     uint64
}

func newMeshCache(maxBytes int64) *meshCache {
	if maxBytes <= 0 {
		maxBytes = defaultCacheMB * 1024 * 1024
	}
	return &meshCache{entries: make(map[int64]*cachedMesh), maxBytes: maxBytes}
}

func (c *meshCache) lookup(id int64, revision int32) *cachedMesh {
	m := c.entries[id]
	if m == nil || m.revision != revision {
		return nil
	}
	m.lastUsed = c.frame
	return m
}

func (c *meshCache) store(id int64, m *cachedMesh) {
	if id == 0 || m == nil {
		return
	}
	if old := c.entries[id]; old != nil {
		c.usedBytes -= old.estimatedBytes()
		delete(c.entries, id)
	}
	size := m.estimatedBytes()
	if size > c.maxBytes {
		return
	}
	for c.usedBytes+size > c.maxBytes && len(c.entries) > 0 {
		var victimID int64
		var victim *cachedMesh
		for k, v := range c.entries {
			if v.lastUsed >= c.frame {
				continue
			}
			if victim == nil || v.lastUsed < victim.lastUsed {
				victimID, victim = k, v
			}
		}
		if victim == nil {
			break
		}
		c.usedBytes -= victim.estimatedBytes()
		delete(c.entries, victimID)
	}
	if c.usedBytes+size <= c.maxBytes {
		c.entries[id] = m
		c.usedBytes += size
	}
}

func buildCachedMesh(e *BatchEntry) (*cachedMesh, error) {
	if e.VertexCount <= 0 {
		return nil, errors.New("inline mesh has no vertices")
	}
	if e.VertexStride <= 0 || e.VertexStride > maxStride {
		return nil, fmt.Errorf("invalid vertex stride %d", e.VertexStride)
	}
	if e.VertexCount > maxInputVertices {
		return nil, fmt.Errorf("vertex count %d exceeds limit", e.VertexCount)
	}
	if len(e.VertexData) < e.VertexCount*e.VertexStride {
		return nil, fmt.Errorf("vertex buffer too short: %d < %d", len(e.VertexData), e.VertexCount*e.VertexStride)
	}
	l := buildLayout(e.Elements)
	if !l.hasPos {
		return nil, errors.New("inline mesh has no POSITION element")
	}
	if l.posOff+12 > e.VertexStride {
		return nil, errors.New("POSITION element exceeds vertex stride")
	}
	idxReq := &DrawRequest{
		ExplicitIndexCount: e.ExplicitIndexCount,
		IndexMode:          e.IndexMode,
		IndexData:          e.IndexData,
		VertexCount:        e.VertexCount,
	}
	idx, err := decodeIndices(idxReq)
	if err != nil {
		return nil, err
	}
	switch e.PrimitiveMode {
	case "TRIANGLES", "TRIANGLE_STRIP", "TRIANGLE_FAN", "QUADS":
	default:
		return nil, fmt.Errorf("unsupported chunk primitive mode %q", e.PrimitiveMode)
	}

	cm := &cachedMesh{
		revision: e.MeshRevision,
		vertices: make([]cachedVertex, e.VertexCount),
		indices:  idx,
		mode:     e.PrimitiveMode,
		indexed:  e.ExplicitIndexCount > 0,
	}
	minX, minY, minZ := math.Inf(1), math.Inf(1), math.Inf(1)
	maxX, maxY, maxZ := math.Inf(-1), math.Inf(-1), math.Inf(-1)
	for i := 0; i < e.VertexCount; i++ {
		base := i * e.VertexStride
		p := base + l.posOff
		if p+12 > len(e.VertexData) {
			return nil, errors.New("vertex position out of bounds")
		}
		px := float64(math.Float32frombits(readLE32(e.VertexData[p:])))
		py := float64(math.Float32frombits(readLE32(e.VertexData[p+4:])))
		pz := float64(math.Float32frombits(readLE32(e.VertexData[p+8:])))
		r, g, b, a, ok := readColor(e.VertexData, base, l)
		if !ok {
			return nil, errors.New("vertex color out of bounds")
		}
		cv := cachedVertex{px: px, py: py, pz: pz, r: r, g: g, b: b, a: a}
		if l.hasUV {
			u, okU := normalizedComponent(e.VertexData, base, l.uvOff, l.uvType, 0, 2)
			v, okV := normalizedComponent(e.VertexData, base, l.uvOff, l.uvType, 1, 2)
			if !okU || !okV {
				return nil, errors.New("vertex UV out of bounds")
			}
			cv.u, cv.v = u, v
		}
		if l.hasLight {
			lu, lv, okL := readLight(e.VertexData, base, l)
			if !okL {
				return nil, errors.New("vertex light coordinates out of bounds")
			}
			cv.hasLight = true
			cv.lightU, cv.lightV = lu, lv
		}
		cm.vertices[i] = cv
		if px < minX {
			minX = px
		}
		if py < minY {
			minY = py
		}
		if pz < minZ {
			minZ = pz
		}
		if px > maxX {
			maxX = px
		}
		if py > maxY {
			maxY = py
		}
		if pz > maxZ {
			maxZ = pz
		}
	}
	cm.hasBounds = true
	cm.minX, cm.minY, cm.minZ = minX, minY, minZ
	cm.maxX, cm.maxY, cm.maxZ = maxX, maxY, maxZ
	return cm, nil
}

// aabbCulled reports true when all 8 bounds corners are outside one clip plane.
// The corner offsets are clip-space positions of the chunk AABB.
func aabbCulled(mvp *Mat4, ox, oy, oz float64, cm *cachedMesh) bool {
	if !cm.hasBounds {
		return false
	}
	tx := mvp[0]*ox + mvp[4]*oy + mvp[8]*oz
	ty := mvp[1]*ox + mvp[5]*oy + mvp[9]*oz
	tz := mvp[2]*ox + mvp[6]*oy + mvp[10]*oz
	tw := mvp[3]*ox + mvp[7]*oy + mvp[11]*oz
	xs := [2]float64{cm.minX, cm.maxX}
	ys := [2]float64{cm.minY, cm.maxY}
	zs := [2]float64{cm.minZ, cm.maxZ}
	for _, plane := range clipPlanes {
		allOutside := true
		for _, x := range xs {
			for _, y := range ys {
				for _, z := range zs {
					cx := mvp[0]*x + mvp[4]*y + mvp[8]*z + mvp[12] + tx
					cy := mvp[1]*x + mvp[5]*y + mvp[9]*z + mvp[13] + ty
					cz := mvp[2]*x + mvp[6]*y + mvp[10]*z + mvp[14] + tz
					cw := mvp[3]*x + mvp[7]*y + mvp[11]*z + mvp[15] + tw
					d := cx*plane[0] + cy*plane[1] + cz*plane[2] + cw*plane[3]
					if d >= 0 {
						allOutside = false
						break
					}
				}
				if !allOutside {
					break
				}
			}
			if !allOutside {
				break
			}
		}
		if allOutside {
			return true
		}
	}
	return false
}

// ProcessBatch draws many cached chunk meshes with shared matrices and light.
// Inline meshes refresh the cache; cached entries reuse parsed vertices and,
// for a static camera, the previous clipped output.
func ProcessBatch(req *DrawBatchRequest, cache *meshCache) (res *DrawBatchResponse, err error) {
	defer func() {
		if r := recover(); r != nil {
			res = nil
			err = fmt.Errorf("receiver batch panic: %v", r)
		}
	}()
	if cache == nil {
		cache = newMeshCache(defaultCacheMB * 1024 * 1024)
	}
	cache.frame++

	recordBytes := outputVertexBytesTextured
	if req.Flags&flagOutputUntextured != 0 {
		recordBytes = outputVertexBytesUntextured
	}
	resp := &DrawBatchResponse{
		DrawID:      req.DrawID,
		RecordBytes: uint8(recordBytes),
		Entries:     make([]BatchEntryResult, len(req.Entries)),
	}
	combined := make([]byte, 0, 64*1024)
	mvp := matMul(&req.Projection, &req.ModelView)
	mod := req.ColorModulator
	skyDarken, gamma := req.SkyDarken, req.Gamma

	for i := range req.Entries {
		e := &req.Entries[i]
		var cm *cachedMesh
		if e.HasInlineMesh() {
			parsed, parseErr := buildCachedMesh(e)
			if parseErr != nil {
				resp.Entries[i] = BatchEntryResult{Status: statusError, Message: parseErr.Error()}
				continue
			}
			if e.MeshID != 0 {
				cache.store(e.MeshID, parsed)
			}
			parsed.lastUsed = cache.frame
			cm = parsed
		} else {
			cm = cache.lookup(e.MeshID, e.MeshRevision)
			if cm == nil {
				resp.Entries[i] = BatchEntryResult{
					Status:  statusMeshMissing,
					Message: fmt.Sprintf("mesh %d revision %d not cached", e.MeshID, e.MeshRevision),
				}
				continue
			}
		}
		if req.Entries[i].MeshID != 0 && !e.HasInlineMesh() {
			cm.lastUsed = cache.frame
		}

		key := batchResultKey{
			modelView:      req.ModelView,
			projection:     req.Projection,
			colorModulator: mod,
			chunkOffset:    e.ChunkOffset,
			skyDarken:      skyDarken,
			gamma:          gamma,
			recordBytes:    recordBytes,
		}
		if cm.cachedValid && cm.cachedKey == key {
			if len(combined)+len(cm.cachedOut) > maxBatchOutputBytes {
				resp.Entries[i] = BatchEntryResult{Status: statusError, Message: "batch output limit reached"}
				continue
			}
			start := len(combined) / recordBytes
			combined = append(combined, cm.cachedOut...)
			resp.Entries[i] = BatchEntryResult{
				Status:      statusOK,
				VertexStart: int32(start),
				VertexCount: int32(len(cm.cachedOut) / recordBytes),
			}
			continue
		}

		ox, oy, oz := e.ChunkOffset[0], e.ChunkOffset[1], e.ChunkOffset[2]
		var entryOut []byte
		if !aabbCulled(&mvp, ox, oy, oz, cm) && len(cm.vertices) > 0 {
			tx := mvp[0]*ox + mvp[4]*oy + mvp[8]*oz
			ty := mvp[1]*ox + mvp[5]*oy + mvp[9]*oz
			tz := mvp[2]*ox + mvp[6]*oy + mvp[10]*oz
			tw := mvp[3]*ox + mvp[7]*oy + mvp[11]*oz
			verts := make([]clipVertex, len(cm.vertices))
			for j, cv := range cm.vertices {
				cx := mvp[0]*cv.px + mvp[4]*cv.py + mvp[8]*cv.pz + mvp[12] + tx
				cy := mvp[1]*cv.px + mvp[5]*cv.py + mvp[9]*cv.pz + mvp[13] + ty
				cz := mvp[2]*cv.px + mvp[6]*cv.py + mvp[10]*cv.pz + mvp[14] + tz
				cw := mvp[3]*cv.px + mvp[7]*cv.py + mvp[11]*cv.pz + mvp[15] + tw
				r, g, b, a := cv.r*mod[0], cv.g*mod[1], cv.b*mod[2], cv.a*mod[3]
				if cv.hasLight {
					f := lightFactor(cv.lightU, cv.lightV, skyDarken, gamma)
					r *= f
					g *= f
					b *= f
				}
				verts[j] = clipVertex{
					X: cx, Y: cy, Z: cz, W: cw,
					U: cv.u, V: cv.v,
					R: clamp01(r), G: clamp01(g), B: clamp01(b), A: clamp01(a),
				}
			}
			remaining := maxBatchOutputBytes - len(combined)
			var mode uint8
			var drawErr error
			entryOut, mode, drawErr = renderGeometry(verts, cm.indices, cm.mode, cm.indexed, recordBytes, remaining)
			if drawErr != nil {
				resp.Entries[i] = BatchEntryResult{Status: statusError, Message: drawErr.Error()}
				continue
			}
			if mode != outTriangles {
				resp.Entries[i] = BatchEntryResult{Status: statusError, Message: "chunk mesh did not produce triangles"}
				continue
			}
		}
		if len(combined)+len(entryOut) > maxBatchOutputBytes {
			resp.Entries[i] = BatchEntryResult{Status: statusError, Message: "batch output limit reached"}
			continue
		}
		start := len(combined) / recordBytes
		combined = append(combined, entryOut...)
		resp.Entries[i] = BatchEntryResult{
			Status:      statusOK,
			VertexStart: int32(start),
			VertexCount: int32(len(entryOut) / recordBytes),
		}
		if len(entryOut) <= maxCachedResultBytes {
			cm.cachedValid = true
			cm.cachedKey = key
			cm.cachedOut = entryOut
		} else {
			cm.cachedValid = false
			cm.cachedOut = nil
		}
	}

	resp.VertexData = combined
	return resp, nil
}
