package main

import (
	"archive/tar"
	"archive/zip"
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"sort"
	"strings"
	"time"
)

const (
	mcVersion       = "1.21.1"
	neoVersion      = "21.1.268"
	lwjglVersion    = "3.3.3"
	neoformVersion  = "1.21.1-20240808.144430"
	modVersion      = "0.2.0"
	modJarName      = "lanrender-0.2.0.jar"
	prismMetaBase   = "https://meta.prismlauncher.org/v1/"
	assetObjectBase = "https://resources.download.minecraft.net/"
)

type buildOptions struct {
	OutDir string
	ModJar string
	Jobs   int
	Keep   bool
}

type metaArtifact struct {
	Path string `json:"path"`
	SHA1 string `json:"sha1"`
	Size int64  `json:"size"`
	URL  string `json:"url"`
}

type metaDownloads struct {
	Artifact *metaArtifact `json:"artifact"`
}

type metaLibrary struct {
	Name      string        `json:"name"`
	URL       string        `json:"url"`
	Downloads metaDownloads `json:"downloads"`
}

type metaAssetIndex struct {
	ID   string `json:"id"`
	SHA1 string `json:"sha1"`
	Size int64  `json:"size"`
	URL  string `json:"url"`
}

type prismMeta struct {
	UID        string          `json:"uid"`
	Version    string          `json:"version"`
	Name       string          `json:"name"`
	Libraries  []metaLibrary   `json:"libraries"`
	MavenFiles []metaLibrary   `json:"mavenFiles"`
	MainJar    *metaLibrary    `json:"mainJar"`
	AssetIndex *metaAssetIndex `json:"assetIndex"`
}

type metaSource struct {
	UID  string
	Want string
	URL  string
	Raw  []byte
	Meta prismMeta
}

type assetIndexFile struct {
	Objects map[string]struct {
		Hash string `json:"hash"`
		Size int64  `json:"size"`
	} `json:"objects"`
}

type packRequirement struct {
	Equals   string `json:"equals,omitempty"`
	Suggests string `json:"suggests,omitempty"`
	UID      string `json:"uid"`
}

type packComponent struct {
	CachedName     string            `json:"cachedName,omitempty"`
	CachedVersion  string            `json:"cachedVersion,omitempty"`
	CachedRequires []packRequirement `json:"cachedRequires,omitempty"`
	CachedVolatile bool              `json:"cachedVolatile,omitempty"`
	DependencyOnly bool              `json:"dependencyOnly,omitempty"`
	Important      bool              `json:"important,omitempty"`
	UID            string            `json:"uid"`
	Version        string            `json:"version"`
}

type mmcPack struct {
	Components    []packComponent `json:"components"`
	FormatVersion int             `json:"formatVersion"`
}

func logStep(format string, args ...any) {
	fmt.Fprintf(os.Stderr, "[%s] %s\n", time.Now().Format("15:04:05"), fmt.Sprintf(format, args...))
}

// mavenPath turns a Maven coordinate (group:artifact:version[:classifier][@ext])
// into the path below libraries/ that Prism Launcher uses.
func mavenPath(spec string) (string, error) {
	ext := "jar"
	if i := strings.LastIndex(spec, "@"); i >= 0 {
		ext = spec[i+1:]
		spec = spec[:i]
	}
	if ext == "" {
		return "", fmt.Errorf("missing extension in Maven coordinate %q", spec)
	}
	parts := strings.Split(spec, ":")
	if len(parts) < 3 || len(parts) > 4 {
		return "", fmt.Errorf("bad Maven coordinate %q", spec)
	}
	group, artifact, version := parts[0], parts[1], parts[2]
	classifier := ""
	if len(parts) == 4 {
		classifier = parts[3]
	}
	if group == "" || artifact == "" || version == "" {
		return "", fmt.Errorf("bad Maven coordinate %q", spec)
	}
	file := artifact + "-" + version
	if classifier != "" {
		file += "-" + classifier
	}
	file += "." + ext
	return strings.ReplaceAll(group, ".", "/") + "/" + artifact + "/" + version + "/" + file, nil
}

