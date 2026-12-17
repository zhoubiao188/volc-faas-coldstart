#!/usr/bin/env bash
# 启动本地函数服务（默认 18560 端口）
# 可调：PORT MEM PROVISIONED CONC MAX PREWARM SAFE
# 例：PROVISIONED=0 MAX=20 CONC=1 ./scripts/start.sh   # 按量实例，无预置
set -uo pipefail
cd "$(dirname "$0")/.."
export JAVA_HOME=${JAVA_HOME:-$(/usr/libexec/java_home -v 19)}
PORT=${PORT:-18560}
MEM=${MEM:-512}
PROVISIONED=${PROVISIONED:-4}
CONC=${CONC:-10}
MAX=${MAX:-$PROVISIONED}
PREWARM=${PREWARM:-true}
SAFE=${SAFE:-true}
mkdir -p logs out
if [ -f logs/server.pid ] && kill -0 "$(cat logs/server.pid)" 2>/dev/null; then
  echo "already running pid=$(cat logs/server.pid)"; exit 0
fi
nohup "$JAVA_HOME/bin/java" -Xmx512m -cp out \
  -Dport="$PORT" -Dmem="$MEM" -Dprovisioned="$PROVISIONED" -Dconc="$CONC" -Dmax="$MAX" \
  -Dprewarm="$PREWARM" -Dsafe="$SAFE" \
  com.example.volcfaas.AppServer > logs/server.log 2>&1 &
echo $! > logs/server.pid
for i in $(seq 1 120); do
  if curl -s -o /dev/null "http://127.0.0.1:$PORT/stats"; then
    echo "started pid=$(cat logs/server.pid) port=$PORT mem=$MEM provisioned=$PROVISIONED conc=$CONC max=$MAX"
    exit 0
  fi
  sleep 0.25
done
echo "启动失败，见 logs/server.log"
cat logs/server.log
exit 1
