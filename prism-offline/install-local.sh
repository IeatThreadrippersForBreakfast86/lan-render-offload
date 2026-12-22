#!/usr/bin/env bash
# Install the offline "LAN Render 1.21.1" Prism instance on the Lubuntu laptop
# (A8) from a local prism-pack.tar, for example the one in
# lanrender-offline-kit.zip. No Windows PC and no internet access are needed.
# Needs only bash, tar and the bundled Java 21 runtime from the package.
set -euo pipefail

NEOFORM_VERSION='1.21.1-20240808.144430'
NEO_VERSION='21.1.268'

PACKAGE=""
PRISM_DIR="${PRISM_DIR:-}"
REPLACE_INSTANCE=0
KEEP_CACHE=0
ENABLE_OFFLOAD=0
RECEIVER_HOST="127.0.0.1"
TOKEN="change-me"

usage() {
  cat <<EOF
Install the offline LAN Render 1.21.1 instance for Prism Launcher from a local package.

Usage: bash install-local.sh [options]

  --package FILE      prism-pack.tar from the kit ZIP. Default: search the current
                      folder and ./lanrender-offline.
  --prism-dir DIR     Prism data folder (default: auto-detect, including Flatpak).
  --host HOST         Windows 11 PC receiver address written into the config.
                      This also turns LAN offload on. Default: off (local play
                      with the bundled performance engine: Sodium and support mods).
  --token TOKEN       Receiver token written into the config (default: change-me).
  --replace-instance  Delete an existing LanRender-1.21.1 instance and reinstall it.
  --keep-cache        Keep the unpacked package in ~/.cache/lanrender-prism.
  -h, --help          Show this help.

Close Prism Launcher before you run this script.
EOF
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    --package)
      [ "$#" -ge 2 ] || { echo "--package needs a value" >&2; exit 2; }
      PACKAGE="$2"; shift 2 ;;
    --prism-dir)
      [ "$#" -ge 2 ] || { echo "--prism-dir needs a value" >&2; exit 2; }
      PRISM_DIR="$2"; shift 2 ;;
    --host)
      [ "$#" -ge 2 ] || { echo "--host needs a value" >&2; exit 2; }
      RECEIVER_HOST="$2"; ENABLE_OFFLOAD=1; shift 2 ;;
    --token)
      [ "$#" -ge 2 ] || { echo "--token needs a value" >&2; exit 2; }
      TOKEN="$2"; shift 2 ;;
    --replace-instance)
      REPLACE_INSTANCE=1; shift ;;
    --keep-cache)
      KEEP_CACHE=1; shift ;;
    -h|--help)
      usage; exit 0 ;;
    *)
      echo "Unknown option: $1" >&2
      usage >&2
      exit 2 ;;
  esac
done

if ! [[ "$TOKEN" =~ ^[A-Za-z0-9._-]{1,128}$ ]]; then
  echo "Token must contain only letters, digits, '.', '_' or '-' (1 to 128 characters)." >&2
  exit 2
fi
if ! [[ "$RECEIVER_HOST" =~ ^[A-Za-z0-9.:_-]{1,253}$ ]]; then
  echo "Receiver host is not valid: $RECEIVER_HOST" >&2
  exit 2
fi

command -v tar >/dev/null 2>&1 || { echo "tar is required." >&2; exit 1; }

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [ -z "$PACKAGE" ]; then
  for candidate in \
    "prism-pack.tar" \
    "lanrender-offline/prism-pack.tar" \
    "$SCRIPT_DIR/prism-pack.tar" \
    "$SCRIPT_DIR/lanrender-offline/prism-pack.tar" \
    "$SCRIPT_DIR/../lanrender-offline/prism-pack.tar"; do
    if [ -f "$candidate" ]; then
      PACKAGE="$candidate"
      break
    fi
  done
fi
if [ -z "$PACKAGE" ] || [ ! -f "$PACKAGE" ] || [ ! -s "$PACKAGE" ]; then
  echo "prism-pack.tar was not found." >&2
  echo "Unzip lanrender-offline-kit.zip first, then run this script from that folder," >&2
  echo "or pass --package /path/to/prism-pack.tar." >&2
  exit 1
fi
PACKAGE="$(cd "$(dirname "$PACKAGE")" && pwd)/$(basename "$PACKAGE")"
echo "Package: $PACKAGE"

