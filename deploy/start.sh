#!/usr/bin/env bash
# 传统部署：手动拉起两个进程（开发 / 临时 / 无 systemd 环境）
# 用法: bash deploy/start.sh
#   后台启动边车(8100) 与 Java(8089)，日志落 ./logs
# 停止: kill $(pgrep -f 'uvicorn app:app') $(pgrep -f 'ocr-project.jar')
set -u

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ENGINE_DIR="$ROOT/python-engine"
JAR="$ROOT/target/ocr-project-0.0.1-SNAPSHOT.jar"
LOG_DIR="$ROOT/logs"
mkdir -p "$LOG_DIR"

if [ ! -f "$JAR" ]; then
  echo "[错误] 未找到 $JAR，请先执行: mvn clean package -DskipTests"
  exit 1
fi

echo "[1/2] 启动边车 127.0.0.1:8100 ..."
( cd "$ENGINE_DIR" && nohup .venv/bin/uvicorn app:app --host 127.0.0.1 --port 8100 \
    > "$LOG_DIR/engine.log" 2>&1 & )
echo "      (日志 $LOG_DIR/engine.log)"

echo "[2/2] 启动 Java 服务 8089 ..."
# 这里只起了一个边车进程，所以 base-url 固定成单地址：
# application.yml 默认带 8100~8103，多出来的地址连不上会白连并刷 WARN。
( cd "$ROOT" && OCR_ENGINE_HTTP_BASEURL="http://127.0.0.1:8100" OCR_MAX_INFLIGHT=1 \
    nohup java -Xms512m -Xmx2g -Duser.timezone=Asia/Shanghai -jar "$JAR" \
    > "$LOG_DIR/service.log" 2>&1 & )
echo "      (日志 $LOG_DIR/service.log)"

echo
echo "健康检查: curl http://localhost:8089/api/v1/ocr/health"
echo "停止:     kill \$(pgrep -f 'uvicorn app:app') \$(pgrep -f 'ocr-project.jar')"
