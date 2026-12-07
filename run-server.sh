#!/bin/sh
# Usage: ./run-server.sh [algo=distance|ray|all] [bots=300] [radius=150] [port=7777] [seed=42]

ROOT=$(cd "$(dirname "$0")" && pwd) || exit 1
cd "$ROOT" || exit 1

ALGO=${1:-distance}
BOTS=${2:-300}
RADIUS=${3:-150}
PORT=${4:-7777}
SEED=${5:-42}

command -v java >/dev/null 2>&1 || { echo "java not found on PATH" >&2; exit 1; }
command -v mvn  >/dev/null 2>&1 || { echo "mvn not found on PATH" >&2; exit 1; }

echo "== building"
mvn -q package || { echo "build failed" >&2; exit 1; }

echo "== server: algo=$ALGO port $PORT (spectator $((PORT + 1))), Ctrl+C to stop"
exec java -cp target/classes server.ServerMain "$BOTS" "$RADIUS" "$PORT" "$SEED" "--algo=$ALGO" --bind 0.0.0.0