find_prism_dir() {
  local d flatpak_data
  local flatpak_candidates=()
  local other_candidates=()
  flatpak_data="$HOME/.var/app/org.prismlauncher.PrismLauncher/data/PrismLauncher"
  flatpak_candidates+=("$flatpak_data")
  shopt -s nullglob
  for d in "$HOME"/.var/app/*/data/PrismLauncher; do
    case "$d" in
      "$flatpak_data") ;;
      *) flatpak_candidates+=("$d") ;;
    esac
  done
  shopt -u nullglob
  if [ -n "${XDG_DATA_HOME:-}" ]; then
    other_candidates+=("$XDG_DATA_HOME/PrismLauncher")
  fi
  other_candidates+=("$HOME/.local/share/PrismLauncher")
  local candidates=("${flatpak_candidates[@]}" "${other_candidates[@]}")

  # 1. A folder with real Prism data (config, account, or a non-empty instances folder).
  for d in "${candidates[@]}"; do
    if [ -f "$d/accounts.json" ] || [ -f "$d/prismlauncher.cfg" ] || \
       { [ -d "$d/instances" ] && [ -n "$(ls -A "$d/instances" 2>/dev/null)" ]; }; then
      printf '%s\n' "$d"
      return 0
    fi
  done
  # 2. A folder with other Prism data.
  for d in "${candidates[@]}"; do
    if [ -d "$d/instances" ] || [ -d "$d/libraries" ] || [ -d "$d/assets" ]; then
      printf '%s\n' "$d"
      return 0
    fi
  done
  # 3. Flatpak app is installed: use its data folder.
  if command -v flatpak >/dev/null 2>&1 && flatpak info org.prismlauncher.PrismLauncher >/dev/null 2>&1; then
    mkdir -p "$flatpak_data" || return 1
    printf '%s\n' "$flatpak_data"
    return 0
  fi
  # 4. Any existing folder with files.
  for d in "${candidates[@]}"; do
    if [ -d "$d" ] && [ -n "$(ls -A "$d" 2>/dev/null)" ]; then
      printf '%s\n' "$d"
      return 0
    fi
  done
  return 1
}

if [ -n "$PRISM_DIR" ]; then
  mkdir -p "$PRISM_DIR" || { echo "Cannot create Prism folder: $PRISM_DIR" >&2; exit 1; }
else
  if ! PRISM_DIR="$(find_prism_dir)"; then
    echo "Could not find the Prism Launcher data folder." >&2
    echo "Run the script as your normal user, not with sudo." >&2
    echo "Start Prism once, then run this script again." >&2
    echo "Checked: $HOME/.local/share/PrismLauncher" >&2
    echo "Checked: $HOME/.var/app/org.prismlauncher.PrismLauncher/data/PrismLauncher" >&2
    echo "Or pass --prism-dir /path/to/PrismLauncher." >&2
    exit 1
  fi
fi
PRISM_DIR="$(cd "$PRISM_DIR" && pwd)"
echo "Prism data folder: $PRISM_DIR"

INST="$PRISM_DIR/instances/LanRender-1.21.1"
if [ -d "$INST" ] && [ "$REPLACE_INSTANCE" -ne 1 ]; then
  echo "Instance already exists: $INST" >&2
  echo "Run again with --replace-instance to delete and reinstall this instance." >&2
  echo "That deletes the instance's worlds and settings." >&2
  exit 1
fi

CACHE_DIR="${XDG_CACHE_HOME:-$HOME/.cache}/lanrender-prism"
mkdir -p "$CACHE_DIR"
UNPACK="$CACHE_DIR/unpack"

echo "Extracting the Prism package ..."
rm -rf "$UNPACK"
mkdir -p "$UNPACK"
tar -xf "$PACKAGE" -C "$UNPACK"
for d in libraries assets instance jre; do
  if [ ! -d "$UNPACK/$d" ]; then
    echo "Package is missing the $d folder." >&2
    exit 1
  fi
done

echo "Installing game libraries and assets into Prism ..."
mkdir -p "$PRISM_DIR/libraries" "$PRISM_DIR/assets"
cp -a "$UNPACK/libraries/." "$PRISM_DIR/libraries/"
cp -a "$UNPACK/assets/." "$PRISM_DIR/assets/"

shopt -s nullglob
jre_files=("$UNPACK"/jre/*.tar.gz)
shopt -u nullglob
if [ "${#jre_files[@]}" -ne 1 ]; then
  echo "Package must contain one Java runtime archive in jre/." >&2
  exit 1
fi
JRE_TGZ="${jre_files[0]}"
JRE_DIR="$PRISM_DIR/lanrender-jre21"
rm -rf "$JRE_DIR"
mkdir -p "$JRE_DIR"
echo "Installing Java 21 runtime ..."
tar -xzf "$JRE_TGZ" -C "$JRE_DIR" --strip-components=1
JAVA="$JRE_DIR/bin/java"
if [ ! -x "$JAVA" ]; then
  echo "Java runtime install failed: $JAVA is missing." >&2
  exit 1
fi
java_out="$("$JAVA" -version 2>&1)"
echo "${java_out%%$'\n'*}"

# The phone kit does not contain the patched client files, because the NeoForge
# installer normally downloads one input (the Mojang mappings) while it builds
# them. The mappings file is in the package. Build the other patched files here
# with the bundled Java 21 and the libraries that are already on disk.
LIB_DIR="$PRISM_DIR/libraries"
CLIENT_DIR="$LIB_DIR/net/minecraft/client/$NEOFORM_VERSION"
NEOFORM_DIR="$LIB_DIR/net/neoforged/neoform/$NEOFORM_VERSION"
NEOFORGE_DIR="$LIB_DIR/net/neoforged/neoforge/$NEO_VERSION"
PATCH_OUTPUTS=(
  "$CLIENT_DIR/client-$NEOFORM_VERSION-mappings.txt"
  "$CLIENT_DIR/client-$NEOFORM_VERSION-slim.jar"
  "$CLIENT_DIR/client-$NEOFORM_VERSION-extra.jar"
  "$CLIENT_DIR/client-$NEOFORM_VERSION-srg.jar"
  "$NEOFORM_DIR/neoform-$NEOFORM_VERSION-mappings.txt"
  "$NEOFORM_DIR/neoform-$NEOFORM_VERSION-mappings-merged.txt"
  "$NEOFORGE_DIR/neoforge-$NEO_VERSION-client.jar"
)
need_patch=0
for f in "${PATCH_OUTPUTS[@]}"; do
  if [ ! -s "$f" ]; then
    need_patch=1
    break
  fi
done

if [ "$need_patch" -eq 1 ]; then
  echo "Preparing the NeoForge patched client files locally (no internet needed) ..."
  LZMA="$UNPACK/data/client.lzma"
  if [ ! -s "$LZMA" ]; then
    echo "Package is missing data/client.lzma. Build the kit again with the Android app." >&2
    exit 1
  fi
  for f in \
    "$CLIENT_DIR/client-$NEOFORM_VERSION-mappings.txt" \
    "$LIB_DIR/net/neoforged/neoform/$NEOFORM_VERSION/neoform-$NEOFORM_VERSION.zip" \
    "$LIB_DIR/com/mojang/minecraft/1.21.1/minecraft-1.21.1-client.jar" \
    "$LIB_DIR/net/neoforged/installertools/installertools/2.1.2/installertools-2.1.2.jar" \
    "$LIB_DIR/net/neoforged/installertools/jarsplitter/2.1.2/jarsplitter-2.1.2.jar" \
    "$LIB_DIR/net/neoforged/AutoRenamingTool/2.0.3/AutoRenamingTool-2.0.3-all.jar" \
    "$LIB_DIR/net/neoforged/installertools/binarypatcher/2.1.2/binarypatcher-2.1.2-fatjar.jar"; do
    if [ ! -s "$f" ]; then
      echo "Package is missing a file needed to build the NeoForge client: $f" >&2
      exit 1
    fi
  done

  CP_INSTALLERTOOLS="$LIB_DIR/net/neoforged/installertools/installertools/2.1.2/installertools-2.1.2.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/net/neoforged/srgutils/1.0.0/srgutils-1.0.0.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/net/md-5/SpecialSource/1.11.0/SpecialSource-1.11.0.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/net/sf/jopt-simple/jopt-simple/5.0.4/jopt-simple-5.0.4.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/com/google/code/gson/gson/2.8.9/gson-2.8.9.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/de/siegmar/fastcsv/2.0.0/fastcsv-2.0.0.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/org/ow2/asm/asm-commons/9.3/asm-commons-9.3.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/net/neoforged/installertools/cli-utils/2.1.2/cli-utils-2.1.2.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/com/google/guava/guava/20.0/guava-20.0.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/com/opencsv/opencsv/4.4/opencsv-4.4.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/org/ow2/asm/asm-analysis/9.3/asm-analysis-9.3.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/org/ow2/asm/asm-tree/9.3/asm-tree-9.3.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/org/ow2/asm/asm/9.3/asm-9.3.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/org/apache/commons/commons-text/1.3/commons-text-1.3.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/org/apache/commons/commons-lang3/3.8.1/commons-lang3-3.8.1.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/commons-beanutils/commons-beanutils/1.9.3/commons-beanutils-1.9.3.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/org/apache/commons/commons-collections4/4.2/commons-collections4-4.2.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/commons-logging/commons-logging/1.2/commons-logging-1.2.jar"
  CP_INSTALLERTOOLS="$CP_INSTALLERTOOLS:$LIB_DIR/commons-collections/commons-collections/3.2.2/commons-collections-3.2.2.jar"
  CP_JARSPLITTER="$LIB_DIR/net/neoforged/installertools/jarsplitter/2.1.2/jarsplitter-2.1.2.jar"
  CP_JARSPLITTER="$CP_JARSPLITTER:$LIB_DIR/net/sf/jopt-simple/jopt-simple/5.0.4/jopt-simple-5.0.4.jar"
  CP_JARSPLITTER="$CP_JARSPLITTER:$LIB_DIR/net/neoforged/srgutils/1.0.0/srgutils-1.0.0.jar"
  CP_JARSPLITTER="$CP_JARSPLITTER:$LIB_DIR/net/neoforged/installertools/cli-utils/2.1.2/cli-utils-2.1.2.jar"
  CP_ART="$LIB_DIR/net/neoforged/AutoRenamingTool/2.0.3/AutoRenamingTool-2.0.3-all.jar"
  CP_BINARYPATCHER="$LIB_DIR/net/neoforged/installertools/binarypatcher/2.1.2/binarypatcher-2.1.2-fatjar.jar"

  PROC_LOG="$CACHE_DIR/neoforge-processor.log"
  : > "$PROC_LOG"
  run_proc() {
    local label="$1"
    shift
    echo "  - $label"
    if ! "$@" >>"$PROC_LOG" 2>&1; then
      echo "Error: $label failed." >&2
      tail -n 25 "$PROC_LOG" >&2 || true
      exit 1
    fi
  }

  run_proc "extract NeoForm mappings" \
    "$JAVA" -Xmx1g -cp "$CP_INSTALLERTOOLS" net.neoforged.installertools.ConsoleTool \
    --task MCP_DATA \
    --input "$NEOFORM_DIR/neoform-$NEOFORM_VERSION.zip" \
    --output "$NEOFORM_DIR/neoform-$NEOFORM_VERSION-mappings.txt" \
    --key mappings
  run_proc "merge mappings" \
    "$JAVA" -Xmx1g -cp "$CP_INSTALLERTOOLS" net.neoforged.installertools.ConsoleTool \
    --task MERGE_MAPPING \
    --left "$NEOFORM_DIR/neoform-$NEOFORM_VERSION-mappings.txt" \
    --right "$CLIENT_DIR/client-$NEOFORM_VERSION-mappings.txt" \
    --output "$NEOFORM_DIR/neoform-$NEOFORM_VERSION-mappings-merged.txt" \
    --classes --fields --methods --reverse-right
  run_proc "split Minecraft client jar" \
    "$JAVA" -Xmx1g -cp "$CP_JARSPLITTER" net.neoforged.jarsplitter.ConsoleTool \
    --input "$LIB_DIR/com/mojang/minecraft/1.21.1/minecraft-1.21.1-client.jar" \
    --slim "$CLIENT_DIR/client-$NEOFORM_VERSION-slim.jar" \
    --extra "$CLIENT_DIR/client-$NEOFORM_VERSION-extra.jar" \
    --srg "$NEOFORM_DIR/neoform-$NEOFORM_VERSION-mappings-merged.txt"
  run_proc "rename Minecraft classes" \
    "$JAVA" -Xmx1g -cp "$CP_ART" net.neoforged.art.Main \
    --input "$CLIENT_DIR/client-$NEOFORM_VERSION-slim.jar" \
    --output "$CLIENT_DIR/client-$NEOFORM_VERSION-srg.jar" \
    --names "$NEOFORM_DIR/neoform-$NEOFORM_VERSION-mappings-merged.txt" \
    --ann-fix --ids-fix --src-fix --record-fix
  run_proc "patch Minecraft classes" \
    "$JAVA" -Xmx1g -cp "$CP_BINARYPATCHER" net.neoforged.binarypatcher.ConsoleTool \
    --clean "$CLIENT_DIR/client-$NEOFORM_VERSION-srg.jar" \
    --output "$NEOFORGE_DIR/neoforge-$NEO_VERSION-client.jar" \
    --apply "$LZMA"

  for f in "${PATCH_OUTPUTS[@]}"; do
    if [ ! -s "$f" ]; then
      echo "NeoForge client file was not created: $f" >&2
      exit 1
    fi
  done
  rm -f "$PROC_LOG"
  echo "NeoForge client files are ready."
fi

INST="$PRISM_DIR/instances/LanRender-1.21.1"
if [ -d "$INST" ]; then
  echo "Removing existing instance $INST ..."
  rm -rf "$INST"
fi
mkdir -p "$INST" "$PRISM_DIR/instances"
cp -a "$UNPACK/instance/." "$INST/"
mkdir -p "$INST/minecraft/config"

ENABLED=false
if [ "$ENABLE_OFFLOAD" -eq 1 ]; then
  ENABLED=true
fi
PERF_DIR="$INST/minecraft/performance-mods"
if [ "$ENABLE_OFFLOAD" -eq 0 ]; then
  if [ -d "$PERF_DIR" ] && compgen -G "$PERF_DIR/*.jar" >/dev/null; then
    cp "$PERF_DIR"/*.jar "$INST/minecraft/mods/"
    rm -rf "$PERF_DIR"
  else
    echo "Warning: package has no performance mods; the local performance engine is not installed." >&2
  fi
fi
cat > "$INST/minecraft/config/lanrender.json" <<EOF
{
  "enabled": $ENABLED,
  "receiverHost": "$RECEIVER_HOST",
  "receiverPort": 25570,
  "token": "$TOKEN",
  "failOpen": true,
  "connectTimeoutMs": 300,
  "requestTimeoutMs": 3000,
  "autoReconnectMs": 2000,
  "compression": true,
  "responseCompression": true,
  "immediateMinVertices": 4096,
  "localOptimizations": true,
  "localTerrainBatching": true
}
EOF
cat > "$INST/instance.cfg" <<EOF
[General]
ConfigVersion=1.2
InstanceType=OneSix
name=LAN Render 1.21.1
iconKey=default
AutomaticJava=false
OverrideJavaLocation=true
JavaPath=$JAVA
OverrideJavaArgs=true
JvmArgs=-XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=100 -XX:+UnlockExperimentalVMOptions -XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M -XX:G1ReservePercent=15 -XX:InitiatingHeapOccupancyPercent=20 -XX:+DisableExplicitGC
OverrideMemory=false
OverrideConsole=false
OverrideWindow=false
OverrideMiscellaneous=false
OverrideNativeWorkarounds=false
OverridePerformance=false
UseAccountForInstance=false
ManagedPack=false
EOF

if [ "$KEEP_CACHE" -ne 1 ]; then
  rm -rf "$UNPACK"
fi

echo
echo "Done. The offline instance is installed."
echo
echo "Next steps:"
echo "  1. Start Prism Launcher. Close it first if it was open."
echo "  2. Select \"LAN Render 1.21.1\", open Launch, click Launch Offline."
echo "  3. Open a single-player world."
echo
if [ "$ENABLE_OFFLOAD" -eq 1 ]; then
  echo "LAN offload is on. Receiver: $RECEIVER_HOST port 25570, token $TOKEN."
  echo "The bundled performance mods stay inactive in performance-mods/ because Sodium conflicts with LAN offload."
else
  echo "LAN offload is off (enabled=false). The local performance engine is on: Sodium and support mods."
  echo "To use LAN offload later, reinstall with --replace-instance --host <windows-pc-ip>."
fi
echo
echo "Game folder: $INST/minecraft"
echo "Java:        $JAVA"
echo "Config:      $INST/minecraft/config/lanrender.json"