func buildPackage(ctx context.Context, opts buildOptions) (string, error) {
	start := time.Now()
	if opts.Jobs < 1 {
		opts.Jobs = 16
	}
	outDir, err := filepath.Abs(opts.OutDir)
	if err != nil {
		return "", err
	}
	if opts.ModJar == "" {
		return "", errors.New("no mod jar selected")
	}
	stageDir := filepath.Join(outDir, "stage")
	workDir := filepath.Join(outDir, "work")
	tarPath := filepath.Join(outDir, "prism-pack.tar")
	if err := os.MkdirAll(stageDir, 0o755); err != nil {
		return "", err
	}
	if err := os.MkdirAll(workDir, 0o755); err != nil {
		return "", err
	}
	success := false
	defer func() {
		if !success {
			logStep("Build did not finish. Downloaded files are kept in %s; run the same command again to resume.", outDir)
		}
	}()

	sources := []metaSource{
		{UID: "net.minecraft", Want: mcVersion, URL: prismMetaBase + "net.minecraft/" + mcVersion + ".json"},
		{UID: "org.lwjgl3", Want: lwjglVersion, URL: prismMetaBase + "org.lwjgl3/" + lwjglVersion + ".json"},
		{UID: "net.neoforged", Want: neoVersion, URL: prismMetaBase + "net.neoforged/" + neoVersion + ".json"},
	}
	for i := range sources {
		s := &sources[i]
		logStep("Fetching Prism metadata: %s %s", s.UID, s.Want)
		raw, err := fetchBytes(ctx, s.URL, 8<<20)
		if err != nil {
			return "", err
		}
		if err := json.Unmarshal(raw, &s.Meta); err != nil {
			return "", fmt.Errorf("parse metadata %s: %w", s.UID, err)
		}
		if s.Meta.UID != s.UID || s.Meta.Version != s.Want {
			return "", fmt.Errorf("metadata %s returned uid %q version %q, expected %q %q", s.URL, s.Meta.UID, s.Meta.Version, s.UID, s.Want)
		}
		s.Raw = raw
	}
	mcMeta := &sources[0].Meta

	// Download every library artifact that Prism meta lists for the three
	// components: Minecraft, LWJGL 3 and NeoForge (including mavenFiles).
	specByPath := make(map[string]fileSpec)
	installerPath := ""
	addLib := func(lib metaLibrary, source string) error {
		art := lib.Downloads.Artifact
		if art == nil || art.URL == "" {
			return fmt.Errorf("%s: library %s has no artifact download", source, lib.Name)
		}
		rel := art.Path
		if rel == "" {
			var err error
			rel, err = mavenPath(lib.Name)
			if err != nil {
				return fmt.Errorf("%s: %w", source, err)
			}
		}
		fullRel := "libraries/" + rel
		if _, err := safeJoin(stageDir, fullRel); err != nil {
			return fmt.Errorf("%s: %w", source, err)
		}
		spec := fileSpec{
			URL:    art.URL,
			Path:   fullRel,
			SHA1:   art.SHA1,
			Size:   art.Size,
			Source: source + " " + lib.Name,
		}
		if prev, ok := specByPath[fullRel]; ok {
			if prev.SHA1 != "" && spec.SHA1 != "" && !strings.EqualFold(prev.SHA1, spec.SHA1) {
				return fmt.Errorf("two artifacts use %s: %s and %s", fullRel, prev.Source, spec.Source)
			}
			return nil
		}
		specByPath[fullRel] = spec
		if lib.Name == "net.neoforged:neoforge:"+neoVersion+":installer" {
			installerPath = fullRel
		}
		return nil
	}
	for _, m := range []*prismMeta{&sources[0].Meta, &sources[1].Meta, &sources[2].Meta} {
		for _, lib := range m.Libraries {
			if err := addLib(lib, m.UID+" libraries"); err != nil {
				return "", err
			}
		}
		for _, lib := range m.MavenFiles {
			if err := addLib(lib, m.UID+" mavenFiles"); err != nil {
				return "", err
			}
		}
		if m.MainJar != nil {
			if err := addLib(*m.MainJar, m.UID+" mainJar"); err != nil {
				return "", err
			}
		}
	}
	if installerPath == "" {
		return "", fmt.Errorf("NeoForge installer jar is missing from the %s metadata", neoVersion)
	}
	librarySpecs := make([]fileSpec, 0, len(specByPath))
	var libraryBytes int64
	for _, s := range specByPath {
		librarySpecs = append(librarySpecs, s)
		libraryBytes += s.Size
	}
	sort.Slice(librarySpecs, func(i, j int) bool { return librarySpecs[i].Path < librarySpecs[j].Path })
	logStep("Downloading Minecraft, LWJGL 3 and NeoForge libraries (%d files, %.0f MiB)...", len(librarySpecs), float64(libraryBytes)/(1024*1024))
	if err := downloadAll(ctx, stageDir, librarySpecs, opts.Jobs, "libraries"); err != nil {
		return "", err
	}

	if mcMeta.AssetIndex == nil {
		return "", errors.New("Minecraft metadata has no asset index")
	}
	ai := mcMeta.AssetIndex
	if ai.ID == "" || len(ai.SHA1) != 40 || ai.URL == "" {
		return "", errors.New("Minecraft asset index metadata is incomplete")
	}
	idxSpec := fileSpec{
		URL:    ai.URL,
		Path:   "assets/indexes/" + ai.ID + ".json",
		SHA1:   ai.SHA1,
		Size:   ai.Size,
		Source: "asset index " + ai.ID,
	}
	if _, err := ensureFile(ctx, stageDir, idxSpec); err != nil {
		return "", err
	}
	idxPath, err := safeJoin(stageDir, idxSpec.Path)
	if err != nil {
		return "", err
	}
	rawIdx, err := os.ReadFile(idxPath)
	if err != nil {
		return "", err
	}
	var idx assetIndexFile
	if err := json.Unmarshal(rawIdx, &idx); err != nil {
		return "", fmt.Errorf("parse asset index: %w", err)
	}
	if len(idx.Objects) < 100 {
		return "", fmt.Errorf("asset index %s has only %d objects", ai.ID, len(idx.Objects))
	}
	assetSizes := make(map[string]int64, len(idx.Objects))
	for name, obj := range idx.Objects {
		if len(obj.Hash) < 2 || obj.Size <= 0 {
			return "", fmt.Errorf("asset %q has an invalid hash or size", name)
		}
		if prev, ok := assetSizes[obj.Hash]; ok && prev != obj.Size {
			return "", fmt.Errorf("asset %q has two different sizes", name)
		}
		assetSizes[obj.Hash] = obj.Size
	}
	assetSpecs := make([]fileSpec, 0, len(assetSizes))
	var assetBytes int64
	for hash, size := range assetSizes {
		assetSpecs = append(assetSpecs, fileSpec{
			URL:    assetObjectBase + hash[:2] + "/" + hash,
			Path:   "assets/objects/" + hash[:2] + "/" + hash,
			SHA1:   hash,
			Size:   size,
			Source: "asset",
		})
		assetBytes += size
	}
	sort.Slice(assetSpecs, func(i, j int) bool { return assetSpecs[i].Path < assetSpecs[j].Path })

	// Java 21 runtime for the A8 PC (always Linux x64) plus a host runtime for
	// the installer step below.
	linuxJRE, err := resolveAdoptium(ctx, "linux")
	if err != nil {
		return "", err
	}
	linuxJRESpec := fileSpec{
		URL:    linuxJRE.URL,
		Path:   "jre/" + linuxJRE.Name,
		SHA256: linuxJRE.SHA256,
		Size:   linuxJRE.Size,
		Source: "Linux Java 21 runtime",
	}
	logStep("Downloading Java 21 runtime for the A8 (%s, %.0f MiB)...", linuxJRE.Version, float64(linuxJRE.Size)/(1024*1024))
	if _, err := ensureFile(ctx, stageDir, linuxJRESpec); err != nil {
		return "", err
	}

	hostOS := runtime.GOOS
	if hostOS != "windows" && hostOS != "linux" {
		return "", fmt.Errorf("building is supported on Windows and Linux; this host is %s", hostOS)
	}
	hostJRE := linuxJRE
	if hostOS == "windows" {
		hostJRE, err = resolveAdoptium(ctx, "windows")
		if err != nil {
			return "", err
		}
		winSpec := fileSpec{
			URL:    hostJRE.URL,
			Path:   "host-jre/" + hostJRE.Name,
			SHA256: hostJRE.SHA256,
			Size:   hostJRE.Size,
			Source: "Windows Java 21 runtime",
		}
		logStep("Downloading Windows Java 21 runtime for the installer step (%.0f MiB)...", float64(hostJRE.Size)/(1024*1024))
		if _, err := ensureFile(ctx, workDir, winSpec); err != nil {
			return "", err
		}
	}
	hostJREDir := filepath.Join(workDir, "host-jre")
	if err := os.RemoveAll(hostJREDir); err != nil {
		return "", err
	}
	if hostOS == "windows" {
		if err := extractZip(filepath.Join(workDir, "host-jre", hostJRE.Name), hostJREDir); err != nil {
			return "", fmt.Errorf("extract host Java runtime: %w", err)
		}
	} else {
		if err := extractTarGz(filepath.Join(stageDir, "jre", linuxJRE.Name), hostJREDir); err != nil {
			return "", fmt.Errorf("extract host Java runtime: %w", err)
		}
	}
	javaExe := "java"
	if hostOS == "windows" {
		javaExe = "java.exe"
	}
	hostJava, err := findJavaExecutable(hostJREDir, javaExe)
	if err != nil {
		return "", err
	}
	javaLine, err := runJavaVersion(ctx, hostJava)
	if err != nil {
		return "", err
	}
	logStep("Host Java for the installer step: %s", javaLine)

	logStep("Downloading Minecraft %s assets (%d files, %.0f MiB). This is the largest step.", mcVersion, len(assetSpecs), float64(assetBytes)/(1024*1024))
	if err := downloadAll(ctx, stageDir, assetSpecs, opts.Jobs, "assets"); err != nil {
		return "", err
	}

	// Run the official NeoForge installer once. It produces the patched client
	// jars and mappings that ForgeWrapper would otherwise try to build (and
	// partly download) on the first launch. With these files present, the
	// first launch on the offline A8 PC needs no network access.

	installerJar := filepath.Join(stageDir, filepath.FromSlash(installerPath))
	installerTarget := filepath.Join(workDir, "neoforge-client")
	if err := os.RemoveAll(installerTarget); err != nil {
		return "", err
	}
	if err := os.MkdirAll(installerTarget, 0o755); err != nil {
		return "", err
	}
	if err := os.WriteFile(filepath.Join(installerTarget, "launcher_profiles.json"), []byte("{\"profiles\":{},\"selectedProfile\":\"\"}\n"), 0o644); err != nil {
		return "", err
	}
	logStep("Running the official NeoForge installer once to pre-build the patched client files...")
	logStep("It downloads extra NeoForge files and can take a few minutes.")
	runCtx, cancelRun := context.WithTimeout(ctx, 20*time.Minute)
	installerCmd := exec.CommandContext(runCtx, hostJava, "-Djava.awt.headless=true", "-jar", installerJar, "--installClient", installerTarget)
	installerCmd.Dir = workDir
	var installerOut bytes.Buffer
	installerCmd.Stdout = &installerOut
	installerCmd.Stderr = &installerOut
	installerErr := installerCmd.Run()
	cancelRun()
	if installerErr != nil {
		if ctx.Err() != nil {
			return "", ctx.Err()
		}
		return "", fmt.Errorf("NeoForge installer failed: %w\n%s", installerErr, tailText(installerOut.String(), 3500))
	}

	installedLibs := filepath.Join(installerTarget, "libraries")
	requiredOutputs := []string{
		"net/minecraft/client/" + neoformVersion + "/client-" + neoformVersion + "-mappings.txt",
		"net/minecraft/client/" + neoformVersion + "/client-" + neoformVersion + "-slim.jar",
		"net/minecraft/client/" + neoformVersion + "/client-" + neoformVersion + "-extra.jar",
		"net/minecraft/client/" + neoformVersion + "/client-" + neoformVersion + "-srg.jar",
		"net/neoforged/neoform/" + neoformVersion + "/neoform-" + neoformVersion + "-mappings.txt",
		"net/neoforged/neoform/" + neoformVersion + "/neoform-" + neoformVersion + "-mappings-merged.txt",
		"net/neoforged/neoforge/" + neoVersion + "/neoforge-" + neoVersion + "-client.jar",
	}
	for _, rel := range requiredOutputs {
		if _, err := os.Stat(filepath.Join(installedLibs, filepath.FromSlash(rel))); err != nil {
			return "", fmt.Errorf("NeoForge installer did not create %s: %w", rel, err)
		}
	}
	copied, err := copyTreeOverwrite(installedLibs, filepath.Join(stageDir, "libraries"))
	if err != nil {
		return "", fmt.Errorf("merge NeoForge installer files: %w", err)
	}
	logStep("Merged %d files from the NeoForge installer (patched client jars, mappings and caches).", copied)
	// Keep the client binary patch so the phone kit can also build the patched
	// client files on the A8 without internet access.
	if err := extractZipEntry(installerJar, "data/client.lzma", filepath.Join(stageDir, "data", "client.lzma")); err != nil {
		return "", fmt.Errorf("extract client patch data: %w", err)
	}

	// Instance files. Local patches in patches/<uid>.json let Prism load the
	// three components without the meta server.
	instDir := filepath.Join(stageDir, "instance")
	patchesDir := filepath.Join(instDir, "patches")
	if err := os.MkdirAll(patchesDir, 0o755); err != nil {
		return "", err
	}
	for _, s := range sources {
		raw := s.Raw
		if len(raw) == 0 || raw[len(raw)-1] != '\n' {
			raw = append(raw, '\n')
		}
		if err := os.WriteFile(filepath.Join(patchesDir, s.UID+".json"), raw, 0o644); err != nil {
			return "", err
		}
	}
	pack := mmcPack{
		FormatVersion: 1,
		Components: []packComponent{
			{
				CachedName:     "Minecraft",
				CachedVersion:  mcVersion,
				CachedRequires: []packRequirement{{UID: "org.lwjgl3", Suggests: lwjglVersion}},
				Important:      true,
				UID:            "net.minecraft",
				Version:        mcVersion,
			},
			{
				CachedName:     "LWJGL 3",
				CachedVersion:  lwjglVersion,
				CachedVolatile: true,
				DependencyOnly: true,
				UID:            "org.lwjgl3",
				Version:        lwjglVersion,
			},
			{
				CachedName:     "NeoForge",
				CachedVersion:  neoVersion,
				CachedRequires: []packRequirement{{UID: "net.minecraft", Equals: mcVersion}},
				Important:      true,
				UID:            "net.neoforged",
				Version:        neoVersion,
			},
		},
	}
	packJSON, err := json.MarshalIndent(pack, "", "    ")
	if err != nil {
		return "", err
	}
	packJSON = append(packJSON, '\n')
	if err := os.WriteFile(filepath.Join(instDir, "mmc-pack.json"), packJSON, 0o644); err != nil {
		return "", err
	}
	modsDir := filepath.Join(instDir, "minecraft", "mods")
	if err := os.MkdirAll(modsDir, 0o755); err != nil {
		return "", err
	}
	if err := copyFile(opts.ModJar, filepath.Join(modsDir, modJarName)); err != nil {
		return "", fmt.Errorf("copy mod jar: %w", err)
	}
	// Fixed local performance engine for the A8. The jars go into a separate
	// folder in the package and the installer copies them into mods/ only for
	// local mode; Sodium owns terrain rendering and would conflict with the
	// LAN offload chunk hook.
	if err := validatePerformanceMods(performanceMods); err != nil {
		return "", err
	}
	logStep("Downloading %d local performance engine mods (Sodium, Lithium, FerriteCore, ModernFix, ImmediatelyFast, EntityCulling, MoreCulling, Cloth Config, Dynamic FPS)...", len(performanceMods))
	if err := downloadAll(ctx, stageDir, performanceMods, opts.Jobs, "performance mods"); err != nil {
		return "", err
	}
	logStep("Prepared the Prism instance files (Minecraft %s, LWJGL %s, NeoForge %s, LanRender %s and %d performance mods).", mcVersion, lwjglVersion, neoVersion, modVersion, len(performanceMods))

	logStep("Packing %s ...", tarPath)
	fileCount, err := createTar(stageDir, tarPath)
	if err != nil {
		return "", fmt.Errorf("create package: %w", err)
	}
	st, err := os.Stat(tarPath)
	if err != nil {
		return "", err
	}
	logStep("Package complete: %d files, %.0f MiB.", fileCount, float64(st.Size())/(1024*1024))
	if !opts.Keep {
		if err := os.RemoveAll(stageDir); err != nil {
			logStep("warning: could not remove %s: %v", stageDir, err)
		}
		if err := os.RemoveAll(workDir); err != nil {
			logStep("warning: could not remove %s: %v", workDir, err)
		}
	} else {
		logStep("Kept staging files in %s and %s.", stageDir, workDir)
	}
	logStep("Finished in %s.", time.Since(start).Round(time.Second))
	success = true
	return tarPath, nil
}

