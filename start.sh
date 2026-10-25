#!/usr/bin/env bash
# =============================================================================
# Spring Boot 服务 —— 启动脚本（只管理 Java 进程，边车请用 python-engine/run.sh）
#
#   ./start.sh              前台启动，Ctrl+C 退出
#   ./start.sh start        后台启动：app.log / error.log，PID logs/service.pid
#   ./start.sh stop         停止（SIGTERM，等待优雅关闭）
#   ./start.sh restart      重启后台进程
#   ./start.sh status       进程状态 + /api/v1/ocr/health
#   ./start.sh logs         跟踪 app.log
#   ./start.sh logs error   跟踪 error.log
#
# 先打包：./build.sh
#
# 日志（都在 logs/ 下）：
#   app.log    完整输出（stdout，含 INFO/WARN/ERROR 全部）
#   error.log  ERROR 级别单独一份（logback-spring.xml 配置），另含 JVM 崩溃的 stderr
#
# 环境变量（不设置则用默认值）：
#   JAR=target/xxx.jar     指定 jar；默认取 target/ 下最新的 jar
#   JAVA_OPTS              默认 -Xms512m -Xmx2g -Duser.timezone=Asia/Shanghai
#   SERVER_PORT=8089       监听端口（application.yml 里读的就是这个变量）
#   OCR_ENGINE_HTTP_BASEURL=http://127.0.0.1:8100   边车地址
#   PROFILE=local          激活的 Spring profile；默认 local 会加载 application-local.yml
#                          （含本地密钥，已被 gitignore）。生产请用 PROFILE=prod 等正式 profile
# 其余参数（如 --spring.profiles.active=prod）原样传给 Spring Boot，会覆盖 PROFILE。
# =============================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

LOG_DIR="$ROOT/logs"
APP_LOG="$LOG_DIR/app.log"
ERR_LOG="$LOG_DIR/error.log"
PID_FILE="$LOG_DIR/service.pid"

: "${JAVA_OPTS:=-Xms512m -Xmx2g -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8}"
: "${SERVER_PORT:=8089}"
: "${OCR_ENGINE_HTTP_BASEURL:=http://127.0.0.1:8100}"
# LOG_PATH 给 logback 用：error.log 与 shell 重定向落到同一个 logs/ 目录
: "${LOG_PATH:=$LOG_DIR}"
export SERVER_PORT OCR_ENGINE_HTTP_BASEURL LOG_PATH
# 本地密钥隔离在 application-local.yml（已被 gitignore）。默认激活 local profile 自动加载；
# 生产部署用 PROFILE=prod（或你的正式 profile），不要依赖本地文件。命令行 --spring.profiles.active
# 优先级高于此环境变量，可临时覆盖。
: "${PROFILE:=local}"
export SPRING_PROFILES_ACTIVE="$PROFILE"

if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  JAVA_BIN="$JAVA_HOME/bin/java"
else
  JAVA_BIN="java"
fi

usage() {
  awk 'NR<=2 {next} /^# =+$/ {exit} {sub(/^# ?/, ""); print}' "${BASH_SOURCE[0]}"
}

die()  { printf '\033[31m[错误]\033[0m %s\n' "$*" >&2; exit 1; }
info() { printf '\033[32m[service]\033[0m %s\n' "$*"; }

resolve_jar() {
  if [ -n "${JAR:-}" ]; then
    [ -f "$JAR" ] || die "JAR 不存在：$JAR（先执行 ./build.sh）"
    echo "$JAR"
    return 0
  fi
  local found
  found="$(ls -1t "$ROOT"/target/*.jar 2>/dev/null \
    | grep -v -e '-sources\.jar$' -e '-javadoc\.jar$' | head -1 || true)"
  [ -n "$found" ] || die "target/ 下没有 jar，先执行 ./build.sh"
  echo "$found"
}

check_java() {
  command -v "$JAVA_BIN" >/dev/null 2>&1 || die "未找到 java，请安装 JDK 17+ 或设置 JAVA_HOME"
  local major
  major="$("$JAVA_BIN" -version 2>&1 | awk -F'"' '/version/ {split($2, a, "."); print a[1]; exit}')"
  if [ -n "$major" ] && [ "$major" -lt 17 ] 2>/dev/null; then
    die "当前 Java 版本为 $major，Spring Boot 3.2 需要 17+"
  fi
}

# JAVA_OPTS 按空格拆成数组，避免不经引号展开的意外分词
start_fg() {
  local jar
  jar="$(resolve_jar)"
  check_java
  info "jar     $jar"
  info "opts    $JAVA_OPTS"
  info "port    $SERVER_PORT    engine $OCR_ENGINE_HTTP_BASEURL"
  info "profile $PROFILE"
  local -a opts=()
  read -r -a opts <<<"$JAVA_OPTS"
  # exec 让 Ctrl+C 直达 JVM，不留外层 bash 进程
  exec "$JAVA_BIN" ${opts[@]+"${opts[@]}"} -jar "$jar" "$@"
}

