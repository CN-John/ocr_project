#!/usr/bin/env bash
# =============================================================================
# PaddleOCR 边车 —— Linux / macOS 启动脚本（Windows 用 run.bat）
#
#   ./run.sh              前台启动单进程（开发用，Ctrl+C 退出）
#   ./run.sh --reload     前台启动并热重载（开发用，改 app.py 自动生效）
#   ./run.sh start        后台启动 OCR_WORKERS 个独立进程：8100、8101、…
#   ./run.sh stop         停止全部进程（含 pid 文件丢失的残留）
#   ./run.sh restart      重启全部进程
#   ./run.sh status       逐个查看进程状态与 /health
#   ./run.sh logs         跟踪全部进程日志
#
# 首次使用先装环境：./install.sh
#
# 多进程为什么是「多个端口」而不是 `uvicorn --workers N`：
#   1) --workers 把 N 个子进程的输出混进同一个流，一旦某个进程起不来，
#      既看不出是哪个、也看不到它的报错（实机卡在 3/4，查了两轮都没定位）；
#   2) 它同时拉起 N 个进程一起加载模型，最容易在 paddlex 缓存/磁盘上互相拖住；
#   3) 一个 worker 挂掉后 uvicorn 不会补起，静默降容（3/4 跑一整天才发现）。
#   改成「一进程一端口一日志」、串行启动逐个等就绪：谁慢、谁死、为什么死一目了然。
#   代价是 Java 侧要配多个地址（ocr.engine.http.base-url 支持逗号分隔）。
#
# 环境变量（不设置则用下列默认值，导出后即生效）：
#   OCR_ENGINE_HOST=127.0.0.1  监听地址；跨机部署改 0.0.0.0 或内网 IP
#   OCR_ENGINE_PORT=8100       起始端口；第 i 个进程用 8100+i
#   OCR_WORKERS=<自动>         进程数，不设置时按 CPU 核数自动取 nproc/2（限 1~16）。
#                              每个进程各加载一份模型，内存按倍数增长（约 1.5~2GB/进程）。
#                              单进程内的 Paddle predictor 不是线程安全的，扩吞吐只能靠进程。
#                              32 核取 16：实测 16×2 峰值 0.319 张/s，8×4 只有 0.242
#                              （见下方 OCR_CPU_THREADS 注释里的完整扫描）。
#   OCR_CPU_THREADS=<自动>     每个进程**真正的推理线程数**（唯一有效的并行开关），
#                              默认 min(10, nproc / OCR_WORKERS)，下限 1。
#                              实测单请求超过 10 线程不再加速；线程越少越省算力
#                              （thr2 22.1s=44 线程·秒，thr4 16.7s=67），吞吐看的是
#                              槽位 ÷ 每张线程·秒，所以 16×2 比 8×4 更快。
#   OMP_NUM_THREADS=<自动>     只影响 OpenCV/Pillow 等非 Paddle 算子。**对推理无效**：
#                              paddlex 会用 set_cpu_math_library_num_threads 覆盖它，
#                              所以以前只调 OMP 是白调（OMP=1 与 OMP=8 同样 13.7s）。
#   OCR_REC_BATCH=1            单次送进 rec 模型的行数。默认 1：批处理会按最长行 padding，
#                              45 行的图上批 8 要 26.1s、批 1 只要 13.7s。
#   OCR_REC_MODEL=<空>         rec 模型名，空=自动（medium）。small/tiny 更快但中文小字精度下降。
#   OCR_INFER_CONCURRENCY=1    单进程内同时推理的请求数；只有确认模型线程安全时才调大
#   OCR_INFER_TIMEOUT=60       进程内排队等推理槽位的最长秒数，超时返回 503（快速失败）
#   OCR_STARTUP_TIMEOUT=300    单个进程加载完模型的最长秒数（首次下载模型时调大）
#   OCR_ENABLE_MKLDNN=0        oneDNN 加速，默认关（Paddle 3.x 的 PIR + oneDNN 在部分
#                              CPU 上直接 500；确认本机没问题再设 1）
# 其余 OCR_* 开关见 app.py 文件头注释。
# =============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

LOG_DIR="$SCRIPT_DIR/logs"

