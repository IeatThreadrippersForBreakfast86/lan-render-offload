package main

import (
	"bytes"
	"compress/zlib"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"math"
)

const (
	protocolVersion = 1

	tHello        = 1
	tWelcome      = 2
	tDrawRequest  = 3
	tDrawResponse = 4
	tPing         = 5
	tPong         = 6

	usagePosition = 0
	usageNormal   = 1
	usageColor    = 2
	usageUV       = 3
	usageGeneric  = 4

	typeFloat  = 0
	typeUByte  = 1
	typeByte   = 2
	typeUShort = 3
	typeShort  = 4
	typeUInt   = 5
	typeInt    = 6

	outTriangles = 0
	outLines     = 1

	outputVertexBytes = 24

	maxFrameBytes        = 160 * 1024 * 1024
	maxUncompressedBytes = 160 * 1024 * 1024
	compressThreshold    = 256
)

// Element describes one attribute inside a vertex. It mirrors
// Protocol.Element in the mod.
type Element struct {
	Offset  uint8
	Type    uint8
	Usage   uint8
	UVIndex uint8
	Count   uint8
}

// DrawRequest is a single batch of geometry to process.
type DrawRequest struct {
	DrawID             int64
	Flags              int32
	ViewportWidth      int32
	ViewportHeight     int32
	SkyDarken          float64
	Gamma              float64
	ColorModulator     [4]float64
	ModelView          Mat4
	Projection         Mat4
	ChunkOffset        [3]float64
	Texture            string
	RenderType         string
	PrimitiveMode      string
	IndexMode          string
	VertexCount        int
	VertexStride       int
	ExplicitIndexCount int
	Elements           []Element
	VertexData         []byte
	IndexData          []byte
}

// DrawResponse carries final, draw-ready vertices back to the mod.
type DrawResponse struct {
	DrawID      int64
	Error       bool
	OutputMode  uint8
	VertexCount int
	VertexData  []byte
	Message     string
}

// Frame is one TCP message.
type Frame struct {
	Type    byte
	Payload []byte
}

func writeFrame(w io.Writer, frameType byte, payload []byte, compress bool) error {
	flag := byte(0)
	data := payload
	if compress && len(payload) >= compressThreshold {
		var buf bytes.Buffer
		zw, err := zlib.NewWriterLevel(&buf, zlib.BestSpeed)
		if err != nil {
			return err
		}
		if _, err := zw.Write(payload); err != nil {
			return err
		}
		if err := zw.Close(); err != nil {
			return err
		}
		if buf.Len() < len(payload) {
			flag = 1
			data = buf.Bytes()
		}
	}
	total := 6 + len(data)
	var header [10]byte
	binary.BigEndian.PutUint32(header[0:4], uint32(total))
	header[4] = frameType
	header[5] = flag
	binary.BigEndian.PutUint32(header[6:10], uint32(len(payload)))
	if _, err := w.Write(header[:]); err != nil {
		return err
	}
	_, err := w.Write(data)
	return err
}

func readFrame(r io.Reader) (*Frame, error) {
	var header [10]byte
	if _, err := io.ReadFull(r, header[:4]); err != nil {
		if errors.Is(err, io.EOF) || errors.Is(err, io.ErrUnexpectedEOF) {
			return nil, io.EOF
		}
		return nil, err
	}
	total := int(binary.BigEndian.Uint32(header[0:4]))
	if total < 6 || total > maxFrameBytes+6 {
		return nil, fmt.Errorf("invalid frame length %d", total)
	}
	if _, err := io.ReadFull(r, header[4:10]); err != nil {
		return nil, err
	}
	frameType := header[4]
	flag := header[5]
	uncompressed := int(binary.BigEndian.Uint32(header[6:10]))
	if uncompressed < 0 || uncompressed > maxUncompressedBytes {
		return nil, fmt.Errorf("invalid uncompressed length %d", uncompressed)
	}
	data := make([]byte, total-6)
	if _, err := io.ReadFull(r, data); err != nil {
		return nil, err
	}
	switch flag {
	case 0:
		if len(data) != uncompressed {
			return nil, errors.New("uncompressed frame length mismatch")
		}
		return &Frame{Type: frameType, Payload: data}, nil
	case 1:
		zr, err := zlib.NewReader(bytes.NewReader(data))
		if err != nil {
			return nil, err
		}
		payload, err := io.ReadAll(io.LimitReader(zr, int64(uncompressed)+1))
		closeErr := zr.Close()
		if err != nil {
			return nil, err
		}
		if closeErr != nil {
			return nil, closeErr
		}
		if len(payload) != uncompressed {
			return nil, fmt.Errorf("compressed payload is %d bytes, expected %d", len(payload), uncompressed)
		}
		return &Frame{Type: frameType, Payload: payload}, nil
	default:
		return nil, fmt.Errorf("unknown compression flag %d", flag)
	}
}