func copyFile(src, dst string) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	out, err := os.OpenFile(dst, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o644)
	if err != nil {
		return err
	}
	if _, err := io.Copy(out, in); err != nil {
		out.Close()
		return err
	}
	return out.Close()
}

func copyTreeOverwrite(src, dst string) (int, error) {
	count := 0
	err := filepath.WalkDir(src, func(path string, d fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		rel, err := filepath.Rel(src, path)
		if err != nil {
			return err
		}
		if rel == "." {
			return nil
		}
		target := filepath.Join(dst, rel)
		if d.IsDir() {
			return os.MkdirAll(target, 0o755)
		}
		if !d.Type().IsRegular() {
			return nil
		}
		if err := os.MkdirAll(filepath.Dir(target), 0o755); err != nil {
			return err
		}
		if err := copyFile(path, target); err != nil {
			return err
		}
		count++
		return nil
	})
	return count, err
}

func tailText(s string, max int) string {
	s = strings.TrimSpace(s)
	if len(s) <= max {
		return s
	}
	return "..." + s[len(s)-max:]
}

func extractZipEntry(zipPath, entryName, dst string) error {
	zr, err := zip.OpenReader(zipPath)
	if err != nil {
		return err
	}
	defer zr.Close()
	for _, f := range zr.File {
		if f.Name != entryName {
			continue
		}
		rc, err := f.Open()
		if err != nil {
			return err
		}
		defer rc.Close()
		if err := os.MkdirAll(filepath.Dir(dst), 0o755); err != nil {
			return err
		}
		out, err := os.OpenFile(dst, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o644)
		if err != nil {
			return err
		}
		n, copyErr := io.Copy(out, rc)
		closeErr := out.Close()
		if copyErr != nil {
			return copyErr
		}
		if closeErr != nil {
			return closeErr
		}
		if n == 0 {
			return fmt.Errorf("%s is empty", entryName)
		}
		return nil
	}
	return fmt.Errorf("%s not found in %s", entryName, filepath.Base(zipPath))
}

