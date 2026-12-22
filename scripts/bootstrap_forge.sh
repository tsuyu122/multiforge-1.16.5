#!/bin/bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
FORGE_VERSION="${FORGE_VERSION:-36.2.39}"
MC_VERSION="${MC_VERSION:-1.16.5}"
FORGE_HOME="${FORGE_HOME:-$ROOT_DIR/.forge-cache}"
INSTALLER_URL="https://maven.minecraftforge.net/net/minecraftforge/forge/${MC_VERSION}-${FORGE_VERSION}/forge-${MC_VERSION}-${FORGE_VERSION}-installer.jar"
INSTALLER_JAR="$FORGE_HOME/forge-${MC_VERSION}-${FORGE_VERSION}-installer.jar"

if [ -f "$FORGE_HOME/libraries/net/minecraftforge/forge/${MC_VERSION}-${FORGE_VERSION}/forge-${MC_VERSION}-${FORGE_VERSION}-server.jar" ]; then
  echo "Forge ${MC_VERSION}-${FORGE_VERSION} libraries already present at $FORGE_HOME"
  exit 0
fi

mkdir -p "$FORGE_HOME"
echo "Downloading Forge ${MC_VERSION}-${FORGE_VERSION} installer..."
curl -fsSL -o "$INSTALLER_JAR" "$INSTALLER_URL"

echo "Installing Forge server libraries into $FORGE_HOME..."
(
  cd "$FORGE_HOME"
  java -jar "$INSTALLER_JAR" --installServer
)
rm -f "$INSTALLER_JAR" "$FORGE_HOME/forge-${MC_VERSION}-${FORGE_VERSION}-installer.jar.log"
echo "BOOTSTRAP_OK: $FORGE_HOME"