health_json() {
  if command -v curl >/dev/null 2>&1; then
    curl -fsS --max-time 3 "http://127.0.0.1:$SERVER_PORT/api/v1/ocr/health"
  else
    return 1
  fi
}

is_running() {
  [ -f "$PID_FILE" ] || return 1
  local pid
  pid="$(cat "$PID_FILE" 2>/dev/null || true)"
  [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null
}

start_fg() {
  local jar
  jar="$(resolve_jar)"
  check_java
  info "jar     $jar"
  info "opts    $JAVA_OPTS"
  info "port    $SERVER_PORT    engine $OCR_ENGINE_HTTP_BASEURL"
  info "profile $PROFILE"
  local -a opts=()
  read -r -a opts <<<"$JAVA_OPTS"
  # exec 让 Ctrl+C 直达 JVM，不留外层 bash 进程
  exec "$JAVA_BIN" ${opts[@]+"${opts[@]}"} -jar "$jar" "$@"
}

start_daemon() {
  local jar
  jar="$(resolve_jar)"
  check_java
  mkdir -p "$LOG_DIR"
  if is_running; then
    info "已在运行 pid=$(cat "$PID_FILE")，如需重启请用 ./start.sh restart"
    return 0
  fi
  rm -f "$PID_FILE"
  info "jar     $jar"
  info "port    $SERVER_PORT    engine $OCR_ENGINE_HTTP_BASEURL"
  info "profile $PROFILE"
  local -a opts=()
  read -r -a opts <<<"$JAVA_OPTS"
  nohup "$JAVA_BIN" ${opts[@]+"${opts[@]}"} -jar "$jar" "$@" >>"$APP_LOG" 2>>"$ERR_LOG" &
  echo $! >"$PID_FILE"
  info "已后台启动 pid=$(cat "$PID_FILE")"
  info "日志 $APP_LOG（全量）、$ERR_LOG（ERROR）"
  info "Spring Boot 启动约 5~15 秒，用 ./start.sh status 查看"
}

stop_daemon() {
  if ! is_running; then
    rm -f "$PID_FILE"
    info "未在运行"
    return 0
  fi
  local pid
  pid="$(cat "$PID_FILE")"
  info "停止 pid=$pid（优雅关闭，最多等 30s）..."
  kill "$pid" 2>/dev/null || true
  local i
  for i in {1..60}; do
    kill -0 "$pid" 2>/dev/null || break
    sleep 0.5
  done
  if kill -0 "$pid" 2>/dev/null; then
    printf '\033[33m[警告]\033[0m 未在 30s 内退出，强制结束\n' >&2
    kill -9 "$pid" 2>/dev/null || true
  fi
  rm -f "$PID_FILE"
  info "已停止"
}

show_status() {
  if is_running; then
    echo "[运行中] pid=$(cat "$PID_FILE")  0.0.0.0:$SERVER_PORT"
  else
    echo "[未运行] 0.0.0.0:$SERVER_PORT"
  fi
  echo -n "[health ] "
  if ! health_json 2>/dev/null; then
    echo "无响应（未启动 / 未装 curl / 启动中）"
  fi
  echo
  echo -n "[engine ] "
  if command -v curl >/dev/null 2>&1; then
    curl -fsS --max-time 2 "$OCR_ENGINE_HTTP_BASEURL/health" 2>/dev/null || echo "边车无响应 $OCR_ENGINE_HTTP_BASEURL"
  else
    echo "跳过（未装 curl）"
  fi
  echo
  echo "[logs   ] app=$APP_LOG  error=$ERR_LOG"
}

main() {
  local cmd=""
  case "${1:-}" in
    start|stop|restart|status|logs) cmd="$1"; shift ;;
    -h|--help|help) usage; exit 0 ;;
  esac

  if [ "$cmd" = "logs" ]; then
    # logs        -> app.log    logs error -> error.log
    local target="$APP_LOG"
    case "${1:-}" in
      ""|app|all)  target="$APP_LOG" ;;
      error|err)   target="$ERR_LOG" ;;
      *)           target="$1" ;;
    esac
    [ -f "$target" ] || die "日志文件不存在：$target（先执行 ./start.sh start）"
    exec tail -n 100 -f "$target"
  fi

  case "$cmd" in
    "")       start_fg "$@" ;;
    start)    start_daemon "$@" ;;
    stop)     stop_daemon ;;
    restart)  stop_daemon; start_daemon "$@" ;;
    status)   show_status ;;
  esac
}

main "$@"