_nproc() {
  nproc 2>/dev/null || sysctl -n hw.ncpu 2>/dev/null || echo 4
}

: "${OCR_ENGINE_HOST:=127.0.0.1}"
: "${OCR_ENGINE_PORT:=8100}"
: "${OCR_LANG:=ch}"

# 进程数：nproc/2，限制在 1~16。每个进程一份模型（约 1.5~2GB），按内存余量可手工覆盖。
#
# 为什么默认是「多进程×少线程」而不是「少进程×多线程」：吞吐看的是「线程预算 ÷ 每张耗掉的
# 线程·秒」，而线程越多每张越费算力 —— 32 核机器上实测（45 行营业执照，同一张图）：
#   8 进程 × 4 线程 = 0.242 张/s      16 进程 × 2 线程 = 0.319 张/s（≈27,500 张/天）
# 16×2 的单张延迟确实更长（约 22s vs 17s），但槽位多一倍，总吞吐高 32%。
# 0.319 已经是本机上限：32 线程全占满、再往上加进程只会互相抢核（实测 16 进程已达 100% CPU）。
if [ -z "${OCR_WORKERS:-}" ]; then
  _cpus="$(_nproc)"
  OCR_WORKERS=$(( _cpus / 2 ))
  if [ "$OCR_WORKERS" -lt 1 ]; then OCR_WORKERS=1; fi
  if [ "$OCR_WORKERS" -gt 16 ]; then OCR_WORKERS=16; fi
fi
case "$OCR_WORKERS" in
  ''|*[!0-9]*) echo "[错误] OCR_WORKERS 必须是正整数，当前值: $OCR_WORKERS" >&2; exit 1 ;;
esac
if [ "$OCR_WORKERS" -lt 1 ]; then OCR_WORKERS=1; fi

# OMP 线程数只影响非 Paddle 的算子（OpenCV / Pillow 解码等）；推理本身的线程数由
# OCR_CPU_THREADS 决定，paddlex 会用 set_cpu_math_library_num_threads 覆盖 OMP 的设置。
# 曾经只设 OMP 不设 OCR_CPU_THREADS，结果 OMP=1 和 OMP=8 测出来一模一样，白折腾。
if [ -z "${OMP_NUM_THREADS:-}" ]; then
  OMP_NUM_THREADS=$(( $(_nproc) / OCR_WORKERS ))
  if [ "$OMP_NUM_THREADS" -lt 1 ]; then OMP_NUM_THREADS=1; fi
fi
# 真正的推理线程数：保证 进程数 × 线程数 ≈ 核数。上限 10 是因为实测单请求超过 10 个线程
# 不再加速（thr10 与 thr20 都是 13.65s）。
#
# 下限为什么是 1 而不是 4：实测（45 行营业执照，Xeon Gold 5115 / 32 核）
#   thr1 32.5s=32 线程·秒   thr2 22.1s=44   thr3 19.1s=57   thr4 16.7s=67
# 线程越多，单张延迟越低，但每张耗掉的算力越多（线程翻倍只快 18%，算力却翻倍）。
# 所以「慢但省」的低线程配置在总吞吐上更划算：同样的 32 个线程预算，
# 4 进程×8 线程只有 4 个槽位，16 进程×2 线程有 16 个槽位。
# 想提吞吐就传 OCR_WORKERS=16（此时自动算出 2），代价是单张延迟从 16.7s 涨到 22s。
if [ -z "${OCR_CPU_THREADS:-}" ]; then
  OCR_CPU_THREADS=$(( $(_nproc) / OCR_WORKERS ))
  if [ "$OCR_CPU_THREADS" -lt 1 ]; then OCR_CPU_THREADS=1; fi
  if [ "$OCR_CPU_THREADS" -gt 10 ]; then OCR_CPU_THREADS=10; fi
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
: "${OCR_REC_BATCH:=1}"
: "${OCR_REC_MODEL:=}"
export OCR_LANG OCR_ENABLE_MKLDNN OCR_ENABLE_TABLE OCR_ENABLE_SEAL \
       OCR_SEAL_LIGHT OCR_NO_SEAL_WARMUP OCR_SEAL_STRATEGY \
       OCR_SEAL_MODEL_DET OCR_DET_LIMIT OCR_INFER_CONCURRENCY OCR_INFER_TIMEOUT \
       OCR_REC_BATCH OCR_REC_MODEL OCR_CPU_THREADS \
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

