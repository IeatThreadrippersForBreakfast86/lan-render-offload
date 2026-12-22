package main

import (
	"context"
	_ "embed"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"
)

//go:embed install-a8.sh.tmpl
var installScriptTemplate string

type serveOptions struct {
	Dir   string
	Port  int
	Token string
	Host  string
}

var (
	tokenPattern = regexp.MustCompile(`^[A-Za-z0-9._-]{1,128}$`)
	hostPattern  = regexp.MustCompile(`^[A-Za-z0-9.:_-]{1,253}$`)
)

func renderInstallScript(serverURL, host, token string) string {
	r := strings.NewReplacer(
		"__SERVER_URL__", serverURL,
		"__HOST__", host,
		"__TOKEN__", token,
	)
	return r.Replace(installScriptTemplate)
}

func detectLANIPs(override string) (string, []string) {
	if override != "" {
		return override, []string{override}
	}
	seen := make(map[string]bool)
	var ips []string
	add := func(ip net.IP) {
		if ip == nil || ip.IsLoopback() || ip.IsUnspecified() {
			return
		}
		v4 := ip.To4()
		if v4 == nil {
			return
		}
		s := v4.String()
		if s == "0.0.0.0" || seen[s] {
			return
		}
		seen[s] = true
		ips = append(ips, s)
	}
	// Ask the OS which local address it would use for an outside route. UDP
	// dialing sends no packets, so this also works without internet access.
	for _, target := range []string{"192.0.2.1:80", "8.8.8.8:80"} {
		c, err := net.DialTimeout("udp4", target, 250*time.Millisecond)
		if err == nil {
			if ua, ok := c.LocalAddr().(*net.UDPAddr); ok {
				add(ua.IP)
			}
			c.Close()
		}
	}
	ifaces, _ := net.Interfaces()
	for _, iface := range ifaces {
		if iface.Flags&net.FlagUp == 0 || iface.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, _ := iface.Addrs()
		for _, a := range addrs {
			if ipn, ok := a.(*net.IPNet); ok {
				add(ipn.IP)
			}
		}
	}
	isPrivate := func(s string) bool {
		ip := net.ParseIP(s)
		return ip != nil && ip.IsPrivate()
	}
	sort.SliceStable(ips, func(i, j int) bool {
		return isPrivate(ips[i]) && !isPrivate(ips[j])
	})
	if len(ips) == 0 {
		return "127.0.0.1", nil
	}
	return ips[0], ips
}

