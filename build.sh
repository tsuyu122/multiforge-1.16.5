#!/bin/bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
VERSION="$(tr -d '[:space:]' < "$ROOT_DIR/VERSION")"
FORGE_HOME="${FORGE_HOME:-$ROOT_DIR/.forge-cache}"
BUILD_DIR="$ROOT_DIR/build"
CLASSES_DIR="$BUILD_DIR/classes"
DIST_DIR="$ROOT_DIR/dist"
OUT_JAR="$DIST_DIR/multiforge-1.16.5-${VERSION}.jar"

if [ ! -d "$FORGE_HOME/libraries" ]; then
  echo "ERROR: FORGE_HOME=$FORGE_HOME does not contain libraries/." >&2
  echo "Run ./scripts/bootstrap_forge.sh first or set FORGE_HOME=/path/to/forge-server." >&2
  exit 1
fi

rm -rf "$BUILD_DIR"
mkdir -p "$CLASSES_DIR/META-INF/versions/21" "$CLASSES_DIR/natives/linux-x86_64" "$DIST_DIR"

echo "[1/5] Compiling native library (x86_64 AVX2 + OpenMP)..."
gcc -O3 -march=x86-64-v3 -fopenmp -shared -fPIC \
  -o "$CLASSES_DIR/natives/linux-x86_64/libmultiforge_native.so" \
  "$ROOT_DIR/native/multiforge_native.c" -lm

echo "[2/5] Resolving Forge 1.16.5 + Mixin compile classpath..."
FORGE_SERVER_JAR="$FORGE_HOME/libraries/net/minecraftforge/forge/1.16.5-36.2.39/forge-1.16.5-36.2.39-server.jar"
FORGE_UNIV_JAR="$FORGE_HOME/libraries/net/minecraftforge/forge/1.16.5-36.2.39/forge-1.16.5-36.2.39-universal.jar"
MC_SRG_JAR="$FORGE_HOME/libraries/net/minecraft/server/1.16.5-20210115.111550/server-1.16.5-20210115.111550-srg.jar"

CP="$FORGE_SERVER_JAR:$FORGE_UNIV_JAR:$MC_SRG_JAR"
while IFS= read -r jar; do
  CP="$CP:$jar"
done < <(find "$FORGE_HOME/libraries" -name "*.jar" | sort)

echo "[3/5] Compiling Java 11 base classes..."
find "$ROOT_DIR/src/main/java" -name "*.java" > "$BUILD_DIR/sources11.txt"
javac --release 11 -encoding UTF-8 -cp "$CP" -d "$CLASSES_DIR" @"$BUILD_DIR/sources11.txt"

echo "[4/5] Compiling Java 21 Panama FFM classes..."
find "$ROOT_DIR/src/main/java21" -name "*.java" > "$BUILD_DIR/sources21.txt"
javac --release 21 --enable-preview -encoding UTF-8 -cp "$CLASSES_DIR:$CP" -d "$CLASSES_DIR/META-INF/versions/21" @"$BUILD_DIR/sources21.txt"

echo "[5/5] Packaging Multi-Release Mod JAR (v${VERSION})..."
cp -r "$ROOT_DIR/src/main/resources/." "$CLASSES_DIR/"
printf '%s\n' "$VERSION" > "$CLASSES_DIR/multiforge.version"
sed -i "s/^version=\"[^\"]*\"/version=\"${VERSION}\"/" "$CLASSES_DIR/META-INF/mods.toml"

cat > "$BUILD_DIR/MANIFEST.MF" << EOF
Manifest-Version: 1.0
Multi-Release: true
MixinConfigs: multiforge.mixins.json
Implementation-Title: MultiForge
Implementation-Version: ${VERSION}
Implementation-Vendor: tsuyu122

EOF

jar cfm "$OUT_JAR" "$BUILD_DIR/MANIFEST.MF" -C "$CLASSES_DIR" .
ls -lh "$OUT_JAR"
echo "BUILD_OK: $OUT_JAR"
