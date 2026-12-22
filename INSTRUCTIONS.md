# LAN Render Offload - Instructions

Setup, build and usage steps for LAN Render Offload. For what the project is
and how it works, see [`README.md`](README.md). For the wire format, see
[`docs/PROTOCOL.md`](docs/PROTOCOL.md).

Ports: **25571/tcp** is the package server (only during A8 install).
**25570/tcp** is the render receiver (while playing). All machines must be on
the same LAN or Wi-Fi.

## Paths

| Goal | Go to |
| --- | --- |
| Laptop has no internet; A8 needs an offline Prism instance | [Part 1](#part-1---offline-setup-with-the-android-kit) |
| Laptop has internet; build the package on the laptop | [Part 2](#part-2---build-on-the-laptop) |
| Add the mod to an existing instance | [Part 3](#part-3---manual-mod-and-receiver-setup) |
| Play without the receiver | [Standalone mode](#standalone-mode) |
| Build from source | [Part 4](#part-4---build-from-source) |
| Flags, errors, firewall | [Part 5](#part-5---reference), [Part 6](#part-6---troubleshooting) |