# 全部实例端口：8100 .. 8100+N-1
ports() {
  local i
  for (( i = 0; i < OCR_WORKERS; i++ )); do
    echo $(( OCR_ENGINE_PORT + i ))
  done
}

log_file() { echo "$LOG_DIR/engine.$1.log"; }
pid_file() { echo "$LOG_DIR/engine.$1.pid"; }

# 端口是否已被占用（ss 优先，没有就退回 python）
port_in_use() {
  local port="$1"
  if command -v ss >/dev/null 2>&1; then
    ss -lnt 2>/dev/null | awk -v p=":$port$" '$4 ~ p {found=1} END {exit !found}'
    return $?
  fi
  "$PY" - "$(probe_host)" "$port" <<'PY'
import socket, sys
s = socket.socket()
s.settimeout(0.5)
try:
    s.connect((sys.argv[1], int(sys.argv[2])))
except Exception:
    sys.exit(1)
finally:
    s.close()
sys.exit(0)
PY
}

alive() {
  local pidf="$1"
  [ -f "$pidf" ] || return 1
  local pid
  pid="$(cat "$pidf" 2>/dev/null || true)"
  [ -n "$pid" ] || return 1
  kill -0 "$pid" 2>/dev/null || return 1
  # 僵尸进程也算「存在」，但它永远不会就绪，必须排除
  if [ -r "/proc/$pid/stat" ]; then
    if [ "$(awk '{print $3}' "/proc/$pid/stat" 2>/dev/null || true)" = "Z" ]; then
      return 1
    fi
  fi
  return 0
}

banner() {
  local plist="$OCR_ENGINE_PORT"
  if [ "$OCR_WORKERS" -gt 1 ]; then
    plist="$OCR_ENGINE_PORT..$(( OCR_ENGINE_PORT + OCR_WORKERS - 1 ))"
  fi
  echo "[ocr-engine] http://$OCR_ENGINE_HOST:$plist" \
       "lang=$OCR_LANG mkldnn=$OCR_ENABLE_MKLDNN table=$OCR_ENABLE_TABLE" \
       "seal=$OCR_ENABLE_SEAL($OCR_SEAL_STRATEGY) light=$OCR_SEAL_LIGHT" \
       "nowarmup=$OCR_NO_SEAL_WARMUP det_limit=$OCR_DET_LIMIT workers=$OCR_WORKERS" \
       "thr=$OCR_CPU_THREADS rec_batch=$OCR_REC_BATCH rec=${OCR_REC_MODEL:-auto}" \
       "omp=$OMP_NUM_THREADS infer=$OCR_INFER_CONCURRENCY wait=${OCR_INFER_TIMEOUT}s"
}

# 前台单进程（开发用）。多进程请用 ./run.sh start —— 多个 uvicorn 进程共用端口需要
# SO_REUSEPORT，出问题时请求会落到不同版本的代码上，本地调试反而更乱。
start_fg() {
  banner
  exec "$PY" -m uvicorn app:app --host "$OCR_ENGINE_HOST" --port "$OCR_ENGINE_PORT" "$@"
}

# 等某个端口 ready。0=就绪  2=超时  3=进程已退出
wait_port() {
  local port="$1" pidf="$2" log="$3" timeout="$4"
  local host rc=0
  host="$(probe_host)"
  "$PY" - "$host" "$port" "$timeout" <<'PY' || rc=$?
import json
import sys
import time
import urllib.request

host, port, timeout = sys.argv[1], sys.argv[2], float(sys.argv[3])
url = f"http://{host}:{port}/health"
deadline = time.time() + timeout
started = time.time()
while time.time() < deadline:
    try:
        with urllib.request.urlopen(url, timeout=3) as resp:
            data = json.load(resp)
        if data.get("ready"):
            snap = (f"pid={data.get('pid')} lang={','.join(data.get('loadedLanguages') or [])} "
                    f"mkldnn={data.get('mkldnn')} infer={data.get('inferConcurrency')}")
            print(f"[ocr-engine] :{port} 就绪 {snap}（{time.time() - started:.0f}s）")
            sys.exit(0)
    except Exception:
        pass
    time.sleep(0.5)
sys.exit(2)
PY
  if [ "$rc" -ne 0 ] && ! alive "$pidf"; then
    return 3
  fi
  return "$rc"
}

