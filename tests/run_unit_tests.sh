#!/bin/bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VERSION="$(tr -d '[:space:]' < "$ROOT_DIR/VERSION")"
FORGE_HOME="${FORGE_HOME:-$ROOT_DIR/.forge-cache}"
MOD_JAR="${MOD_JAR:-$ROOT_DIR/dist/multiforge-1.16.5-${VERSION}.jar}"
NATIVE_LIB="${NATIVE_LIB:-$ROOT_DIR/build/classes/natives/linux-x86_64/libmultiforge_native.so}"
LOG4J=$(find "$FORGE_HOME/libraries/org/apache/logging/log4j" -name "*.jar" | tr '\n' ':')

if [ ! -f "$MOD_JAR" ]; then
  echo "ERROR: $MOD_JAR not found. Run ./build.sh first." >&2
  exit 1
fi

mkdir -p "$ROOT_DIR/build/tests"
javac --release 8 -cp "$MOD_JAR:$LOG4J" -d "$ROOT_DIR/build/tests" "$ROOT_DIR/tests/MultiForgeUnitTest.java"

echo "=== MODE 1: Standard JVM (JavaParallelBackend fallback) ==="
java -Dmultiforge.native.lib="$NATIVE_LIB" -cp "$ROOT_DIR/build/tests:$MOD_JAR:$LOG4J" MultiForgeUnitTest

if [ -n "${JAVA8:-}" ]; then
  echo "=== MODE 3: Java 8 ==="
  "$JAVA8" -cp "$ROOT_DIR/build/tests:$MOD_JAR:$LOG4J" MultiForgeUnitTest
fi

echo "=== MODE 2: Java 21 Panama FFM Native ==="
java --enable-preview --enable-native-access=ALL-UNNAMED -Dmultiforge.native.lib="$NATIVE_LIB" -cp "$ROOT_DIR/build/tests:$MOD_JAR:$LOG4J" MultiForgeUnitTest
