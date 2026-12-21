#!/usr/bin/env bash
# Build the Go receiver and run its unit tests.
# Usage: ./build.sh
set -euo pipefail
cd "$(dirname "$0")"

export CGO_ENABLED=0
mkdir -p dist

echo "==> go test ./..."
go test ./...

echo "==> linux/amd64 -> dist/lanrender-receiver"
go build -trimpath -ldflags "-s -w" -o dist/lanrender-receiver .

if [ "${1:-}" != "--linux-only" ]; then
  echo "==> windows/amd64 -> dist/lanrender-receiver.exe"
  GOOS=windows GOARCH=amd64 go build -trimpath -ldflags "-s -w" -o dist/lanrender-receiver.exe .
fi

ls -lh dist