start_one() {
  local port="$1" log pidf
  log="$(log_file "$port")"
  pidf="$(pid_file "$port")"
  if alive "$pidf"; then
    echo "[ocr-engine] :$port 已在运行 pid=$(cat "$pidf")，跳过"
    return 0
  fi
  if port_in_use "$port"; then
    echo "[ocr-engine] :$port 端口已被别的进程占用，请先 ./run.sh stop 或手动清理" >&2
    return 4
  fi
  printf '\n===== 启动 :%s  %s =====\n' "$port" "$(date '+%F %T')" >>"$log"
  nohup "$PY" -m uvicorn app:app --host "$OCR_ENGINE_HOST" --port "$port" --no-access-log \
    >>"$log" 2>&1 &
  echo $! >"$pidf"
  printf '[ocr-engine] :%s 已拉起 pid=%s，等待模型加载（最多 %ss）...\n' \
    "$port" "$(cat "$pidf")" "$OCR_STARTUP_TIMEOUT"
}

start_daemon() {
  mkdir -p "$LOG_DIR"
  banner
  local failed=0 port rc started_at elapsed
  started_at=$SECONDS
  for port in $(ports); do
    if ! start_one "$port"; then
      failed=$(( failed + 1 ))
      continue
    fi
    rc=0
    wait_port "$port" "$(pid_file "$port")" "$(log_file "$port")" "$OCR_STARTUP_TIMEOUT" || rc=$?
    if [ "$rc" -ne 0 ]; then
      failed=$(( failed + 1 ))
      echo "[ocr-engine] :$port 未就绪（$( [ "$rc" -eq 3 ] && echo '进程已退出' || echo "等待超过 ${OCR_STARTUP_TIMEOUT}s" )）" >&2
      echo "[ocr-engine] :$port 日志末尾（$( log_file "$port" )）：" >&2
      tail -n 25 "$(log_file "$port")" 2>/dev/null | sed 's/^/    /' >&2 || true
    fi
  done
  elapsed=$(( SECONDS - started_at ))

  local ok=$(( OCR_WORKERS - failed ))
  if [ "$failed" -gt 0 ]; then
    echo "[ocr-engine] 警告：$ok/$OCR_WORKERS 个进程就绪（用时 ${elapsed}s）。" >&2
    echo "[ocr-engine] 接下来要做的事：" >&2
    echo "    1) ./run.sh status 看哪些端口没起来" >&2
    echo "    2) ./run.sh logs   看那个进程自己的日志（每个端口一个文件，不再混在一起）" >&2
    echo "    3) Java 侧 base-url 只能写就绪的端口，否则请求会打到连不上的地址上" >&2
    return 3
  fi
  echo "[ocr-engine] 全部就绪：$ok/$OCR_WORKERS 个进程，用时 ${elapsed}s"
  if [ "$OCR_WORKERS" -gt 1 ]; then
    echo "[ocr-engine] Java 侧请配多个地址（数量要与进程数一致）："
    local urls=""
    for port in $(ports); do
      urls="${urls}${urls:+,}$(printf 'http://%s:%s' "$(probe_host)" "$port")"
    done
    echo "    export OCR_ENGINE_HTTP_BASEURL=$urls"
  fi
}

