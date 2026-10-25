#!/usr/bin/env bash
# 传统部署：手动拉起 Java 服务（开发 / 临时 / 无 systemd 环境）
# 用法: bash deploy/start.sh
#   边车委托给 python-engine/run.sh（多进程 8100~8103），Java 8089，日志落 ./logs
#   只停 Java: pkill -f 'ocr-project.jar'
#   停边车:    python-engine/run.sh stop
set -u

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ENGINE_DIR="$ROOT/python-engine"
JAR="$ROOT/target/ocr-project-0.0.1-SNAPSHOT.jar"
LOG_DIR="$ROOT/logs"
mkdir -p "$LOG_DIR"

# 可选：指定 Spring profile（如 PROFILE=prod）。默认不指定，避免误用本地 application-local.yml。
PROFILE="${PROFILE:-}"
if [ -n "$PROFILE" ]; then
  export SPRING_PROFILES_ACTIVE="$PROFILE"
fi

if [ ! -f "$JAR" ]; then
  echo "[错误] 未找到 $JAR，请先执行: mvn clean package -DskipTests"
  exit 1
fi

echo "[1/2] 启动边车（交给 python-engine/run.sh，默认 8100~8103）..."
bash "$ENGINE_DIR/run.sh" start

echo "[2/2] 启动 Java 服务 8089 ..."
# 边车地址与在途上限都不用在这里设：application.yml 的默认值就是 8100~8103 + max-inflight=4，
# 与 run.sh 拉起的进程数一致。要改就改 yml 或环境变量，别在这个脚本里另留一份。
( cd "$ROOT" && nohup java -Xms512m -Xmx2g -Duser.timezone=Asia/Shanghai -jar "$JAR" \
    > "$LOG_DIR/service.log" 2>&1 & )
echo "      (日志 $LOG_DIR/service.log)"

echo
echo "健康检查: curl http://localhost:8089/api/v1/ocr/health   （看 engineEndpoints 是否为 4 个）"
echo "停止:     pkill -f 'ocr-project.jar' && python-engine/run.sh stop"
