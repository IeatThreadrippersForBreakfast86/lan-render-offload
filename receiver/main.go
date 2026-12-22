// LAN Render Offload receiver. Runs on Windows 11 (or any OS with Go) and
// performs geometry, matrix, clipping, projection and lighting math for the
// Minecraft mod.
package main

import (
	"bufio"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"net"
	"os"
	"os/signal"
	"runtime"
	"sync/atomic"
	"syscall"
	"time"
)

type serverStats struct {
	connections atomic.Int64
	draws       atomic.Int64
	failed      atomic.Int64
	vertsIn     atomic.Int64
	vertsOut    atomic.Int64
	bytesIn     atomic.Int64
	bytesOut    atomic.Int64
	nanos       atomic.Int64
}

func main() {
	listen := flag.String("listen", ":25570", "TCP address to listen on")
	token := flag.String("token", "", "shared secret; clients must send the same token")
	quiet := flag.Bool("quiet", false, "disable periodic statistics")
	cacheMB := flag.Int("cache-mb", defaultCacheMB, "max MB of cached chunk meshes per connection")
	flag.Parse()

	log.SetFlags(log.LstdFlags | log.Lmicroseconds)
	log.Printf("LAN Render Offload receiver %s (%s/%s)", "v2", runtime.GOOS, runtime.GOARCH)

	listener, err := net.Listen("tcp", *listen)
	if err != nil {
		log.Fatalf("listen %s: %v", *listen, err)
	}
	log.Printf("Listening on %s (token %s)", listener.Addr(), map[bool]string{true: "disabled", false: "enabled"}[*token == ""])

	stats := &serverStats{}
	if !*quiet {
		go statsLoop(stats)
	}

	sig := make(chan os.Signal, 1)
	signal.Notify(sig, os.Interrupt, syscall.SIGTERM)
	go func() {
		<-sig
		_ = listener.Close()
	}()

	for {
		conn, err := listener.Accept()
		if err != nil {
			if errors.Is(err, net.ErrClosed) {
				return
			}
			log.Printf("accept: %v", err)
			continue
		}
		go handleConn(conn, *token, *cacheMB, stats)
	}
}

func statsLoop(stats *serverStats) {
	ticker := time.NewTicker(5 * time.Second)
	defer ticker.Stop()
	lastDraws := int64(0)
	for range ticker.C {
		draws := stats.draws.Load()
		if draws == 0 {
			continue
		}
		delta := draws - lastDraws
		lastDraws = draws
		avgMs := float64(0)
		if draws > 0 {
			avgMs = float64(stats.nanos.Load()) / float64(draws) / 1e6
		}
		log.Printf("stats: draws=%d (+%d/5s) failed=%d vertsIn=%d vertsOut=%d in=%.1fMiB out=%.1fMiB avg=%.2fms",
			draws, delta, stats.failed.Load(),
			stats.vertsIn.Load(), stats.vertsOut.Load(),
			float64(stats.bytesIn.Load())/(1024*1024), float64(stats.bytesOut.Load())/(1024*1024), avgMs)
	}
}