func createTar(srcDir, tarPath string) (int, error) {
	type entry struct {
		rel  string
		full string
		info os.FileInfo
	}
	var entries []entry
	err := filepath.WalkDir(srcDir, func(path string, d fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if d.IsDir() {
			return nil
		}
		if !d.Type().IsRegular() {
			return fmt.Errorf("unexpected non-regular file in package: %s", path)
		}
		rel, err := filepath.Rel(srcDir, path)
		if err != nil {
			return err
		}
		info, err := d.Info()
		if err != nil {
			return err
		}
		entries = append(entries, entry{filepath.ToSlash(rel), path, info})
		return nil
	})
	if err != nil {
		return 0, err
	}
	sort.Slice(entries, func(i, j int) bool { return entries[i].rel < entries[j].rel })
	if len(entries) == 0 {
		return 0, errors.New("nothing to pack")
	}
	tmp := tarPath + ".part"
	f, err := os.Create(tmp)
	if err != nil {
		return 0, err
	}
	ok := false
	defer func() {
		if !ok {
			f.Close()
			os.Remove(tmp)
		}
	}()
	bw := bufio.NewWriterSize(f, 1<<20)
	tw := tar.NewWriter(bw)
	var totalBytes int64
	for _, e := range entries {
		totalBytes += e.info.Size()
	}
	var written int64
	lastPrint := time.Now()
	for i, e := range entries {
		hdr := &tar.Header{
			Typeflag: tar.TypeReg,
			Name:     e.rel,
			Mode:     0o644,
			Size:     e.info.Size(),
			ModTime:  e.info.ModTime().UTC(),
		}
		if err := tw.WriteHeader(hdr); err != nil {
			return 0, err
		}
		in, err := os.Open(e.full)
		if err != nil {
			return 0, err
		}
		n, copyErr := io.Copy(tw, in)
		closeErr := in.Close()
		if copyErr != nil {
			return 0, copyErr
		}
		if closeErr != nil {
			return 0, closeErr
		}
		written += n
		if time.Since(lastPrint) > 2*time.Second || i == len(entries)-1 {
			line := fmt.Sprintf("packing: %d/%d files, %.1f/%.1f MiB", i+1, len(entries), float64(written)/(1024*1024), float64(totalBytes)/(1024*1024))
			if len(line) < 90 {
				line += strings.Repeat(" ", 90-len(line))
			}
			fmt.Fprintf(os.Stderr, "\r%s", line)
			lastPrint = time.Now()
		}
	}
	fmt.Fprintln(os.Stderr)
	if err := tw.Close(); err != nil {
		return 0, err
	}
	if err := bw.Flush(); err != nil {
		return 0, err
	}
	if err := f.Close(); err != nil {
		return 0, err
	}
	_ = os.Remove(tarPath)
	if err := os.Rename(tmp, tarPath); err != nil {
		return 0, err
	}
	ok = true
	return len(entries), nil
}
