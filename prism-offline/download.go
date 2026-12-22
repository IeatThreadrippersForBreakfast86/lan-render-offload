package main

import (
	"context"
	"crypto/sha1"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"hash"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

const userAgent = "lanrender-prism-offline/1.4.0"

var httpClient = &http.Client{
	Transport: &http.Transport{
		Proxy:                 http.ProxyFromEnvironment,
		DialContext:           (&net.Dialer{Timeout: 20 * time.Second, KeepAlive: 30 * time.Second}).DialContext,
		MaxIdleConns:          100,
		MaxIdleConnsPerHost:   32,
		IdleConnTimeout:       90 * time.Second,
		TLSHandshakeTimeout:   20 * time.Second,
		ResponseHeaderTimeout: 60 * time.Second,
		ExpectContinueTimeout: time.Second,
		DisableCompression:    true,
	},
}

// fileSpec describes one file to download into the staging folder.
type fileSpec struct {
	URL    string
	Path   string // relative to the staging folder, with / separators
	SHA1   string
	SHA256 string
	Size   int64
	Source string
}

func sleepCtx(ctx context.Context, d time.Duration) error {
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-t.C:
		return nil
	}
}

func fetchBytes(ctx context.Context, rawURL string, maxBytes int64) ([]byte, error) {
	var lastErr error
	for attempt := 0; attempt < 4; attempt++ {
		if attempt > 0 {
			if err := sleepCtx(ctx, time.Duration(attempt)*time.Second); err != nil {
				return nil, err
			}
		}
		reqCtx, cancel := context.WithTimeout(ctx, 2*time.Minute)
		req, err := http.NewRequestWithContext(reqCtx, http.MethodGet, rawURL, nil)
		if err != nil {
			cancel()
			return nil, err
		}
		req.Header.Set("User-Agent", userAgent)
		resp, err := httpClient.Do(req)
		if err != nil {
			cancel()
			lastErr = fmt.Errorf("GET %s: %w", rawURL, err)
			if ctx.Err() != nil {
				return nil, ctx.Err()
			}
			continue
		}
		data, readErr := io.ReadAll(io.LimitReader(resp.Body, maxBytes+1))
		resp.Body.Close()
		cancel()
		if resp.StatusCode != http.StatusOK {
			lastErr = fmt.Errorf("GET %s: %s", rawURL, resp.Status)
			continue
		}
		if readErr != nil {
			lastErr = fmt.Errorf("GET %s: %w", rawURL, readErr)
			continue
		}
		if int64(len(data)) > maxBytes {
			return nil, fmt.Errorf("GET %s: response is larger than %d bytes", rawURL, maxBytes)
		}
		return data, nil
	}
	if lastErr == nil {
		lastErr = errors.New("download failed")
	}
	return nil, lastErr
}

func safeJoin(root, rel string) (string, error) {
	if rel == "" {
		return "", fmt.Errorf("empty relative path")
	}
	relOS := filepath.FromSlash(rel)
	if filepath.IsAbs(relOS) || strings.HasPrefix(rel, "/") || strings.HasPrefix(rel, "\\") || filepath.VolumeName(relOS) != "" {
		return "", fmt.Errorf("absolute path is not allowed: %q", rel)
	}
	clean := filepath.Clean(relOS)
	if clean == "." || clean == ".." || strings.HasPrefix(clean, ".."+string(filepath.Separator)) {
		return "", fmt.Errorf("path escapes the package folder: %q", rel)
	}
	return filepath.Join(root, clean), nil
}

func existingFileMatches(full string, spec fileSpec) bool {
	st, err := os.Stat(full)
	if err != nil || !st.Mode().IsRegular() {
		return false
	}
	if spec.Size > 0 {
		return st.Size() == spec.Size
	}
	if spec.SHA1 == "" && spec.SHA256 == "" {
		return st.Size() > 0
	}
	return false
}

