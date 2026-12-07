#!/bin/sh
# Usage:
#   ./run-latency-view.sh <host> [port=7777] [simDelayMs=0]
#   ./run-latency-view.sh --local [algo=ray] [simDelayMs=0]

ROOT=$(cd "$(dirname "$0")" && pwd) || exit 1
cd "$ROOT" || exit 1

command -v java >/dev/null 2>&1 || { echo "java not found on PATH" >&2; exit 1; }
command -v mvn  >/dev/null 2>&1 || { echo "mvn not found on PATH" >&2; exit 1; }

SERVER_PID=""
SERVER_LOG=""
cleanup() {
  [ -n "$SERVER_PID" ] && kill "$SERVER_PID" 2>/dev/null
  [ -n "$SERVER_LOG" ] && rm -f "$SERVER_LOG"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

echo "== building"
mvn -q package || { echo "build failed" >&2; exit 1; }

if [ "${1:-}" = "--local" ]; then
  ALGO=${2:-ray}; DELAY=${3:-0}; PORT=7777
  SERVER_LOG=$(mktemp "${TMPDIR:-/tmp}/aoi-server.XXXXXX") || exit 1
  java -cp target/classes server.ServerMain 300 150 "$PORT" 42 "--algo=$ALGO" --bind 0.0.0.0 >"$SERVER_LOG" 2>&1 &
  SERVER_PID=$!
  sleep 2
  if ! kill -0 "$SERVER_PID" 2>/dev/null; then
    echo "server failed to start:" >&2
    cat "$SERVER_LOG" >&2
    exit 1
  fi
  HOST=$(hostname -I 2>/dev/null | awk '{print $1}')
  [ -n "$HOST" ] || HOST=127.0.0.1
else
  HOST=${1:?usage: run-latency-view.sh <host> [port] [simDelayMs]   or   run-latency-view.sh --local [algo] [simDelayMs]}
  PORT=${2:-7777}; DELAY=${3:-0}
fi

echo "== opening the latency view on $HOST:$PORT (close the window to stop)"
mvn -q javafx:run -Djavafx.args="$HOST $PORT $DELAY"