// byteReader reads big-endian scalars from a payload.
type byteReader struct {
	data []byte
	off  int
}

func (r *byteReader) remaining() int { return len(r.data) - r.off }

func (r *byteReader) take(n int) ([]byte, error) {
	if n < 0 || n > r.remaining() {
		return nil, io.ErrUnexpectedEOF
	}
	out := r.data[r.off : r.off+n]
	r.off += n
	return out, nil
}

func (r *byteReader) u8() (byte, error) {
	b, err := r.take(1)
	if err != nil {
		return 0, err
	}
	return b[0], nil
}

func (r *byteReader) i32() (int32, error) {
	b, err := r.take(4)
	if err != nil {
		return 0, err
	}
	return int32(binary.BigEndian.Uint32(b)), nil
}

func (r *byteReader) i64() (int64, error) {
	b, err := r.take(8)
	if err != nil {
		return 0, err
	}
	return int64(binary.BigEndian.Uint64(b)), nil
}

func (r *byteReader) f32() (float32, error) {
	b, err := r.take(4)
	if err != nil {
		return 0, err
	}
	return math.Float32frombits(binary.BigEndian.Uint32(b)), nil
}

func (r *byteReader) str(max int) (string, error) {
	n, err := r.i32()
	if err != nil {
		return "", err
	}
	if n < 0 || int(n) > max {
		return "", fmt.Errorf("invalid string length %d", n)
	}
	b, err := r.take(int(n))
	if err != nil {
		return "", err
	}
	return string(b), nil
}

func (r *byteReader) blob(max int) ([]byte, error) {
	n, err := r.i32()
	if err != nil {
		return nil, err
	}
	if n < 0 || int(n) > max {
		return nil, fmt.Errorf("invalid blob length %d", n)
	}
	b, err := r.take(int(n))
	if err != nil {
		return nil, err
	}
	out := make([]byte, len(b))
	copy(out, b)
	return out, nil
}

// byteWriter writes big-endian scalars into a payload.
type byteWriter struct {
	buf bytes.Buffer
}

func (w *byteWriter) u8(v byte) { w.buf.WriteByte(v) }
func (w *byteWriter) i32(v int32) {
	var b [4]byte
	binary.BigEndian.PutUint32(b[:], uint32(v))
	w.buf.Write(b[:])
}
func (w *byteWriter) i64(v int64) {
	var b [8]byte
	binary.BigEndian.PutUint64(b[:], uint64(v))
	w.buf.Write(b[:])
}
func (w *byteWriter) bytes(v []byte) {
	w.buf.Write(v)
}
func (w *byteWriter) str(v string) {
	w.i32(int32(len(v)))
	w.buf.WriteString(v)
}

func encodeHelloPayload(version int32, token, name string) []byte {
	var w byteWriter
	w.i32(version)
	w.str(token)
	w.str(name)
	return w.buf.Bytes()
}

func decodeHelloPayload(payload []byte) (version int32, token, name string, err error) {
	r := byteReader{data: payload}
	if version, err = r.i32(); err != nil {
		return
	}
	if token, err = r.str(4096); err != nil {
		return
	}
	if name, err = r.str(4096); err != nil {
		return
	}
	if r.remaining() != 0 {
		err = errors.New("trailing bytes in hello")
	}
	return
}

