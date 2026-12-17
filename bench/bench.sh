#!/usr/bin/env bash
# 一键编译 + 跑全部实验（S0~S9）+ curl 实测（S10），输出写入 logs/bench-<时间>.txt
set -uo pipefail
cd "$(dirname "$0")/.."
export JAVA_HOME=${JAVA_HOME:-$(/usr/libexec/java_home -v 19)}
JAVA="$JAVA_HOME/bin/java"
JAVAC="$JAVA_HOME/bin/javac"
OUT=out
mkdir -p "$OUT" logs
rm -f "$OUT"/com/example/volcfaas/*.class 2>/dev/null

echo ">>> compile"
"$JAVAC" -encoding UTF-8 -d "$OUT" $(find src -name '*.java') || exit 1

TS=$(date +%Y%m%d-%H%M%S)
LOG="logs/bench-$TS.txt"
{
  echo ">>> bench $(date '+%F %T') | $(uname -m) | $("$JAVA" -version 2>&1 | head -1)"
  "$JAVA" -Xmx1g -cp "$OUT" com.example.volcfaas.Bench all

  echo
  echo "=== [S10] HTTP 接口实测（curl · 预置 4 实例 + 并发 10 + 预热）==="
  ./scripts/start.sh
  for i in 1 2 3; do
    curl -s -D /tmp/faas-h.txt "http://127.0.0.1:18560/notify?order=$i"
    echo
    grep -iE '^(X-Faas-)' /tmp/faas-h.txt | sed 's/^/    /'
  done
  echo "-- /stats"
  curl -s "http://127.0.0.1:18560/stats"; echo
  ./scripts/stop.sh
} 2>&1 | tee "$LOG"
echo ">>> log saved to $LOG"