stop_daemon() {
  local port pidf pids="" pid i
  for port in $(ports); do
    pidf="$(pid_file "$port")"
    if alive "$pidf"; then
      pids="$pids $(cat "$pidf")"
    fi
    rm -f "$pidf"
  done
  # 兼容旧版本的单实例 pid 文件
  if [ -f "$LOG_DIR/engine.pid" ]; then
    pids="$pids $(cat "$LOG_DIR/engine.pid" 2>/dev/null || true)"
    rm -f "$LOG_DIR/engine.pid"
  fi
  pids="$(echo "$pids" | tr ' ' '\n' | grep -E '^[0-9]+$' | sort -u | tr '\n' ' ' || true)"

  if [ -z "$pids" ]; then
    echo "[ocr-engine] 未在运行"
    sweep_orphans
    return 0
  fi
  echo "[ocr-engine] 停止 pid:$pids"
  for pid in $pids; do kill "$pid" 2>/dev/null || true; done
  for i in {1..30}; do
    local left=""
    for pid in $pids; do kill -0 "$pid" 2>/dev/null && left="$left $pid"; done
    [ -z "$left" ] && break
    sleep 0.5
  done
  for pid in $pids; do
    if kill -0 "$pid" 2>/dev/null; then
      echo "[ocr-engine] pid=$pid 未在 15s 内退出，强制结束"
      kill -9 "$pid" 2>/dev/null || true
    fi
  done
  echo "[ocr-engine] 已停止"
  sweep_orphans
}

# 清掉「pid 文件丢了但还占着端口」的残留：这种情况后续 start 会报端口占用，
# 而报错信息看不出是谁占的（上一版 restart 杀掉父进程后，卡住的 worker 就成了这种）。
sweep_orphans() {
  command -v pgrep >/dev/null 2>&1 || return 0
  local port pat pid
  for port in $(ports); do
    pat="uvicorn app:app .*--port $port( |\$)"
    for pid in $(pgrep -f "$pat" 2>/dev/null || true); do
      echo "[ocr-engine] 清理残留进程 :$port pid=$pid"
      kill "$pid" 2>/dev/null || true
      sleep 0.3
      kill -0 "$pid" 2>/dev/null && kill -9 "$pid" 2>/dev/null || true
    done
  done
}

show_status() {
  local port pidf log pid state ready rss
  for port in $(ports); do
    pidf="$(pid_file "$port")"
    log="$(log_file "$port")"
    if alive "$pidf"; then
      pid="$(cat "$pidf")"
      rss="$(ps -o rss= -p "$pid" 2>/dev/null | awk '{printf "%.1fG", $1/1048576}' || true)"
      printf '[:%s] 进程在跑 pid=%s 内存=%s\n' "$port" "$pid" "${rss:-?}"
    elif [ -f "$pidf" ]; then
      state="$(cat "$pidf")"
      printf '[:%s] 进程已退出（pid 文件残留 %s）\n' "$port" "$state"
    else
      printf '[:%s] 未启动\n' "$port"
    fi
    printf '[:%s] health  ' "$port"
    if command -v curl >/dev/null 2>&1; then
      local hlth
      hlth="$(curl -fsS --max-time 3 "http://$(probe_host):$port/health" 2>/dev/null \
        | "$PY" -c 'import json,sys
try:
    d = json.load(sys.stdin)
except Exception:
    raise SystemExit(1)
print("ready=%s pid=%s langs=%s infer=%s" % (d.get("ready"), d.get("pid"),
      d.get("loadedLanguages"), d.get("inferConcurrency")))' 2>/dev/null || true)"
      echo "${hlth:-无响应}"
    else
      echo "(缺 curl，跳过)"
    fi
    [ -f "$log" ] && printf '[:%s] 日志 %s\n' "$port" "$log"
  done
}

tail_logs() {
  local files=() port log
  for port in $(ports); do
    log="$(log_file "$port")"
    [ -f "$log" ] && files+=("$log")
  done
  if [ "${#files[@]}" -eq 0 ]; then
    echo "[ocr-engine] 还没有日志，先执行 ./run.sh start" >&2
    exit 1
  fi
  exec tail -n 80 -f "${files[@]}"
}

main() {
  local cmd=""
  case "${1:-}" in
    start|stop|restart|status|logs) cmd="$1"; shift ;;
    -h|--help|help) usage; exit 0 ;;
  esac

  pick_python

  case "$cmd" in
    "")       start_fg "$@" ;;
    start)    start_daemon ;;
    stop)     stop_daemon ;;
    restart)  stop_daemon; start_daemon ;;
    status)   show_status ;;
    logs)     tail_logs ;;
  esac
}

main "$@"
