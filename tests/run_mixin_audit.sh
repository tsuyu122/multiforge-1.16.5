#!/bin/bash
# Boots Forge far enough to load mods and apply every MultiForge mixin.
# It never accepts the Minecraft EULA: the server stops right after mod loading.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VERSION="$(tr -d '[:space:]' < "$ROOT_DIR/VERSION")"
FORGE_HOME="${FORGE_HOME:-$ROOT_DIR/.forge-cache}"
MOD_JAR="${MOD_JAR:-$ROOT_DIR/dist/multiforge-1.16.5-${VERSION}.jar}"
SERVER_JAVA="${SERVER_JAVA:-java}"
WORK="$ROOT_DIR/build/mixin-audit"

rm -rf "$WORK"
mkdir -p "$WORK/classes" "$WORK/server/mods"

CP="$(find "$FORGE_HOME/libraries" -name '*.jar' | tr '\n' ':')"
javac --release 8 -proc:none -nowarn -cp "$CP" -d "$WORK/classes" \
  "$ROOT_DIR/tests/mixin-audit/java/multiforgeaudit/MixinAuditMod.java"
cp -r "$ROOT_DIR/tests/mixin-audit/resources/." "$WORK/classes/"
jar cf "$WORK/server/mods/zz-mixin-audit.jar" -C "$WORK/classes" .
cp "$MOD_JAR" "$WORK/server/mods/"

ln -s "$FORGE_HOME/libraries" "$WORK/server/libraries"
cp "$FORGE_HOME"/*.jar "$WORK/server/"

# Forge 1.16.5 needs these to start at all on Java 9 and newer.
OPENS=()
if ! "$SERVER_JAVA" -version 2>&1 | grep -q 'version "1\.8'; then
  OPENS+=(--add-exports=java.base/sun.security.util=ALL-UNNAMED)
  for pkg in java.lang java.util java.util.jar java.lang.invoke java.lang.reflect java.io java.nio; do
    OPENS+=("--add-opens=java.base/$pkg=ALL-UNNAMED")
  done
fi

LOG="$WORK/server.log"
( cd "$WORK/server" && timeout 300 "$SERVER_JAVA" -Xmx2G "${OPENS[@]}" -jar forge-1.16.5-36.2.39.jar nogui ) > "$LOG" 2>&1 || true

if grep -q "MIXIN_AUDIT_PASSED" "$LOG" && ! grep -qE "MixinApplyError|InvalidInjectionException|Mixin apply .*failed" "$LOG"; then
  grep -E "MultiForge|MIXIN_AUDIT" "$LOG" | head -20
  echo "MIXIN_AUDIT_OK"
else
  tail -60 "$LOG"
  echo "MIXIN_AUDIT_FAILED (full log: $LOG)" >&2
  exit 1
fi
