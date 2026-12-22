package main

import (
	"encoding/json"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"testing"
)

func writePairTestScript(t *testing.T) string {
	t.Helper()
	script := renderInstallScript("http://192.168.1.50:25571", "192.168.1.50", "pair-token", 25570)
	path := filepath.Join(t.TempDir(), "install-a8.sh")
	if err := os.WriteFile(path, []byte(script), 0o644); err != nil {
		t.Fatal(err)
	}
	return path
}

func runPairOnly(t *testing.T, script, prismDir string) (string, error) {
	t.Helper()
	cmd := exec.Command("bash", script, "--pair-only", "--prism-dir", prismDir)
	out, err := cmd.CombinedOutput()
	return string(out), err
}

func TestPairOnlyScript(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("pair-only test uses bash and awk")
	}
	if _, err := exec.LookPath("bash"); err != nil {
		t.Skip("bash not found")
	}
	if _, err := exec.LookPath("awk"); err != nil {
		t.Skip("awk not found")
	}
	script := writePairTestScript(t)

	cases := []struct {
		name   string
		config string
	}{
		{
			name: "pretty config keeps other keys",
			config: `{
  "enabled": false,
  "receiverHost": "10.0.0.9",
  "receiverPort": 25000,
  "token": "old",
  "failOpen": true,
  "terrainEngine": "classic",
  "abTiming": true,
  "customKey": "keep"
}`,
		},
		{
			name:   "compact config",
			config: `{"enabled":false,"receiverHost":"10.0.0.9","token":"old","terrainEngine":"classic","customNumber":42}`,
		},
		{
			name:   "missing config",
			config: "",
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			prismDir := t.TempDir()
			configPath := filepath.Join(prismDir, "instances", "LanRender-1.21.1", "minecraft", "config", "lanrender.json")
			if tc.config != "" {
				if err := os.MkdirAll(filepath.Dir(configPath), 0o755); err != nil {
					t.Fatal(err)
				}
				if err := os.WriteFile(configPath, []byte(tc.config), 0o644); err != nil {
					t.Fatal(err)
				}
			} else if err := os.MkdirAll(filepath.Join(prismDir, "instances", "LanRender-1.21.1", "minecraft"), 0o755); err != nil {
				t.Fatal(err)
			}
			out, err := runPairOnly(t, script, prismDir)
			if err != nil {
				t.Fatalf("pair-only failed: %v\n%s", err, out)
			}
			raw, err := os.ReadFile(configPath)
			if err != nil {
				t.Fatal(err)
			}
			var got map[string]any
			if err := json.Unmarshal(raw, &got); err != nil {
				t.Fatalf("pair-only wrote invalid JSON: %v\n%s", err, raw)
			}
			if got["enabled"] != true {
				t.Errorf("enabled = %v, want true", got["enabled"])
			}
			if got["receiverHost"] != "192.168.1.50" {
				t.Errorf("receiverHost = %v, want 192.168.1.50", got["receiverHost"])
			}
			if got["receiverPort"] != float64(25570) {
				t.Errorf("receiverPort = %v, want 25570", got["receiverPort"])
			}
			if got["token"] != "pair-token" {
				t.Errorf("token = %v, want pair-token", got["token"])
			}
			if tc.config != "" {
				if got["terrainEngine"] != "classic" {
					t.Errorf("terrainEngine = %v, want classic", got["terrainEngine"])
				}
			}
			if tc.name == "pretty config keeps other keys" {
				if got["abTiming"] != true || got["failOpen"] != true || got["customKey"] != "keep" {
					t.Errorf("extra config keys were not kept: %v", got)
				}
			}
			if tc.name == "compact config" && got["customNumber"] != float64(42) {
				t.Errorf("customNumber = %v, want 42", got["customNumber"])
			}
		})
	}
}

func TestPairOnlyInvalidConfigFallsBack(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("pair-only test uses bash and awk")
	}
	if _, err := exec.LookPath("bash"); err != nil {
		t.Skip("bash not found")
	}
	if _, err := exec.LookPath("awk"); err != nil {
		t.Skip("awk not found")
	}
	script := writePairTestScript(t)
	cases := []struct {
		name   string
		config string
	}{
		{name: "nested object last", config: `{"enabled":false,"custom":{"a":1}}`},
		{name: "nested array", config: `{"enabled":false,"custom":[1,2]}`},
		{name: "nested object first", config: `{"custom":{"a":1},"enabled":false}`},
		{name: "broken json", config: `{ broken`},
		{name: "trailing content", config: `{"enabled":false} extra`},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			prismDir := t.TempDir()
			configPath := filepath.Join(prismDir, "instances", "LanRender-1.21.1", "minecraft", "config", "lanrender.json")
			if err := os.MkdirAll(filepath.Dir(configPath), 0o755); err != nil {
				t.Fatal(err)
			}
			if err := os.WriteFile(configPath, []byte(tc.config), 0o644); err != nil {
				t.Fatal(err)
			}
			out, err := runPairOnly(t, script, prismDir)
			if err != nil {
				t.Fatalf("pair-only failed: %v\n%s", err, out)
			}
			if !strings.Contains(out, "Existing config could not be read") {
				t.Errorf("missing fallback warning:\n%s", out)
			}
			raw, err := os.ReadFile(configPath)
			if err != nil {
				t.Fatal(err)
			}
			var got map[string]any
			if err := json.Unmarshal(raw, &got); err != nil {
				t.Fatalf("pair-only wrote invalid JSON: %v\n%s", err, raw)
			}
			if got["enabled"] != true || got["receiverHost"] != "192.168.1.50" || got["receiverPort"] != float64(25570) || got["token"] != "pair-token" {
				t.Errorf("pairing keys were not set: %v", got)
			}
			if _, ok := got["custom"]; ok {
				t.Errorf("stale custom key remained after fallback: %v", got)
			}
			if got["failOpen"] != true || got["localTerrainBatching"] != true {
				t.Errorf("fresh defaults were not written: %v", got)
			}
		})
	}
}

func TestPairOnlyMissingInstanceFails(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("pair-only test uses bash and awk")
	}
	if _, err := exec.LookPath("bash"); err != nil {
		t.Skip("bash not found")
	}
	script := writePairTestScript(t)
	out, err := runPairOnly(t, script, t.TempDir())
	if err == nil {
		t.Fatalf("pair-only succeeded without an instance:\n%s", out)
	}
}
