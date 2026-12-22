package main

import (
	"archive/zip"
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"syscall"
)

const toolVersion = "1.4.0"

func usage() {
	fmt.Print(`prism-offline - offline Prism package builder and LAN server for LAN Render Offload

Builds a complete offline Prism instance for Minecraft 1.21.1, LWJGL 3.3.3,
NeoForge 21.1.268, LanRender 0.2.0 with the custom local engine, and Java 21
(Linux x64), then serves it to the Lubuntu laptop (A8) over LAN. Prism then
needs no internet or downloads on the Lubuntu laptop.

Usage:
  prism-offline run   [-mod lanrender-0.2.0.jar] [-out prism-pack] [-port 25571] [-token change-me] [-host IP] [-receiver EXE] [-receiver-port 25570]
      Build the package if prism-pack\prism-pack.tar does not exist, then serve it.
  prism-offline build [-mod lanrender-0.2.0.jar] [-out prism-pack] [-jobs 16] [-keep]
      Build only. Needs internet on this PC (about 1.2 GB of downloads).
  prism-offline serve [-dir prism-pack] [-port 25571] [-token change-me] [-host IP] [-receiver EXE] [-receiver-port 25570]
      Serve an existing package. Needs no internet. Also serves the kit made by
      the LAN Render Kit Android app (tar next to prism-offline.exe). With
      -receiver, it also starts the render receiver with the same token so one
      window is enough for pairing and play.
  prism-offline version
  prism-offline help

The mod jar defaults to lanrender-0.2.0.jar next to the program or in .\release\.
`)
}

func main() {
	if len(os.Args) < 2 {
		usage()
		os.Exit(2)
	}
	cmd := os.Args[1]
	args := os.Args[2:]
	var err error
	switch cmd {
	case "build":
		err = cmdBuild(args)
	case "serve":
		err = cmdServe(args)
	case "run":
		err = cmdRun(args)
	case "version", "--version", "-v":
		fmt.Printf("prism-offline %s (LAN Render Offload %s, Minecraft %s, NeoForge %s)\n", toolVersion, modVersion, mcVersion, neoVersion)
	case "help", "--help", "-h":
		usage()
	default:
		fmt.Fprintf(os.Stderr, "unknown command %q\n\n", cmd)
		usage()
		os.Exit(2)
	}
	if err != nil {
		if errors.Is(err, flag.ErrHelp) {
			return
		}
		fmt.Fprintf(os.Stderr, "error: %v\n", err)
		os.Exit(1)
	}
}

func addBuildFlags(fs *flag.FlagSet, o *buildOptions) {
	fs.StringVar(&o.OutDir, "out", "prism-pack", "output folder for prism-pack.tar")
	fs.StringVar(&o.ModJar, "mod", "", "path to "+modJarName)
	fs.IntVar(&o.Jobs, "jobs", 16, "parallel downloads")
	fs.BoolVar(&o.Keep, "keep", false, "keep the staging folder after packing")
}

func addServeFlags(fs *flag.FlagSet, o *serveOptions) {
	defaultToken := os.Getenv("LANRENDER_TOKEN")
	if defaultToken == "" {
		defaultToken = "change-me"
	}
	fs.StringVar(&o.Host, "host", "", "Windows 11 PC IPv4 address or name written into the Lubuntu laptop installer")
	fs.IntVar(&o.Port, "port", 25571, "TCP port for the package server on the Windows 11 PC")
	fs.StringVar(&o.Token, "token", defaultToken, "receiver token written into the Lubuntu laptop config and passed to -receiver")
	fs.StringVar(&o.Receiver, "receiver", "", "path to lanrender-receiver to start with the same token (optional)")
	fs.IntVar(&o.ReceiverPort, "receiver-port", 25570, "TCP port for the started render receiver")
}