func encodeWelcomePayload(status byte, message string) []byte {
	var w byteWriter
	w.u8(status)
	w.str(message)
	return w.buf.Bytes()
}

func decodeDrawRequest(payload []byte) (*DrawRequest, error) {
	r := byteReader{data: payload}
	req := &DrawRequest{}
	var err error
	if req.DrawID, err = r.i64(); err != nil {
		return nil, err
	}
	if req.Flags, err = r.i32(); err != nil {
		return nil, err
	}
	if req.ViewportWidth, err = r.i32(); err != nil {
		return nil, err
	}
	if req.ViewportHeight, err = r.i32(); err != nil {
		return nil, err
	}
	sky, err := r.f32()
	if err != nil {
		return nil, err
	}
	req.SkyDarken = float64(sky)
	gamma, err := r.f32()
	if err != nil {
		return nil, err
	}
	req.Gamma = float64(gamma)
	for i := 0; i < 4; i++ {
		v, e := r.f32()
		if e != nil {
			return nil, e
		}
		req.ColorModulator[i] = float64(v)
	}
	for i := 0; i < 16; i++ {
		v, e := r.f32()
		if e != nil {
			return nil, e
		}
		req.ModelView[i] = float64(v)
	}
	for i := 0; i < 16; i++ {
		v, e := r.f32()
		if e != nil {
			return nil, e
		}
		req.Projection[i] = float64(v)
	}
	for i := 0; i < 3; i++ {
		v, e := r.f32()
		if e != nil {
			return nil, e
		}
		req.ChunkOffset[i] = float64(v)
	}
	if req.Texture, err = r.str(4096); err != nil {
		return nil, err
	}
	if req.RenderType, err = r.str(4096); err != nil {
		return nil, err
	}
	if req.PrimitiveMode, err = r.str(64); err != nil {
		return nil, err
	}
	if req.IndexMode, err = r.str(16); err != nil {
		return nil, err
	}
	vc, err := r.i32()
	if err != nil {
		return nil, err
	}
	vs, err := r.i32()
	if err != nil {
		return nil, err
	}
	ic, err := r.i32()
	if err != nil {
		return nil, err
	}
	ec, err := r.i32()
	if err != nil {
		return nil, err
	}
	if vc < 0 || vs <= 0 || ic < 0 || ec < 0 || ec > 32 {
		return nil, fmt.Errorf("invalid counts vertices=%d stride=%d indices=%d elements=%d", vc, vs, ic, ec)
	}
	req.VertexCount = int(vc)
	req.VertexStride = int(vs)
	req.ExplicitIndexCount = int(ic)
	req.Elements = make([]Element, ec)
	for i := range req.Elements {
		off, e := r.u8()
		if e != nil {
			return nil, e
		}
		typ, e := r.u8()
		if e != nil {
			return nil, e
		}
		usage, e := r.u8()
		if e != nil {
			return nil, e
		}
		uv, e := r.u8()
		if e != nil {
			return nil, e
		}
		count, e := r.u8()
		if e != nil {
			return nil, e
		}
		req.Elements[i] = Element{Offset: off, Type: typ, Usage: usage, UVIndex: uv, Count: count}
	}
	if req.VertexData, err = r.blob(96 * 1024 * 1024); err != nil {
		return nil, err
	}
	if req.IndexData, err = r.blob(32 * 1024 * 1024); err != nil {
		return nil, err
	}
	if r.remaining() != 0 {
		return nil, errors.New("trailing bytes in draw request")
	}
	return req, nil
}

func encodeDrawResponse(res *DrawResponse) []byte {
	var w byteWriter
	w.i64(res.DrawID)
	if res.Error {
		w.u8(1)
	} else {
		w.u8(0)
	}
	w.u8(res.OutputMode)
	w.i32(int32(res.VertexCount))
	w.i32(int32(len(res.VertexData)))
	w.bytes(res.VertexData)
	w.str(res.Message)
	return w.buf.Bytes()
}
