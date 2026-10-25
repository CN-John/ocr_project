#!/usr/bin/env bash
# =============================================================================
# PaddleOCR 边车 —— Linux / macOS 启动脚本（Windows 用 run.bat）
#
#   ./run.sh              前台启动，Ctrl+C 退出
#   ./run.sh --reload     前台启动并热重载（开发用，改 app.py 自动生效）
#   ./run.sh start        后台启动：日志 logs/engine.log，PID logs/engine.pid
#   ./run.sh stop         停止后台进程
#   ./run.sh restart      重启后台进程
#   ./run.sh status       查看进程状态与 /health
#   ./run.sh logs         跟踪日志（tail -f，Ctrl+C 只是退出跟踪）
#
# 首次使用先装环境：./install.sh
#
# 环境变量（不设置则用下列默认值，导出后即生效）：
#   OCR_ENGINE_HOST=127.0.0.1  监听地址；跨机部署改 0.0.0.0 或内网 IP
#   OCR_ENGINE_PORT=8100       监听端口
#   OCR_WORKERS=<自动>         进程数，不设置时按 CPU 核数自动取 nproc/8（限 1~4）。
#                              >1 时每个进程各加载一份模型，内存按倍数增长（约 1.5~2GB/进程）。
#                              单进程内的 Paddle predictor 不是线程安全的，所以扩吞吐靠进程，不靠线程。
#   OMP_NUM_THREADS=<自动>     每个进程的推理线程数，默认 nproc / OCR_WORKERS，
#                              保证 进程数 × 线程数 ≈ 核数，避免多进程各自开满核造成超订。
#   OCR_INFER_CONCURRENCY=1    单进程内同时推理的请求数；只有确认模型线程安全时才调大
#   OCR_INFER_TIMEOUT=60       进程内排队等推理槽位的最长秒数，超时返回 503（快速失败）
#   OCR_STARTUP_TIMEOUT=300    start/restart 等待所有进程加载完模型的最长秒数
#   OCR_ENABLE_MKLDNN=0        oneDNN 加速，默认关（Paddle 3.x 的 PIR + oneDNN 在部分
#                              CPU 上直接 500；确认本机没问题再设 1）
# 其余 OCR_* 开关见 app.py 文件头注释。
# =============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

LOG_DIR="$SCRIPT_DIR/logs"
LOG_FILE="$LOG_DIR/engine.log"
PID_FILE="$LOG_DIR/engine.pid"

_nproc() {
  nproc 2>/dev/null || sysctl -n hw.ncpu 2>/dev/null || echo 4
}

: "${OCR_ENGINE_HOST:=127.0.0.1}"
: "${OCR_ENGINE_PORT:=8100}"
: "${OCR_LANG:=ch}"

# 进程数：nproc/8，限制在 1~4。每个进程一份模型（约 1.5~2GB），按内存余量可手工覆盖。
if [ -z "${OCR_WORKERS:-}" ]; then
  _cpus="$(_nproc)"
  OCR_WORKERS=$(( _cpus / 8 ))
  if [ "$OCR_WORKERS" -lt 1 ]; then OCR_WORKERS=1; fi
  if [ "$OCR_WORKERS" -gt 4 ]; then OCR_WORKERS=4; fi
fi

# 推理线程：进程数 × 线程数 ≈ 核数，否则 4 个进程各自按 32 线程抢 CPU，只会互相拖慢。
if [ -z "${OMP_NUM_THREADS:-}" ]; then
  OMP_NUM_THREADS=$(( $(_nproc) / OCR_WORKERS ))
  if [ "$OMP_NUM_THREADS" -lt 1 ]; then OMP_NUM_THREADS=1; fi
fi

: "${OCR_INFER_CONCURRENCY:=1}"
: "${OCR_INFER_TIMEOUT:=60}"
: "${OCR_STARTUP_TIMEOUT:=300}"
: "${OCR_ENABLE_MKLDNN:=0}"
: "${OCR_ENABLE_TABLE:=0}"
: "${OCR_ENABLE_SEAL:=0}"
: "${OCR_SEAL_LIGHT:=0}"
: "${OCR_NO_SEAL_WARMUP:=0}"
: "${OCR_SEAL_STRATEGY:=color}"
: "${OCR_SEAL_MODEL_DET:=PP-OCRv4_server_seal_det}"
: "${OCR_DET_LIMIT:=960}"
export OCR_LANG OCR_ENABLE_MKLDNN OCR_ENABLE_TABLE OCR_ENABLE_SEAL \
       OCR_SEAL_LIGHT OCR_NO_SEAL_WARMUP OCR_SEAL_STRATEGY \
       OCR_SEAL_MODEL_DET OCR_DET_LIMIT OCR_INFER_CONCURRENCY OCR_INFER_TIMEOUT \
       OMP_NUM_THREADS

