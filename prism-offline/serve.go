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
	"os/exec"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync/atomic"
	"time"
)

//go:embed install-a8.sh.tmpl
var installScriptTemplate string

type serveOptions struct {
	Dir          string
	Port         int
	Token        string
	Host         string
	Receiver     string
	ReceiverPort int
}

var (
	tokenPattern = regexp.MustCompile(`^[A-Za-z0-9._-]{1,128}$`)
	hostPattern  = regexp.MustCompile(`^[A-Za-z0-9.:_-]{1,253}$`)
)

const localEngineHint = "For local play with the custom local engine and no receiver, add --local-engine to the install line."

// pairingInstructions is the one place for the commands and address hints that
// both the console and the HTTP status page print.
func pairingInstructions(urlBase, primary string, all []string) string {
	install := fmt.Sprintf("curl -fsSL %s/install-a8.sh -o install-a8.sh && bash install-a8.sh", urlBase)
	pair := install + " --pair-only"
	var b strings.Builder
	fmt.Fprintf(&b, "On the Lubuntu laptop (A8, same LAN), close Prism and run ONE line:\n")
	fmt.Fprintf(&b, "  %s\n\n", install)
	fmt.Fprintf(&b, "Already have the LanRender instance? Pair it without reinstall or download:\n")
	fmt.Fprintf(&b, "  %s\n\n", pair)
	fmt.Fprintf(&b, "%s\n", localEngineHint)
	if len(all) > 1 {
		fmt.Fprintf(&b, "\nOther IPv4 addresses on this PC: %s\n", strings.Join(all[1:], ", "))
		fmt.Fprintf(&b, "If %s is not reachable from the Lubuntu laptop, use the right address for -host and the URL.\n", primary)
	}
	return b.String()
}

func renderInstallScript(serverURL, host, token string, receiverPort int) string {
	r := strings.NewReplacer(
		"__SERVER_URL__", serverURL,
		"__HOST__", host,
		"__TOKEN__", token,
		"__RECEIVER_PORT__", strconv.Itoa(receiverPort),
	)
	return r.Replace(installScriptTemplate)
}

// receiverProcess is the render receiver started by servePackage when -receiver
// is set. It shares the console with the package server.
type receiverProcess struct {
	cmd      *exec.Cmd
	done     chan struct{}
	err      error
	stopping atomic.Bool
}

func startReceiver(path, token string, port int) (*receiverProcess, error) {
	abs, err := filepath.Abs(path)
	if err != nil {
		return nil, err
	}
	st, err := os.Stat(abs)
	if err != nil {
		return nil, fmt.Errorf("render receiver not found: %s", abs)
	}
	if st.IsDir() {
		return nil, fmt.Errorf("render receiver is a folder: %s", abs)
	}
	cmd := exec.Command(abs, "-listen", fmt.Sprintf(":%d", port), "-token", token, "-cache-mb", "2048")
	cmd.Stdout = os.Stdout
	cmd.Stderr = os.Stderr
	if err := cmd.Start(); err != nil {
		return nil, fmt.Errorf("start render receiver: %w", err)
	}
	rp := &receiverProcess{cmd: cmd, done: make(chan struct{})}
	go func() {
		rp.err = cmd.Wait()
		close(rp.done)
		if !rp.stopping.Load() {
			if rp.err != nil {
				log.Printf("Render receiver stopped: %v", rp.err)
			} else {
				log.Printf("Render receiver stopped")
			}
		}
	}()
	select {
	case <-rp.done:
		return nil, fmt.Errorf("render receiver exited during startup (port %d may be in use): %v", port, rp.err)
	case <-time.After(500 * time.Millisecond):
	}
	log.Printf("Started render receiver %s on port %d", abs, port)
	return rp, nil
}

