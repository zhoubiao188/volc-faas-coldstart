#!/usr/bin/env bash
set -uo pipefail
cd "$(dirname "$0")/.."
if [ -f logs/server.pid ]; then
  kill "$(cat logs/server.pid)" 2>/dev/null && echo "stopped $(cat logs/server.pid)"
  rm -f logs/server.pid
else
  pkill -f com.example.volcfaas.AppServer && echo "killed by name" || echo "not running"
fi
