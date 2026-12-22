package main

import (
	"archive/zip"
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestMavenPath(t *testing.T) {
	cases := []struct {
		in   string
		want string
	}{
		{"com.mojang:minecraft:1.21.1:client", "com/mojang/minecraft/1.21.1/minecraft-1.21.1-client.jar"},
		{"net.neoforged:neoform:1.21.1-20240808.144430@zip", "net/neoforged/neoform/1.21.1-20240808.144430/neoform-1.21.1-20240808.144430.zip"},
		{"net.neoforged:neoforge:21.1.268:installer", "net/neoforged/neoforge/21.1.268/neoforge-21.1.268-installer.jar"},
		{"io.netty:netty-transport-native-epoll:4.1.97.Final:linux-x86_64", "io/netty/netty-transport-native-epoll/4.1.97.Final/netty-transport-native-epoll-4.1.97.Final-linux-x86_64.jar"},
		{"org.lwjgl:lwjgl-glfw-natives-windows:3.3.3", "org/lwjgl/lwjgl-glfw-natives-windows/3.3.3/lwjgl-glfw-natives-windows-3.3.3.jar"},
	}
	for _, c := range cases {
		got, err := mavenPath(c.in)
		if err != nil {
			t.Fatalf("mavenPath(%q): %v", c.in, err)
		}
		if got != c.want {
			t.Errorf("mavenPath(%q) = %q, want %q", c.in, got, c.want)
		}
	}
	for _, bad := range []string{"", "a:b", "a:b:c:d:e", "a:b:c@"} {
		if _, err := mavenPath(bad); err == nil {
			t.Errorf("mavenPath(%q) should fail", bad)
		}
	}
}

func TestSafeJoin(t *testing.T) {
	root := t.TempDir()
	if _, err := safeJoin(root, "assets/objects/ab/cd"); err != nil {
		t.Fatalf("safeJoin rejected a valid path: %v", err)
	}
	for _, bad := range []string{"", "../x", "a/../../x", "/etc/passwd"} {
		if _, err := safeJoin(root, bad); err == nil {
			t.Errorf("safeJoin(%q) should fail", bad)
		}
	}
}

func TestRenderInstallScript(t *testing.T) {
	out := renderInstallScript("http://192.168.1.50:25571", "192.168.1.50", "change-me", 25570)
	for _, placeholder := range []string{"__SERVER_URL__", "__HOST__", "__TOKEN__", "__RECEIVER_PORT__"} {
		if strings.Contains(out, placeholder) {
			t.Errorf("placeholder %s was not replaced", placeholder)
		}
	}
	if !strings.Contains(out, "DEFAULT_SERVER='http://192.168.1.50:25571'") {
		t.Error("server default missing from install script")
	}
	if !strings.Contains(out, "DEFAULT_RECEIVER_HOST='192.168.1.50'") {
		t.Error("receiver host default missing from install script")
	}
	if !strings.Contains(out, "DEFAULT_RECEIVER_PORT='25570'") {
		t.Error("receiver port default missing from install script")
	}
	if !strings.Contains(out, "DEFAULT_TOKEN='change-me'") {
		t.Error("token default missing from install script")
	}
	for _, want := range []string{"--pair-only", "pair_existing_config", "\"receiverPort\": $RECEIVER_PORT"} {
		if !strings.Contains(out, want) {
			t.Errorf("install script is missing pairing support %q", want)
		}
	}
	for _, step := range []string{"MCP_DATA", "MERGE_MAPPING", "jarsplitter", "AutoRenamingTool", "binarypatcher", "data/client.lzma"} {
		if !strings.Contains(out, step) {
			t.Errorf("install script is missing the offline step %q", step)
		}
	}
	if strings.Contains(out, "--task DOWNLOAD_MOJMAPS") {
		t.Error("install script must not run DOWNLOAD_MOJMAPS (it needs internet)")
	}
	for _, want := range []string{"--local-engine", "JvmArgs=", "\"localTerrainBatching\": true", "\"backgroundThrottle\": true", "\"adaptiveUploadBudget\": true"} {
		if !strings.Contains(out, want) {
			t.Errorf("install script is missing %q", want)
		}
	}
	if strings.Contains(out, "performance-mods") {
		t.Error("install script must not install bundled third-party performance mods")
	}
}

func TestRenderInstallScriptCustomReceiverPort(t *testing.T) {
	out := renderInstallScript("http://192.168.1.50:25571", "192.168.1.50", "secret-token", 26000)
	for _, want := range []string{"DEFAULT_RECEIVER_PORT='26000'", "\"receiverPort\": $RECEIVER_PORT"} {
		if !strings.Contains(out, want) {
			t.Errorf("custom receiver port missing %q", want)
		}
	}
	if strings.Contains(out, "DEFAULT_RECEIVER_PORT='25570'") {
		t.Error("custom receiver port fell back to the default")
	}
}

func TestServeRejectsBadReceiverSetup(t *testing.T) {
	err := servePackage(context.Background(), serveOptions{
		Dir: t.TempDir(), Port: 25571, Token: "x", Receiver: "missing-receiver.exe", ReceiverPort: 25571,
	})
	if err == nil || !strings.Contains(err.Error(), "must be different") {
		t.Fatalf("same receiver and package port should fail clearly, got %v", err)
	}
	err = servePackage(context.Background(), serveOptions{
		Dir: t.TempDir(), Port: 25571, Token: "x", ReceiverPort: 70000,
	})
	if err == nil || !strings.Contains(err.Error(), "invalid receiver port") {
		t.Fatalf("bad receiver port should fail, got %v", err)
	}
	if _, err := startReceiver(filepath.Join(t.TempDir(), "missing-receiver.exe"), "x", 25570); err == nil {
		t.Fatal("startReceiver accepted a missing executable")
	}
}

func TestTokenAndHostPatterns(t *testing.T) {
	for _, ok := range []string{"change-me", "abc_DEF.123"} {
		if !tokenPattern.MatchString(ok) {
			t.Errorf("token %q should be accepted", ok)
		}
	}
	for _, bad := range []string{"", "two words", "a'b", "a;b", strings.Repeat("a", 129)} {
		if tokenPattern.MatchString(bad) {
			t.Errorf("token %q should be rejected", bad)
		}
	}
	if !hostPattern.MatchString("192.168.1.50") || hostPattern.MatchString("bad host") {
		t.Error("host pattern check failed")
	}
}

func TestExtractZipEntry(t *testing.T) {
	dir := t.TempDir()
	zipPath := filepath.Join(dir, "in.jar")
	f, err := os.Create(zipPath)
	if err != nil {
		t.Fatal(err)
	}
	zw := zip.NewWriter(f)
	w, err := zw.Create("data/client.lzma")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := w.Write([]byte("patch-data")); err != nil {
		t.Fatal(err)
	}
	if err := zw.Close(); err != nil {
		t.Fatal(err)
	}
	if err := f.Close(); err != nil {
		t.Fatal(err)
	}
	dst := filepath.Join(dir, "out", "client.lzma")
	if err := extractZipEntry(zipPath, "data/client.lzma", dst); err != nil {
		t.Fatalf("extractZipEntry: %v", err)
	}
	got, err := os.ReadFile(dst)
	if err != nil {
		t.Fatal(err)
	}
	if string(got) != "patch-data" {
		t.Fatalf("extracted data = %q", got)
	}
	if err := extractZipEntry(zipPath, "data/missing", filepath.Join(dir, "out", "missing")); err == nil {
		t.Fatal("extractZipEntry accepted a missing entry")
	}
}

func TestExtractTarGzRejectsTraversal(t *testing.T) {
	dir := t.TempDir()
	bad := filepath.Join(dir, "bad.tar.gz")
	if err := writeTestTarGz(bad, "../escape.txt"); err != nil {
		t.Fatal(err)
	}
	if err := extractTarGz(bad, filepath.Join(dir, "out")); err == nil {
		t.Fatal("extractTarGz accepted a path outside the destination")
	}
	if _, err := os.Stat(filepath.Join(dir, "escape.txt")); err == nil {
		t.Fatal("extracted file escaped the destination")
	}
}