// ensureFile downloads spec into root when it is missing. It verifies the size
// and hashes before it moves the file into place. It returns true when data
// was downloaded.
func ensureFile(ctx context.Context, root string, spec fileSpec) (bool, error) {
	if spec.URL == "" {
		return false, fmt.Errorf("no download URL for %s", spec.Path)
	}
	full, err := safeJoin(root, spec.Path)
	if err != nil {
		return false, err
	}
	if existingFileMatches(full, spec) {
		return false, nil
	}
	if err := os.MkdirAll(filepath.Dir(full), 0o755); err != nil {
		return false, err
	}
	part := full + ".part"
	var lastErr error
	for attempt := 0; attempt < 4; attempt++ {
		if attempt > 0 {
			if err := sleepCtx(ctx, time.Duration(attempt)*time.Second); err != nil {
				return false, err
			}
		}
		_ = os.Remove(part)
		err := func() error {
			reqCtx, cancel := context.WithTimeout(ctx, 20*time.Minute)
			defer cancel()
			req, err := http.NewRequestWithContext(reqCtx, http.MethodGet, spec.URL, nil)
			if err != nil {
				return err
			}
			req.Header.Set("User-Agent", userAgent)
			resp, err := httpClient.Do(req)
			if err != nil {
				return err
			}
			defer resp.Body.Close()
			if resp.StatusCode != http.StatusOK {
				return fmt.Errorf("HTTP %s", resp.Status)
			}
			f, err := os.Create(part)
			if err != nil {
				return err
			}
			writers := []io.Writer{f}
			var sha1h hash.Hash
			var sha256h hash.Hash
			if spec.SHA1 != "" {
				sha1h = sha1.New()
				writers = append(writers, sha1h)
			}
			if spec.SHA256 != "" {
				sha256h = sha256.New()
				writers = append(writers, sha256h)
			}
			buf := make([]byte, 256*1024)
			n, copyErr := io.CopyBuffer(io.MultiWriter(writers...), resp.Body, buf)
			closeErr := f.Close()
			if copyErr != nil {
				return copyErr
			}
			if closeErr != nil {
				return closeErr
			}
			if n == 0 {
				return errors.New("empty response")
			}
			if spec.Size > 0 && n != spec.Size {
				return fmt.Errorf("size %d, expected %d", n, spec.Size)
			}
			if sha1h != nil {
				got := hex.EncodeToString(sha1h.Sum(nil))
				if !strings.EqualFold(got, spec.SHA1) {
					return fmt.Errorf("SHA-1 %s, expected %s", got, spec.SHA1)
				}
			}
			if sha256h != nil {
				got := hex.EncodeToString(sha256h.Sum(nil))
				if !strings.EqualFold(got, spec.SHA256) {
					return fmt.Errorf("SHA-256 %s, expected %s", got, spec.SHA256)
				}
			}
			_ = os.Remove(full)
			return os.Rename(part, full)
		}()
		if err == nil {
			return true, nil
		}
		lastErr = err
		_ = os.Remove(part)
		if ctx.Err() != nil {
			return false, ctx.Err()
		}
	}
	return false, fmt.Errorf("download %s (%s): %w", spec.URL, spec.Path, lastErr)
}

func downloadAll(ctx context.Context, root string, specs []fileSpec, jobs int, label string) error {
	if len(specs) == 0 {
		return nil
	}
	if jobs < 1 {
		jobs = 1
	}
	seen := make(map[string]bool, len(specs))
	uniq := make([]fileSpec, 0, len(specs))
	for _, s := range specs {
		if seen[s.Path] {
			continue
		}
		seen[s.Path] = true
		uniq = append(uniq, s)
	}
	sort.Slice(uniq, func(i, j int) bool { return uniq[i].Path < uniq[j].Path })
	var totalBytes int64
	for _, s := range uniq {
		if s.Size > 0 {
			totalBytes += s.Size
		}
	}
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	var (
		wg        sync.WaitGroup
		mu        sync.Mutex
		firstErr  error
		done      atomic.Int64
		bytesDone atomic.Int64
	)
	setErr := func(err error) {
		mu.Lock()
		if firstErr == nil {
			firstErr = err
			cancel()
		}
		mu.Unlock()
	}
	progressDone := make(chan struct{})
	progressWG := make(chan struct{})
	go func() {
		defer close(progressWG)
		ticker := time.NewTicker(2 * time.Second)
		defer ticker.Stop()
		for {
			select {
			case <-progressDone:
				return
			case <-ticker.C:
				printProgress(label, done.Load(), int64(len(uniq)), bytesDone.Load(), totalBytes, false)
			}
		}
	}()
	ch := make(chan fileSpec)
	for i := 0; i < jobs; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for spec := range ch {
				if ctx.Err() != nil {
					continue
				}
				if _, err := ensureFile(ctx, root, spec); err != nil {
					setErr(err)
					continue
				}
				done.Add(1)
				if spec.Size > 0 {
					bytesDone.Add(spec.Size)
				}
			}
		}()
	}
feed:
	for _, spec := range uniq {
		select {
		case <-ctx.Done():
			break feed
		case ch <- spec:
		}
	}
	close(ch)
	wg.Wait()
	close(progressDone)
	<-progressWG
	printProgress(label, done.Load(), int64(len(uniq)), bytesDone.Load(), totalBytes, true)
	mu.Lock()
	err := firstErr
	mu.Unlock()
	if err == nil && ctx.Err() != nil {
		err = ctx.Err()
	}
	return err
}

func printProgress(label string, done, total, bytesDone, totalBytes int64, final bool) {
	var line string
	if totalBytes > 0 {
		line = fmt.Sprintf("%s: %d/%d files, %.1f/%.1f MiB", label, done, total,
			float64(bytesDone)/(1024*1024), float64(totalBytes)/(1024*1024))
	} else {
		line = fmt.Sprintf("%s: %d/%d files", label, done, total)
	}
	if len(line) < 90 {
		line += strings.Repeat(" ", 90-len(line))
	}
	if final {
		fmt.Fprintf(os.Stderr, "\r%s\n", line)
	} else {
		fmt.Fprintf(os.Stderr, "\r%s", line)
	}
}