func cmdBuild(args []string) error {
	fs := flag.NewFlagSet("build", flag.ContinueOnError)
	var o buildOptions
	addBuildFlags(fs, &o)
	if err := fs.Parse(args); err != nil {
		return err
	}
	if fs.NArg() > 0 {
		return fmt.Errorf("unexpected argument: %s", strings.Join(fs.Args(), " "))
	}
	modPath, err := findModJar(o.ModJar)
	if err != nil {
		return err
	}
	o.ModJar = modPath
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	tarPath, err := buildPackage(ctx, o)
	if err != nil {
		return err
	}
	absTar, _ := filepath.Abs(tarPath)
	fmt.Printf("\nPackage ready: %s\n\nStart the LAN server on this PC:\n  prism-offline serve -dir %q\n", absTar, o.OutDir)
	return nil
}

func cmdServe(args []string) error {
	fs := flag.NewFlagSet("serve", flag.ContinueOnError)
	var o serveOptions
	addServeFlags(fs, &o)
	fs.StringVar(&o.Dir, "dir", "prism-pack", "folder that holds prism-pack.tar")
	if err := fs.Parse(args); err != nil {
		return err
	}
	if fs.NArg() > 0 {
		return fmt.Errorf("unexpected argument: %s", strings.Join(fs.Args(), " "))
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	return servePackage(ctx, o)
}

func cmdRun(args []string) error {
	fs := flag.NewFlagSet("run", flag.ContinueOnError)
	var bo buildOptions
	var so serveOptions
	addBuildFlags(fs, &bo)
	addServeFlags(fs, &so)
	if err := fs.Parse(args); err != nil {
		return err
	}
	if fs.NArg() > 0 {
		return fmt.Errorf("unexpected argument: %s", strings.Join(fs.Args(), " "))
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	tarPath := filepath.Join(bo.OutDir, "prism-pack.tar")
	if st, err := os.Stat(tarPath); err != nil || st.Size() < 100*1024*1024 {
		modPath, err := findModJar(bo.ModJar)
		if err != nil {
			return err
		}
		bo.ModJar = modPath
		fmt.Println("Building the offline Prism package.")
		fmt.Println("The first build needs internet on this PC and downloads about 1.1 GB from Mojang, NeoForge and Adoptium.")
		if _, err := buildPackage(ctx, bo); err != nil {
			return err
		}
	} else {
		fmt.Printf("Using existing package: %s\n", tarPath)
	}
	if err := ctx.Err(); err != nil {
		return nil
	}
	so.Dir = bo.OutDir
	return servePackage(ctx, so)
}

func findModJar(flagVal string) (string, error) {
	if flagVal != "" {
		abs, err := filepath.Abs(flagVal)
		if err != nil {
			return "", err
		}
		if err := validateModJar(abs); err != nil {
			return "", err
		}
		return abs, nil
	}
	candidates := []string{
		modJarName,
		filepath.Join("release", modJarName),
	}
	if exe, err := os.Executable(); err == nil {
		exeDir := filepath.Dir(exe)
		candidates = append(candidates,
			filepath.Join(exeDir, modJarName),
			filepath.Join(exeDir, "..", "release", modJarName),
		)
	}
	for _, c := range candidates {
		if err := validateModJar(c); err == nil {
			abs, err := filepath.Abs(c)
			if err != nil {
				return "", err
			}
			return abs, nil
		}
	}
	return "", fmt.Errorf("cannot find %s; put it next to prism-offline or pass -mod <path>", modJarName)
}

func validateModJar(path string) error {
	st, err := os.Stat(path)
	if err != nil {
		return err
	}
	if st.IsDir() {
		return fmt.Errorf("%s is a folder, not a jar", path)
	}
	zr, err := zip.OpenReader(path)
	if err != nil {
		return fmt.Errorf("%s is not a jar file: %w", path, err)
	}
	defer zr.Close()
	for _, f := range zr.File {
		if f.Name == "META-INF/neoforge.mods.toml" || f.Name == "META-INF/mods.toml" {
			rc, err := f.Open()
			if err != nil {
				return err
			}
			data, readErr := io.ReadAll(io.LimitReader(rc, 256<<10))
			rc.Close()
			if readErr != nil {
				return readErr
			}
			if strings.Contains(string(data), "lanrender") {
				return nil
			}
			return fmt.Errorf("%s is not the LAN Render mod", path)
		}
	}
	return fmt.Errorf("%s has no mod metadata file", path)
}