PY=""

usage() {
  awk 'NR<=2 {next} /^# =+$/ {exit} {sub(/^# ?/, ""); print}' "${BASH_SOURCE[0]}"
}

pick_python() {
  if [ -x "$SCRIPT_DIR/.venv/bin/python" ]; then
    PY="$SCRIPT_DIR/.venv/bin/python"
  elif [ -x "$SCRIPT_DIR/.venv/Scripts/python.exe" ]; then
    # 在 Git Bash / MSYS 下复用 Windows 的 .venv（正式部署仍建议用 Linux）
    PY="$SCRIPT_DIR/.venv/Scripts/python.exe"
  elif command -v python3 >/dev/null 2>&1; then
    PY="$(command -v python3)"
    echo "[警告] 未找到 .venv，改用系统 Python（$(command -v python3)）。" >&2
    echo "        依赖可能不全，推荐先执行 ./install.sh" >&2
  else
    echo "[错误] 未找到 Python 解释器，请先执行 ./install.sh" >&2
    exit 1
  fi
}

# 监听 0.0.0.0 / :: 时本机探测走回环地址
probe_host() {
  case "$OCR_ENGINE_HOST" in
    0.0.0.0|::|"[::]") echo "127.0.0.1" ;;
    *) echo "$OCR_ENGINE_HOST" ;;
  esac
}

health_json() {
  local h
  h="$(probe_host)"
  if command -v curl >/dev/null 2>&1; then
    curl -fsS --max-time 3 "http://$h:$OCR_ENGINE_PORT/health"
  else
    "$PY" -c 'import sys,urllib.request
print(urllib.request.urlopen("http://%s:%s/health" % (sys.argv[1], sys.argv[2]), timeout=3).read().decode())' \
      "$h" "$OCR_ENGINE_PORT"
  fi
}

uvicorn_args() {
  # --workers 只在实际多进程时传入，避免与 --reload 冲突
  UVICORN_ARGS=(app:app --host "$OCR_ENGINE_HOST" --port "$OCR_ENGINE_PORT")
  if [ "$OCR_WORKERS" -gt 1 ]; then
    UVICORN_ARGS+=(--workers "$OCR_WORKERS")
  fi
}

banner() {
  echo "[ocr-engine] http://$OCR_ENGINE_HOST:$OCR_ENGINE_PORT" \
       "lang=$OCR_LANG mkldnn=$OCR_ENABLE_MKLDNN table=$OCR_ENABLE_TABLE" \
       "seal=$OCR_ENABLE_SEAL($OCR_SEAL_STRATEGY) light=$OCR_SEAL_LIGHT" \
       "nowarmup=$OCR_NO_SEAL_WARMUP det_limit=$OCR_DET_LIMIT workers=$OCR_WORKERS" \
       "omp=$OMP_NUM_THREADS infer=$OCR_INFER_CONCURRENCY wait=${OCR_INFER_TIMEOUT}s"
}

start_fg() {
  uvicorn_args
  banner
  exec "$PY" -m uvicorn "${UVICORN_ARGS[@]}" "$@"
}