func handleConn(conn net.Conn, requiredToken string, cacheMB int, stats *serverStats) {
	defer conn.Close()
	remote := conn.RemoteAddr().String()
	reader := bufio.NewReaderSize(conn, 256*1024)
	writer := bufio.NewWriterSize(conn, 256*1024)

	_ = conn.SetReadDeadline(time.Now().Add(15 * time.Second))
	first, err := readFrame(reader)
	if err != nil {
		log.Printf("%s: handshake read: %v", remote, err)
		return
	}
	if first.Type != tHello {
		log.Printf("%s: expected HELLO, got type %d", remote, first.Type)
		return
	}
	version, token, name, err := decodeHelloPayload(first.Payload)
	if err != nil {
		log.Printf("%s: bad HELLO: %v", remote, err)
		return
	}
	if version != protocolVersion {
		_ = writeFrame(writer, tWelcome, encodeWelcomePayload(2, fmt.Sprintf("protocol mismatch: receiver=%d client=%d", protocolVersion, version)), false)
		_ = writer.Flush()
		return
	}
	if token != requiredToken {
		_ = writeFrame(writer, tWelcome, encodeWelcomePayload(1, "authentication failed"), false)
		_ = writer.Flush()
		log.Printf("%s: rejected client %q: bad token", remote, name)
		return
	}
	if err := writeFrame(writer, tWelcome, encodeWelcomePayload(0, "ok"), false); err != nil {
		log.Printf("%s: welcome write: %v", remote, err)
		return
	}
	if err := writer.Flush(); err != nil {
		log.Printf("%s: welcome flush: %v", remote, err)
		return
	}
	_ = conn.SetReadDeadline(time.Time{})
	cache := newMeshCache(int64(cacheMB) << 20)
	stats.connections.Add(1)
	log.Printf("%s: client %q connected (protocol %d)", remote, name, version)
	defer log.Printf("%s: client %q disconnected", remote, name)

	for {
		frame, err := readFrame(reader)
		if err != nil {
			if !errors.Is(err, io.EOF) {
				log.Printf("%s: read: %v", remote, err)
			}
			return
		}
		switch frame.Type {
		case tPing:
			if len(frame.Payload) != 8 {
				log.Printf("%s: bad ping length", remote)
				return
			}
			if err := writeFrame(writer, tPong, frame.Payload, false); err != nil {
				return
			}
			if err := writer.Flush(); err != nil {
				return
			}
		case tDrawRequest:
			handleDraw(frame.Payload, writer, stats)
			if err := writer.Flush(); err != nil {
				log.Printf("%s: flush: %v", remote, err)
				return
			}
		case tDrawBatchRequest:
			handleBatch(frame.Payload, writer, stats, cache)
			if err := writer.Flush(); err != nil {
				log.Printf("%s: flush: %v", remote, err)
				return
			}
		default:
			log.Printf("%s: unknown message type %d", remote, frame.Type)
			return
		}
	}
}

func handleBatch(payload []byte, writer *bufio.Writer, stats *serverStats, cache *meshCache) {
	req, err := decodeBatchRequest(payload)
	if err != nil {
		log.Printf("bad batch request: %v", err)
		_ = writeFrame(writer, tDrawBatchResponse, encodeBatchResponse(&DrawBatchResponse{
			DrawID: 0, Error: true, Message: err.Error(), RecordBytes: outputVertexBytesTextured,
		}), true)
		stats.failed.Add(1)
		return
	}
	start := time.Now()
	stats.bytesIn.Add(int64(len(payload)))
	res, err := ProcessBatch(req, cache)
	if err != nil {
		stats.failed.Add(1)
		res = &DrawBatchResponse{
			DrawID: req.DrawID, Error: true, Message: err.Error(),
			RecordBytes: outputVertexBytesTextured, Entries: make([]BatchEntryResult, len(req.Entries)),
		}
	} else {
		stats.draws.Add(1)
		res.DrawID = req.DrawID
		stats.vertsOut.Add(int64(len(res.VertexData) / int(res.RecordBytes)))
		for i := range req.Entries {
			if req.Entries[i].HasInlineMesh() {
				stats.vertsIn.Add(int64(req.Entries[i].VertexCount))
			}
		}
	}
	stats.nanos.Add(time.Since(start).Nanoseconds())
	compress := req.Flags&flagResponseUncompressed == 0
	if err := writeFrame(writer, tDrawBatchResponse, encodeBatchResponse(res), compress); err != nil {
		log.Printf("batch response write: %v", err)
	}
}

func handleDraw(payload []byte, writer *bufio.Writer, stats *serverStats) {
	req, err := decodeDrawRequest(payload)
	if err != nil {
		log.Printf("bad draw request: %v", err)
		// We do not know the draw id, so use zero; the client treats an id
		// mismatch as a connection failure.
		_ = writeFrame(writer, tDrawResponse, encodeDrawResponse(&DrawResponse{DrawID: 0, Error: true, RecordBytes: outputVertexBytesTextured, Message: err.Error()}), true)
		stats.failed.Add(1)
		return
	}
	start := time.Now()
	stats.bytesIn.Add(int64(len(payload)))
	stats.vertsIn.Add(int64(req.VertexCount))
	res, err := ProcessDraw(req)
	if err != nil {
		stats.failed.Add(1)
		res = &DrawResponse{DrawID: req.DrawID, Error: true, Message: err.Error()}
	} else {
		stats.draws.Add(1)
		stats.vertsOut.Add(int64(res.VertexCount))
		res.DrawID = req.DrawID
	}
	stats.nanos.Add(time.Since(start).Nanoseconds())
	compress := req.Flags&flagResponseUncompressed == 0
	if err := writeFrame(writer, tDrawResponse, encodeDrawResponse(res), compress); err != nil {
		log.Printf("draw response write: %v", err)
	}
}
