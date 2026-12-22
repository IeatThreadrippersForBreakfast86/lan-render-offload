#!/usr/bin/env bash
# Build the prism-offline tool and run its unit tests.
# Usage: ./build.sh
set -euo pipefail
cd "$(dirname "$0")"

export CGO_ENABLED=0
mkdir -p dist

echo "==> go test ./..."
go test ./...

echo "==> linux/amd64 -> dist/prism-offline"
go build -trimpath -ldflags "-s -w" -o dist/prism-offline .

if [ "${1:-}" != "--linux-only" ]; then
  echo "==> windows/amd64 -> dist/prism-offline.exe"
  GOOS=windows GOARCH=amd64 go build -trimpath -ldflags "-s -w" -o dist/prism-offline.exe .
fi

ls -lh dist
