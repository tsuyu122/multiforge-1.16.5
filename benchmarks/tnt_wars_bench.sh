#!/bin/bash
set -euo pipefail

SERVER_DIR="${SERVER_DIR:-./server}"
FORGE_JAR="${FORGE_JAR:-forge-1.16.5-36.2.39.jar}"
JAVA_BIN="${JAVA_BIN:-java}"
LOG_FILE="$SERVER_DIR/tnt_wars.log"

cd "$SERVER_DIR"
rm -rf world
cat > server.properties << 'EOF'
server-port=25566
server-ip=127.0.0.1
motd=MultiForge TNT Wars Bench
online-mode=false
level-type=flat
enable-command-block=true
allow-flight=true
max-tick-time=60000
EOF

(
  sleep 24
  echo "forceload add -64 -64 64 64"
  echo "fill 28 4 28 35 8 35 minecraft:tnt"
  echo "fill -35 4 28 -28 8 35 minecraft:tnt"
  echo "fill 28 4 -35 35 8 -28 minecraft:tnt"
  echo "fill -35 4 -35 -28 8 -28 minecraft:tnt"
  echo "setblock 31 9 31 minecraft:redstone_block"
  echo "setblock -31 9 31 minecraft:redstone_block"
  echo "setblock 31 9 -31 minecraft:redstone_block"
  echo "setblock -31 9 -31 minecraft:redstone_block"
  sleep 10
  echo "multiforge status"
  echo "forge tps"
  sleep 2
  echo "stop"
) | timeout 75s "$JAVA_BIN" -Xms2G -Xmx6G -XX:+UseZGC -XX:+ZGenerational \
  --enable-preview --enable-native-access=ALL-UNNAMED \
  --add-opens=java.base/java.lang=ALL-UNNAMED \
  --add-opens=java.base/java.util=ALL-UNNAMED \
  --add-opens=java.base/java.util.jar=ALL-UNNAMED \
  --add-opens=java.base/java.util.concurrent=ALL-UNNAMED \
  --add-opens=java.base/java.security=ALL-UNNAMED \
  --add-opens=java.base/java.lang.invoke=ALL-UNNAMED \
  --add-opens=java.base/java.nio=ALL-UNNAMED \
  --add-opens=java.base/java.io=ALL-UNNAMED \
  --add-opens=java.base/java.net=ALL-UNNAMED \
  --add-opens=java.base/sun.nio.ch=ALL-UNNAMED \
  --add-opens=java.base/java.lang.reflect=ALL-UNNAMED \
  --add-exports=java.base/sun.security.util=ALL-UNNAMED \
  -jar "$FORGE_JAR" nogui > "$LOG_FILE" 2>&1

grep -E "Done \(|MultiForge|Region#|Mean tick|Overall|Exception|ERROR|Stopping|keep up" "$LOG_FILE" | tail -n 35
