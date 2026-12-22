#!/bin/bash
# Applies every MultiForge mixin through Forge's real class loader, using a test-only
# launch target. Minecraft itself is never started, so no EULA has to be accepted.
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
  "$ROOT_DIR/tests/mixin-audit/java/multiforgeaudit/AuditLaunchProvider.java"
cp -r "$ROOT_DIR/tests/mixin-audit/resources/." "$WORK/classes/"
jar cf "$WORK/audit-target.jar" -C "$WORK/classes" .
cp "$MOD_JAR" "$WORK/server/mods/"

# The explosion parity check needs Forge's class loader, so it rides in this copy of the mod jar.
mkdir -p "$WORK/parity"
javac --release 8 -proc:none -nowarn -cp "$MOD_JAR:$CP" -d "$WORK/parity" \
  "$ROOT_DIR/tests/mixin-audit/parity/multiforgeparity/ExplosionParity.java"
jar uf "$WORK/server/mods/$(basename "$MOD_JAR")" -C "$WORK/parity" .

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
( cd "$WORK/server" && timeout 300 "$SERVER_JAVA" -Xmx2G "${OPENS[@]}" -cp "$WORK/audit-target.jar:forge-1.16.5-36.2.39.jar" \
    cpw.mods.modlauncher.Launcher --launchTarget mfaudit --gameDir . \
    --fml.forgeVersion 36.2.39 --fml.mcVersion 1.16.5 --fml.mcpVersion 20210115.111550 \
    --fml.forgeGroup net.minecraftforge ) > "$LOG" 2>&1 || true

if grep -q "MIXIN_AUDIT_PASSED" "$LOG" && ! grep -qE "MixinApplyError|InvalidInjectionException|Mixin apply .*failed" "$LOG"; then
  grep -E "AUDIT|PARITY|MultiForge" "$LOG" | head -20
  echo "MIXIN_AUDIT_OK"
else
  tail -60 "$LOG"
  echo "MIXIN_AUDIT_FAILED (full log: $LOG)" >&2
  exit 1
fi