is_running() {
  [ -f "$PID_FILE" ] || return 1
  local pid
  pid="$(cat "$PID_FILE" 2>/dev/null || true)"
  [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null
}

# 等待所有 worker 都完成模型加载。
#
# 为什么必须有这一步：`--workers N` 时每个进程各自加载一份模型（数十秒），而 uvicorn
# 的父进程在子进程就绪前就已经开始接受连接了。此时压测/上线会打到还在加载模型的进程上，
# 表现是「有些请求 6s、有些 30s 甚至超时 500」，看起来像并发改造把性能改坏了，
# 实际只是量到了冷启动。所以 start/restart 必须阻塞到 N 个进程都 ready 才算启动完成。
wait_ready() {
  local h rc=0
  h="$(probe_host)"
  echo "[ocr-engine] 等待模型加载就绪（$OCR_WORKERS 个进程，最多 ${OCR_STARTUP_TIMEOUT}s）..."
  "$PY" - "$h" "$OCR_ENGINE_PORT" "$OCR_WORKERS" "$OCR_STARTUP_TIMEOUT" <<'PY' || rc=$?
import json
import sys
import time
import urllib.request

host, port, want, timeout = sys.argv[1], sys.argv[2], int(sys.argv[3]), float(sys.argv[4])
url = f"http://{host}:{port}/health"
deadline = time.time() + timeout
seen = {}
last_note = 0.0

while time.time() < deadline:
    try:
        with urllib.request.urlopen(url, timeout=3) as resp:
            data = json.load(resp)
        pid = data.get("pid")
        if data.get("ready") and pid is not None:
            seen[pid] = data
            if len(seen) >= want:
                break
    except Exception:
        pass
    now = time.time()
    if now - last_note >= 10:
        print(f"    加载中... 已就绪 {len(seen)}/{want} 个进程，剩余 {int(deadline - now)}s")
        last_note = now
    time.sleep(1)

if len(seen) >= want:
    snap = next(iter(seen.values()))
    print(f"[ocr-engine] 已就绪：{len(seen)}/{want} 个进程，"
          f"mkldnn={snap.get('mkldnn')} infer={snap.get('inferConcurrency')} "
          f"langs={snap.get('loadedLanguages')}")
    sys.exit(0)

print(f"[ocr-engine] 警告：{timeout:.0f}s 内只等到 {len(seen)}/{want} 个进程就绪。"
      f"服务可能仍在加载模型，现在压测会得到偏慢且无规律的结果。", file=sys.stderr)
sys.exit(3)
PY

  if [ "$rc" -ne 0 ]; then
    # 就绪进程数少于 worker 数只有两种可能：还在加载，或者进程已经死了。
    # 数一下存活的子进程就能区分——死掉的那种等再久也不会变好，必须看日志。
    local kids=""
    if command -v pgrep >/dev/null 2>&1 && [ -f "$PID_FILE" ]; then
      kids="$(pgrep -P "$(cat "$PID_FILE")" 2>/dev/null | wc -l | tr -d ' ')"
    fi
    echo "[ocr-engine] 诊断：" >&2
    if [ -n "$kids" ]; then
      if [ "$kids" -lt "$OCR_WORKERS" ]; then
        echo "    存活子进程只有 $kids 个（应有 $OCR_WORKERS 个）——有 worker 启动时退出了，" \
             "等下去也不会好，先看下面的报错" >&2
      else
        echo "    $kids 个子进程都还在，只是没就绪——多半卡在模型加载/下载" >&2
      fi
    fi
    echo "    日志里的错误行（$LOG_FILE）：" >&2
    grep -iE "error|traceback|exception|died|failed|killed" "$LOG_FILE" 2>/dev/null \
      | tail -n 15 | sed 's/^/    /' >&2 || true
  fi
  return "$rc"
}

start_daemon() {
  mkdir -p "$LOG_DIR"
  if is_running; then
    echo "[ocr-engine] 已在运行 pid=$(cat "$PID_FILE")，如需重启请用 ./run.sh restart"
    return 0
  fi
  rm -f "$PID_FILE"
  uvicorn_args
  banner
  nohup "$PY" -m uvicorn "${UVICORN_ARGS[@]}" "$@" >>"$LOG_FILE" 2>&1 &
  echo $! >"$PID_FILE"
  echo "[ocr-engine] 已后台启动 pid=$(cat "$PID_FILE")，日志 $LOG_FILE"
  wait_ready || true
}

stop_daemon() {
  if ! is_running; then
    rm -f "$PID_FILE"
    echo "[ocr-engine] 未在运行"
    return 0
  fi
  local pid
  pid="$(cat "$PID_FILE")"
  echo "[ocr-engine] 停止 pid=$pid ..."
  kill "$pid" 2>/dev/null || true
  local i
  for i in {1..20}; do
    kill -0 "$pid" 2>/dev/null || break
    sleep 0.5
  done
  if kill -0 "$pid" 2>/dev/null; then
    echo "[ocr-engine] 未在 10s 内退出，强制结束"
    kill -9 "$pid" 2>/dev/null || true
  fi
  rm -f "$PID_FILE"
  echo "[ocr-engine] 已停止"
}

show_status() {
  if is_running; then
    echo "[运行中] pid=$(cat "$PID_FILE")  $OCR_ENGINE_HOST:$OCR_ENGINE_PORT"
  else
    echo "[未运行] $OCR_ENGINE_HOST:$OCR_ENGINE_PORT"
  fi
  echo -n "[health ] "
  if ! health_json 2>/dev/null; then
    echo "无响应"
  fi
  echo
}

main() {
  local cmd=""
  case "${1:-}" in
    start|stop|restart|status|logs) cmd="$1"; shift ;;
    -h|--help|help) usage; exit 0 ;;
  esac

  if [ "$cmd" = "logs" ]; then
    [ -f "$LOG_FILE" ] || { echo "[ocr-engine] 还没有日志，先执行 ./run.sh start" >&2; exit 1; }
    exec tail -n 100 -f "$LOG_FILE"
  fi

  pick_python

  case "$cmd" in
    "")       start_fg "$@" ;;
    start)    start_daemon "$@" ;;
    stop)     stop_daemon ;;
    restart)  stop_daemon; start_daemon "$@" ;;
    status)   show_status ;;
  esac
}

main "$@"