func (r *receiverProcess) Stop() {
	r.stopping.Store(true)
	if r.cmd.Process != nil {
		_ = r.cmd.Process.Kill()
	}
	select {
	case <-r.done:
	case <-time.After(2 * time.Second):
	}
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
	if opts.ReceiverPort == 0 {
		opts.ReceiverPort = 25570
	}
	if opts.ReceiverPort < 1 || opts.ReceiverPort > 65535 {
		return fmt.Errorf("invalid receiver port %d", opts.ReceiverPort)
	}
	if opts.Receiver != "" && opts.ReceiverPort == opts.Port {
		return errors.New("the package server port and receiver port must be different")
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
	script := renderInstallScript(serverURL, primary, opts.Token, opts.ReceiverPort)
	if strings.Contains(script, "__SERVER_URL__") || strings.Contains(script, "__HOST__") || strings.Contains(script, "__TOKEN__") || strings.Contains(script, "__RECEIVER_PORT__") {
		return errors.New("internal error: install script still has placeholders")
	}
	if opts.Host == "" && primary == "127.0.0.1" {
		log.Printf("warning: no LAN IPv4 address was found; use -host <windows-pc-ip> if the Lubuntu laptop cannot connect")
	}

	listenAddr := fmt.Sprintf(":%d", opts.Port)
	ln, err := net.Listen("tcp", listenAddr)
	if err != nil {
		return fmt.Errorf("cannot listen on TCP port %d: %w", opts.Port, err)
	}
	serveCtx, cancelServe := context.WithCancel(ctx)
	defer cancelServe()
	var receiver *receiverProcess
	var receiverFailed chan error
	if opts.Receiver != "" {
		receiver, err = startReceiver(opts.Receiver, opts.Token, opts.ReceiverPort)
		if err != nil {
			_ = ln.Close()
			return err
		}
		defer receiver.Stop()
		receiverFailed = make(chan error, 1)
		go func() {
			<-receiver.done
			if !receiver.stopping.Load() {
				receiverFailed <- receiver.err
				cancelServe()
			}
		}()
	}
	receiverStarted := receiver != nil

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
		fmt.Fprintf(&b, "Package server: %s\n", urlBase)
		fmt.Fprintf(&b, "Receiver: %s:%d (token %s)\n", primary, opts.ReceiverPort, opts.Token)
		if receiverStarted {
			fmt.Fprintf(&b, "Render receiver: running in the same window\n")
		} else {
			fmt.Fprintf(&b, "Render receiver: not started by this server\n")
		}
		fmt.Fprintf(&b, "\n%s", pairingInstructions(urlBase, primary, all))
		if receiverStarted {
			fmt.Fprintf(&b, "\nKeep this window open while you play. Stop it with Ctrl+C after you finish.\n")
		} else {
			fmt.Fprintf(&b, "\nKeep this server running until the download on the Lubuntu laptop ends.\n")
		}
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

	srv := &http.Server{
		Handler:           mux,
		ReadHeaderTimeout: 15 * time.Second,
	}

	fmt.Println()
	if receiverStarted {
		fmt.Println("LAN Render is ready to pair")
	} else {
		fmt.Println("LAN Render offline Prism server")
	}
	fmt.Printf("Package: %s (%.0f MiB)\n", tarPath, float64(st.Size())/(1024*1024))
	fmt.Printf("Package server: %s\n", urlBase)
	if receiverStarted {
		fmt.Printf("Render receiver: %s:%d (token %s), started in this window\n", primary, opts.ReceiverPort, opts.Token)
	} else {
		fmt.Printf("Receiver: %s:%d (token %s)\n", primary, opts.ReceiverPort, opts.Token)
		fmt.Println("Start the receiver separately with run-receiver.bat, or pass -receiver <path>.")
	}
	fmt.Println()
	fmt.Print(pairingInstructions(urlBase, primary, all))
	fmt.Println("If Windows Firewall asks, allow the app on private networks.")
	if receiverStarted {
		fmt.Printf("Keep this window open while you play. Press Ctrl+C to stop the receiver and package server.\n")
	} else {
		fmt.Printf("Package server port: %d; render receiver port: %d.\n", opts.Port, opts.ReceiverPort)
		fmt.Println("Press Ctrl+C to stop.")
	}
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
	case <-serveCtx.Done():
		shutdownCtx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		_ = srv.Shutdown(shutdownCtx)
		err := <-errCh
		if err != nil && !errors.Is(err, http.ErrServerClosed) {
			return err
		}
		if ctx.Err() == nil {
			if receiverFailed != nil {
				select {
				case rerr := <-receiverFailed:
					if rerr != nil {
						return fmt.Errorf("render receiver stopped unexpectedly: %w", rerr)
					}
					return errors.New("render receiver stopped unexpectedly")
				default:
				}
			}
		}
		return nil
	}
}