func servePackage(ctx context.Context, opts serveOptions) error {
	if opts.Port < 1 || opts.Port > 65535 {
		return fmt.Errorf("invalid port %d", opts.Port)
	}
	if opts.Token == "" {
		opts.Token = "change-me"
	}
	if !tokenPattern.MatchString(opts.Token) {
		return errors.New("token may only use letters, digits, '.', '_' and '-' (1-128 characters)")
	}
	tarPath := filepath.Join(opts.Dir, "prism-pack.tar")
	st, err := os.Stat(tarPath)
	if err != nil || st.IsDir() {
		return fmt.Errorf("package not found: %s (run 'prism-offline build' first)", tarPath)
	}
	if st.Size() < 100*1024*1024 {
		return fmt.Errorf("package %s looks incomplete (%d bytes); run 'prism-offline build' again", tarPath, st.Size())
	}
	primary, all := detectLANIPs(opts.Host)
	if !hostPattern.MatchString(primary) {
		return fmt.Errorf("invalid host for the Lubuntu laptop installer: %q", primary)
	}
	serverURL := fmt.Sprintf("http://%s:%d", primary, opts.Port)
	script := renderInstallScript(serverURL, primary, opts.Token)
	if strings.Contains(script, "__SERVER_URL__") || strings.Contains(script, "__HOST__") || strings.Contains(script, "__TOKEN__") {
		return errors.New("internal error: install script still has placeholders")
	}
	if opts.Host == "" && primary == "127.0.0.1" {
		log.Printf("warning: no LAN IPv4 address was found; use -host <windows-pc-ip> if the Lubuntu laptop cannot connect")
	}

	urlBase := "http://" + primary + ":" + strconv.Itoa(opts.Port)
	mux := http.NewServeMux()
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/" {
			http.NotFound(w, r)
			return
		}
		log.Printf("%s %s from %s", r.Method, r.URL.Path, r.RemoteAddr)
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			w.Header().Set("Allow", "GET, HEAD")
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		var b strings.Builder
		fmt.Fprintf(&b, "LAN Render offline Prism package\n\n")
		fmt.Fprintf(&b, "Package: %s (%.0f MiB)\n", filepath.Base(tarPath), float64(st.Size())/(1024*1024))
		fmt.Fprintf(&b, "Receiver default: %s:25570, token %s\n\n", primary, opts.Token)
		fmt.Fprintf(&b, "On the Lubuntu laptop (A8, same LAN), close Prism and run:\n")
		fmt.Fprintf(&b, "  curl -fsSL %s/install-a8.sh -o install-a8.sh\n", urlBase)
		fmt.Fprintf(&b, "  bash install-a8.sh\n\n")
		if len(all) > 1 {
			fmt.Fprintf(&b, "Other IPv4 addresses on this PC: %s\n", strings.Join(all[1:], ", "))
			fmt.Fprintf(&b, "If %s is not reachable from the Lubuntu laptop, use the right address for -host and the URL.\n", primary)
		}
		fmt.Fprintf(&b, "Keep this server running until the download on the Lubuntu laptop ends.\n")
		w.Header().Set("Content-Type", "text/plain; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		_, _ = io.WriteString(w, b.String())
	})
	mux.HandleFunc("/install-a8.sh", func(w http.ResponseWriter, r *http.Request) {
		log.Printf("%s %s from %s", r.Method, r.URL.Path, r.RemoteAddr)
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			w.Header().Set("Allow", "GET, HEAD")
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		w.Header().Set("Content-Type", "text/x-shellscript; charset=utf-8")
		w.Header().Set("Content-Disposition", `attachment; filename="install-a8.sh"`)
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("Content-Length", strconv.Itoa(len(script)))
		if r.Method == http.MethodGet {
			_, _ = io.WriteString(w, script)
		}
	})
	mux.HandleFunc("/prism-pack.tar", func(w http.ResponseWriter, r *http.Request) {
		log.Printf("%s %s from %s", r.Method, r.URL.Path, r.RemoteAddr)
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			w.Header().Set("Allow", "GET, HEAD")
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		w.Header().Set("Content-Type", "application/x-tar")
		w.Header().Set("Content-Disposition", `attachment; filename="prism-pack.tar"`)
		w.Header().Set("Cache-Control", "no-store")
		http.ServeFile(w, r, tarPath)
	})

	listenAddr := fmt.Sprintf(":%d", opts.Port)
	ln, err := net.Listen("tcp", listenAddr)
	if err != nil {
		return fmt.Errorf("cannot listen on TCP port %d: %w", opts.Port, err)
	}
	srv := &http.Server{
		Handler:           mux,
		ReadHeaderTimeout: 15 * time.Second,
	}

	fmt.Println()
	fmt.Println("LAN Render offline Prism server")
	fmt.Printf("Package: %s (%.0f MiB)\n", tarPath, float64(st.Size())/(1024*1024))
	fmt.Printf("Token written into the Lubuntu laptop config: %s\n", opts.Token)
	fmt.Println()
	fmt.Println("On the Lubuntu laptop (A8, same LAN), close Prism and run:")
	fmt.Printf("  curl -fsSL %s/install-a8.sh -o install-a8.sh\n", urlBase)
	fmt.Println("  bash install-a8.sh")
	fmt.Println()
	if len(all) > 1 {
		fmt.Printf("Other IPv4 addresses on this PC: %s\n", strings.Join(all[1:], ", "))
		fmt.Println("If the first address does not work from the Lubuntu laptop, start the server with -host <address>.")
	}
	fmt.Println("If Windows Firewall asks, allow the app on private networks.")
	fmt.Println("Port 25571 is used for this package server; the render receiver uses port 25570.")
	fmt.Println("Press Ctrl+C to stop.")
	fmt.Println()

	errCh := make(chan error, 1)
	go func() {
		errCh <- srv.Serve(ln)
	}()
	select {
	case err := <-errCh:
		if errors.Is(err, http.ErrServerClosed) {
			return nil
		}
		return err
	case <-ctx.Done():
		shutdownCtx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		_ = srv.Shutdown(shutdownCtx)
		err := <-errCh
		if err != nil && !errors.Is(err, http.ErrServerClosed) {
			return err
		}
		return nil
	}
}
