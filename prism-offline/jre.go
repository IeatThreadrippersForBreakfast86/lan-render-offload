package main

import (
	"archive/tar"
	"archive/zip"
	"compress/gzip"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"time"
)

type adoptiumInfo struct {
	OS      string
	Version string
	Name    string
	URL     string
	SHA256  string
	Size    int64
}

type adoptiumResponse []struct {
	Binary struct {
		Package struct {
			Name     string `json:"name"`
			Link     string `json:"link"`
			Checksum string `json:"checksum"`
			Size     int64  `json:"size"`
		} `json:"package"`
	} `json:"binary"`
	Version struct {
		OpenJDKVersion string `json:"openjdk_version"`
	} `json:"version"`
}

var jreFallbacks = map[string]adoptiumInfo{
	"linux": {
		OS:      "linux",
		Version: "21.0.13.1+2-LTS",
		Name:    "OpenJDK21U-jre_x64_linux_hotspot_21.0.13.1_2.tar.gz",
		URL:     "https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/OpenJDK21U-jre_x64_linux_hotspot_21.0.13.1_2.tar.gz",
		SHA256:  "18f44fab9065217f3ba61d0eef8a7b5f3c3713aa7293001b0d4ac10ede3850f0",
		Size:    52190567,
	},
	"windows": {
		OS:      "windows",
		Version: "21.0.13.1+2-LTS",
		Name:    "OpenJDK21U-jre_x64_windows_hotspot_21.0.13.1_2.zip",
		URL:     "https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/OpenJDK21U-jre_x64_windows_hotspot_21.0.13.1_2.zip",
		SHA256:  "e15ee1e54a5a3b38027a09cedfa87bc3348d7dd3ce50866dd3d9671d7fffc6c1",
		Size:    49108427,
	},
}

// resolveAdoptium finds the current Eclipse Temurin 21 JRE for goos. It uses
// the Adoptium API and falls back to a pinned release if the API is unreachable.
func resolveAdoptium(ctx context.Context, goos string) (adoptiumInfo, error) {
	api := "https://api.adoptium.net/v3/assets/latest/21/hotspot?architecture=x64&image_type=jre&os=" + goos + "&vendor=eclipse"
	data, err := fetchBytes(ctx, api, 4<<20)
	if err == nil {
		var resp adoptiumResponse
		if jsonErr := json.Unmarshal(data, &resp); jsonErr == nil && len(resp) > 0 {
			pkg := resp[0].Binary.Package
			if pkg.Link != "" && len(pkg.Checksum) == 64 && pkg.Name != "" {
				return adoptiumInfo{
					OS:      goos,
					Version: resp[0].Version.OpenJDKVersion,
					Name:    pkg.Name,
					URL:     pkg.Link,
					SHA256:  strings.ToLower(pkg.Checksum),
					Size:    pkg.Size,
				}, nil
			}
			err = errors.New("Adoptium response has no usable JRE package")
		} else if jsonErr != nil {
			err = jsonErr
		} else {
			err = errors.New("Adoptium response is empty")
		}
	}
	if fb, ok := jreFallbacks[goos]; ok {
		fmt.Fprintf(os.Stderr, "warning: Adoptium lookup failed (%v); using pinned Java runtime URL\n", err)
		return fb, nil
	}
	return adoptiumInfo{}, fmt.Errorf("cannot resolve Java 21 JRE for %s: %w", goos, err)
}

func extractZip(zipPath, destDir string) error {
	r, err := zip.OpenReader(zipPath)
	if err != nil {
		return err
	}
	defer r.Close()
	if err := os.MkdirAll(destDir, 0o755); err != nil {
		return err
	}
	for _, f := range r.File {
		target, err := safeJoin(destDir, f.Name)
		if err != nil {
			return fmt.Errorf("zip entry %q: %w", f.Name, err)
		}
		if f.FileInfo().IsDir() {
			if err := os.MkdirAll(target, 0o755); err != nil {
				return err
			}
			continue
		}
		if err := os.MkdirAll(filepath.Dir(target), 0o755); err != nil {
			return err
		}
		rc, err := f.Open()
		if err != nil {
			return err
		}
		mode := f.Mode().Perm()
		if mode == 0 {
			mode = 0o644
		}
		out, err := os.OpenFile(target, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, mode|0o200)
		if err != nil {
			rc.Close()
			return err
		}
		_, copyErr := io.Copy(out, rc)
		closeErr := out.Close()
		rc.Close()
		if copyErr != nil {
			return copyErr
		}
		if closeErr != nil {
			return closeErr
		}
	}
	return nil
}

func extractTarGz(tarPath, destDir string) error {
	f, err := os.Open(tarPath)
	if err != nil {
		return err
	}
	defer f.Close()
	gz, err := gzip.NewReader(f)
	if err != nil {
		return err
	}
	defer gz.Close()
	if err := os.MkdirAll(destDir, 0o755); err != nil {
		return err
	}
	tr := tar.NewReader(gz)
	for {
		hdr, err := tr.Next()
		if err == io.EOF {
			break
		}
		if err != nil {
			return err
		}
		target, err := safeJoin(destDir, hdr.Name)
		if err != nil {
			return fmt.Errorf("tar entry %q: %w", hdr.Name, err)
		}
		switch hdr.Typeflag {
		case tar.TypeDir:
			if err := os.MkdirAll(target, 0o755); err != nil {
				return err
			}
		case tar.TypeReg:
			if err := os.MkdirAll(filepath.Dir(target), 0o755); err != nil {
				return err
			}
			mode := os.FileMode(hdr.Mode).Perm()
			if mode == 0 {
				mode = 0o644
			}
			out, err := os.OpenFile(target, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, mode|0o200)
			if err != nil {
				return err
			}
			_, copyErr := io.Copy(out, tr)
			closeErr := out.Close()
			if copyErr != nil {
				return copyErr
			}
			if closeErr != nil {
				return closeErr
			}
			if err := os.Chmod(target, mode); err != nil {
				return err
			}
		case tar.TypeSymlink:
			if err := os.MkdirAll(filepath.Dir(target), 0o755); err != nil {
				return err
			}
			_ = os.Remove(target)
			if err := os.Symlink(hdr.Linkname, target); err != nil {
				return err
			}
		default:
			// PAX headers and other metadata entries need no action.
		}
	}
	return nil
}

func findJavaExecutable(root, exeName string) (string, error) {
	found := ""
	err := filepath.WalkDir(root, func(path string, d fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if !d.IsDir() && strings.EqualFold(d.Name(), exeName) && strings.EqualFold(filepath.Base(filepath.Dir(path)), "bin") {
			found = path
			return filepath.SkipAll
		}
		return nil
	})
	if err != nil {
		return "", err
	}
	if found == "" {
		return "", fmt.Errorf("%s was not found under %s", exeName, root)
	}
	return found, nil
}

func runJavaVersion(ctx context.Context, java string) (string, error) {
	cctx, cancel := context.WithTimeout(ctx, 30*time.Second)
	defer cancel()
	cmd := exec.CommandContext(cctx, java, "-version")
	out, err := cmd.CombinedOutput()
	text := strings.TrimSpace(string(out))
	if err != nil {
		return text, fmt.Errorf("%s -version failed: %w: %s", java, err, text)
	}
	first := ""
	if lines := strings.Split(text, "\n"); len(lines) > 0 {
		first = strings.TrimSpace(lines[0])
	}
	return first, nil
}
