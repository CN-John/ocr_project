#!/usr/bin/env bash
# =============================================================================
# PaddleOCR 边车 —— Linux 一键部署脚本
#
#   ./install.sh                        装依赖（CPU 版），创建 .venv
#   ./install.sh --mirror               走阿里云 PyPI 镜像（国内网络更快）
#   ./install.sh --gpu cuda118          装 GPU 版 PaddlePaddle（CUDA 11.8）
#   ./install.sh --gpu cuda126          装 GPU 版 PaddlePaddle（CUDA 12.6）
#   ./install.sh --systemd              装完并注册 systemd 服务（需 root）
#   ./install.sh --sysdeps              先用系统包管理器补库（apt / dnf / yum 自动识别）
#   sudo ./install.sh --systemd --sysdeps   典型生产部署（Debian / Rocky 通用）
#
# 常用参数：
#   --python PATH        指定解释器（默认依次找 python3.12 / 3.11 / 3.10 / python3）
#   --venv PATH          虚拟环境目录（默认 <脚本目录>/.venv）
#   --port N             systemd 服务的监听端口（默认 8100）
#   --host ADDR          systemd 服务的监听地址（默认 127.0.0.1）
#   --user NAME          systemd 运行用户（默认 sudo 前的登录用户）
#   --no-warmup          跳过模型预热（首次识别时再下载）
#   --warmup-timeout N   预热等待秒数（默认 900，模型大 + 网络慢时调大）
#   -h, --help           显示本帮助
#
# 脚本做四件事：
#   1. 检查系统 / Python 版本（PaddlePaddle 3.x 需 Python 3.9+，推荐 3.10~3.12）
#   2. 创建虚拟环境并安装 requirements.txt（含 paddlex[ocr]）
#   3. 可选：预热模型并跑通 /health，确认依赖装全了
#   4. 可选：生成 /etc/systemd/system/ocr-engine@.service 并按核数启用 N 个实例
# =============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

VENV_DIR="$SCRIPT_DIR/.venv"
PYTHON_BIN=""
USE_MIRROR=0
MIRROR_URL="https://mirrors.aliyun.com/pypi/simple/"
GPU=""
DO_WARMUP=1
DO_SYSTEMD=0
DO_SYSDEPS=0
SERVICE_PORT="${OCR_ENGINE_PORT:-8100}"
SERVICE_HOST="127.0.0.1"
SERVICE_USER="${SUDO_USER:-$(id -un)}"
WARMUP_TIMEOUT=900

SUDO=""
if [ "$(id -u)" != "0" ]; then
  if command -v sudo >/dev/null 2>&1; then
    SUDO="sudo"
  fi
fi

info()  { printf '\033[32m[install]\033[0m %s\n' "$*"; }
warn()  { printf '\033[33m[警告]\033[0m %s\n' "$*" >&2; }
die()   { printf '\033[31m[错误]\033[0m %s\n' "$*" >&2; exit 1; }

usage() {
  awk 'NR<=2 {next} /^# =+$/ {exit} {sub(/^# ?/, ""); print}' "${BASH_SOURCE[0]}"
}

need_arg() {
  [ $# -ge 2 ] && [ -n "$2" ] || die "参数 $1 缺少取值"
}

while [ $# -gt 0 ]; do
  case "$1" in
    --python)       need_arg "$@"; PYTHON_BIN="$2"; shift 2 ;;
    --venv)         need_arg "$@"; VENV_DIR="$2"; shift 2 ;;
    --mirror)       USE_MIRROR=1; shift ;;
    --gpu)          GPU="cuda118"; shift
                    if [ $# -gt 0 ] && [[ "$1" == cuda* ]]; then GPU="$1"; shift; fi ;;
    --systemd)      DO_SYSTEMD=1; shift ;;
    --sysdeps|--apt) DO_SYSDEPS=1; shift ;;
    --port)         need_arg "$@"; SERVICE_PORT="$2"; shift 2 ;;
    --host)         need_arg "$@"; SERVICE_HOST="$2"; shift 2 ;;
    --user)         need_arg "$@"; SERVICE_USER="$2"; shift 2 ;;
    --no-warmup)    DO_WARMUP=0; shift ;;
    --warmup-timeout) need_arg "$@"; WARMUP_TIMEOUT="$2"; shift 2 ;;
    -h|--help|help) usage; exit 0 ;;
    *) die "未知参数：$1（用 --help 查看用法）" ;;
  esac
done

# ---------------------------------------------------------------- 0. 前置检查
OS="$(uname -s)"
case "$OS" in
  Linux) ;;
  Darwin) warn "检测到 macOS，仅安装依赖；--systemd 不可用" ; DO_SYSTEMD=0 ;;
  *) die "本脚本面向 Linux/macOS，Windows 请用 run.bat" ;;
esac

[ "$(id -u)" = "0" ] || [ -n "$SUDO" ] || warn "非 root 且无 sudo，--sysdeps / --systemd 会失败"

if [ "$DO_SYSDEPS" = "1" ]; then
  if command -v apt-get >/dev/null 2>&1; then
    info "安装系统库（apt）：python3-venv libgl1 libglib2.0-0 libgomp1 ..."
    $SUDO apt-get update -qq
    $SUDO apt-get install -y python3-venv libgl1 libglib2.0-0 libgomp1 libgfortran5 ca-certificates
  elif command -v dnf >/dev/null 2>&1 || command -v yum >/dev/null 2>&1; then
    PKG_MGR="dnf"
    command -v dnf >/dev/null 2>&1 || PKG_MGR="yum"
    info "安装系统库（$PKG_MGR，Rocky / RHEL / CentOS）：mesa-libGL glib2 libgomp libgfortran ..."
    $SUDO "$PKG_MGR" install -y mesa-libGL glib2 libgomp libgfortran ca-certificates gcc gcc-c++ \
      || die "系统库安装失败，请检查网络或软件源（Rocky 9 需保证 AppStream / BaseOS 可用）"
    # Python 3.11 只在 AppStream 提供时装；装不上不致命，系统 python3（3.9）也能跑 Paddle 3.x
    $SUDO "$PKG_MGR" install -y python3.11 python3.11-pip python3.11-devel >/dev/null 2>&1 \
      || warn "python3.11 不可用，将回退到系统自带 python3（建议 ≥3.9）"
  else
    warn "未识别包管理器，请手工安装：RHEL 系 mesa-libGL glib2 libgomp libgfortran；Debian 系 libgl1 libglib2.0-0 libgomp1"
  fi
fi

if [ -z "$PYTHON_BIN" ]; then
  for c in python3.12 python3.11 python3.10 python3.9 python3; do
    if command -v "$c" >/dev/null 2>&1; then PYTHON_BIN="$(command -v "$c")"; break; fi
  done
fi
[ -n "$PYTHON_BIN" ] || die "未找到 Python 3，请先安装 python3（推荐 3.10~3.12）"
"$PYTHON_BIN" -c 'import sys; sys.exit(0 if sys.version_info >= (3, 9) else 1)' \
  || die "Python 版本过低（$("$PYTHON_BIN" -V 2>&1)），PaddlePaddle 3.x 需要 3.9+"
info "Python：$PYTHON_BIN（$("$PYTHON_BIN" -V 2>&1)）"

if [ "$DO_SYSTEMD" = "1" ] && [ "$(id -u)" != "0" ] && [ -z "$SUDO" ]; then
  die "--systemd 需要 root 权限"
fi

# ------------------------------------------------------------ 1. 虚拟环境
if [ -d "$VENV_DIR" ] && [ ! -x "$VENV_DIR/bin/python" ]; then
  die "$VENV_DIR 已存在但不是可用的虚拟环境，请先删除它"
fi
if [ -x "$VENV_DIR/bin/python" ]; then
  info "复用已有虚拟环境：$VENV_DIR"
else
  info "创建虚拟环境：$VENV_DIR"
  "$PYTHON_BIN" -m venv "$VENV_DIR" \
    || die "创建虚拟环境失败。Debian/Ubuntu 需先装 python3-venv（或加 --sysdeps）"
fi
VPY="$VENV_DIR/bin/python"
[ -x "$VPY" ] || die "虚拟环境异常：$VPY 不存在"

pip_install() {
  if [ "$USE_MIRROR" = "1" ]; then
    "$VPY" -m pip install -i "$MIRROR_URL" "$@"
  else
    "$VPY" -m pip install "$@"
  fi
}

info "升级 pip / setuptools / wheel ..."
pip_install --upgrade pip setuptools wheel

# ---------------------------------------------------------------- 2. 依赖
REQ="$SCRIPT_DIR/requirements.txt"
[ -f "$REQ" ] || die "缺少 requirements.txt"

if [ -n "$GPU" ]; then
  case "$GPU" in
    cuda118) PADDLE_INDEX="https://www.paddlepaddle.org.cn/packages/stable/cu118/" ;;
    cuda126) PADDLE_INDEX="https://www.paddlepaddle.org.cn/packages/stable/cu126/" ;;
    *) die "不支持的 GPU 版本：$GPU（可选 cuda118 / cuda126）" ;;
  esac
  info "GPU 模式（$GPU）：卸掉可能存在的 CPU 版，再装其余依赖 ..."
  "$VPY" -m pip uninstall -y paddlepaddle >/dev/null 2>&1 || true
  TMP_REQ="$(mktemp)"
  trap 'rm -f "$TMP_REQ"' EXIT
  grep -v '^[[:space:]]*paddlepaddle' "$REQ" >"$TMP_REQ" || true
  pip_install -r "$TMP_REQ"
  rm -f "$TMP_REQ"
  info "安装 paddlepaddle-gpu（源 $PADDLE_INDEX）..."
  if "$VPY" -m pip show paddlepaddle-gpu >/dev/null 2>&1; then
    info "已安装 paddlepaddle-gpu，跳过"
  else
    "$VPY" -m pip install "paddlepaddle-gpu>=3.0.0" \
      -i "$PADDLE_INDEX" --extra-index-url https://pypi.org/simple \
      || die "GPU 版安装失败。确认 CUDA/cuDNN 版本与 $GPU 匹配，或改用 CPU 版重跑本脚本"
  fi
else
  info "安装 CPU 依赖（paddlepaddle + paddleocr + paddlex[ocr]），体积较大请耐心等待 ..."
  pip_install -r "$REQ"
fi

# 系统库预检：opencv / Paddle 运行时依赖，缺了 import cv2 就报 libGL.so.1
check_system_libs() {
  command -v ldconfig >/dev/null 2>&1 || return 0
  local libs=(libGL.so.1 libglib-2.0.so.0 libgomp.so.1)
  local missing=() lib
  for lib in "${libs[@]}"; do
    ldconfig -p 2>/dev/null | grep -q "$lib" || missing+=("$lib")
  done
  if [ ${#missing[@]} -eq 0 ]; then
    return 0
  fi
  warn "缺少系统库：${missing[*]}（opencv / Paddle 运行时依赖）"
  if command -v dnf >/dev/null 2>&1 || command -v yum >/dev/null 2>&1; then
    die "先执行：sudo dnf install -y mesa-libGL glib2 libgomp libgfortran
      或重跑本脚本并加 --sysdeps（会自动装）"
  elif command -v apt-get >/dev/null 2>&1; then
    die "先执行：sudo apt-get install -y libgl1 libglib2.0-0 libgomp1
      或重跑本脚本并加 --sysdeps（会自动装）"
  else
    die "请手工安装系统图形/运行时库：libGL.so.1、libglib-2.0.so.0、libgomp.so.1"
  fi
}

info "校验核心依赖 ..."
check_system_libs
if "$VPY" - <<'PY'
import paddle, paddleocr, paddlex, fastapi, uvicorn  # noqa: F401
print("  paddle   ", paddle.__version__)
print("  paddleocr", paddleocr.__version__)
print("  paddlex  ", paddlex.__version__)
print("  fastapi  ", fastapi.__version__)
device = "gpu" if paddle.device.is_compiled_with_cuda() else "cpu"
print("  device   ", device)
PY
then
  info "依赖校验通过"
else
  warn "常见原因：缺系统库（libGL.so.1 / libglib-2.0.so.0 / libgomp.so.1），或 Python 3.13 与 Paddle 版本不匹配"
  warn "  Rocky/RHEL   sudo dnf install -y mesa-libGL glib2 libgomp libgfortran"
  warn "  Debian/Ubuntu sudo apt-get install -y libgl1 libglib2.0-0 libgomp1"
  die "依赖校验失败，请按上面的报错处理"
fi

# ------------------------------------------------------------ 3. 模型预热
if [ "$DO_WARMUP" = "1" ]; then
  info "预热模型（首次会下载 PP-OCR 模型到 ~/.paddlex，约需数分钟）..."
  mkdir -p "$SCRIPT_DIR/logs"
  # 预热的目的只是把模型下载/解包进缓存，和进程数无关，所以固定单进程跑一次：
  # 多个进程同时首次下载最容易在 paddlex 缓存目录上互相拖住（实机就卡在这一步）。
  export OCR_ENGINE_HOST="$SERVICE_HOST" OCR_ENGINE_PORT="$SERVICE_PORT" \
         OCR_WORKERS=1 OCR_STARTUP_TIMEOUT="$WARMUP_TIMEOUT"
  # run.sh start 会阻塞到模型加载完才返回，这里不用再轮询
  if bash "$SCRIPT_DIR/run.sh" start; then
    info "边车已就绪：http://$SERVICE_HOST:$SERVICE_PORT/health"
  else
    warn "预热失败或超时。看日志：$SCRIPT_DIR/logs/engine.$SERVICE_PORT.log"
  fi
  bash "$SCRIPT_DIR/run.sh" stop >/dev/null 2>&1 || true
fi

# --------------------------------------------------------------- 4. systemd
if [ "$DO_SYSTEMD" = "1" ]; then
  id -u "$SERVICE_USER" >/dev/null 2>&1 || die "运行用户不存在：$SERVICE_USER"
  SERVICE_GROUP="$(id -gn "$SERVICE_USER")"
  UNIT_DIR="/etc/systemd/system"
  # 模板单元：@ 后面是端口号，一个实例一个单元。命名带 @ 是因为 %i 只能用在模板单元里
  UNIT_PATH="$UNIT_DIR/ocr-engine@.service"
  TMP_UNIT="$(mktemp)"
  trap 'rm -f "$TMP_UNIT"' EXIT

  # 进程数 / 每进程推理线程：systemd 不走 run.sh，得在这里算好写死。
  # 进程数 × 线程数 ≈ 核数，否则多进程各自按满核开线程只会互相抢。
  # 默认与 run.sh 一致：nproc/2 限 1~16（32 核 → 16 进程 × 2 线程，实测 0.319 张/s，
  # 比 8×4 的 0.242 高 32%，详见 run.sh 里的扫描数据）。
  UNIT_CPUS="$(nproc 2>/dev/null || echo 4)"
  UNIT_WORKERS="${OCR_WORKERS:-}"
  if [ -z "$UNIT_WORKERS" ]; then
    UNIT_WORKERS=$(( UNIT_CPUS / 2 ))
    if [ "$UNIT_WORKERS" -lt 1 ]; then UNIT_WORKERS=1; fi
    if [ "$UNIT_WORKERS" -gt 16 ]; then UNIT_WORKERS=16; fi
  fi
  UNIT_OMP="${OMP_NUM_THREADS:-$(( UNIT_CPUS / UNIT_WORKERS ))}"
  if [ "$UNIT_OMP" -lt 1 ]; then UNIT_OMP=1; fi
  # 推理线程数（真正生效的那个）：与 run.sh 同一套算法，nproc/实例数，限 1~10。
  # 下限是 1 不是 4：低线程省算力，多实例提吞吐（thr2 慢 32% 但每张只花 44 线程·秒，
  # 而 thr4 要 67），详见 run.sh 里那组实测数据。
  UNIT_THR="${OCR_CPU_THREADS:-$(( UNIT_CPUS / UNIT_WORKERS ))}"
  if [ "$UNIT_THR" -lt 1 ]; then UNIT_THR=1; fi
  if [ "$UNIT_THR" -gt 10 ]; then UNIT_THR=10; fi
  UNIT_REC_BATCH="${OCR_REC_BATCH:-1}"
  UNIT_INFER="${OCR_INFER_CONCURRENCY:-1}"

  cat >"$TMP_UNIT" <<EOF
[Unit]
Description=PaddleOCR 边车（OCR 识别引擎，端口 %i）
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=$SERVICE_USER
Group=$SERVICE_GROUP
WorkingDirectory="$SCRIPT_DIR"
Environment="PATH=$VENV_DIR/bin:/usr/local/bin:/usr/bin:/bin"
Environment=OCR_LANG=${OCR_LANG:-ch}
Environment=OCR_ENABLE_MKLDNN=${OCR_ENABLE_MKLDNN:-0}
Environment=OCR_ENABLE_TABLE=${OCR_ENABLE_TABLE:-0}
Environment=OCR_ENABLE_SEAL=${OCR_ENABLE_SEAL:-0}
Environment=OCR_SEAL_STRATEGY=${OCR_SEAL_STRATEGY:-color}
Environment=OCR_SEAL_LIGHT=${OCR_SEAL_LIGHT:-0}
Environment=OCR_NO_SEAL_WARMUP=${OCR_NO_SEAL_WARMUP:-0}
Environment=OCR_DET_LIMIT=${OCR_DET_LIMIT:-960}
# 并发：每个实例 $UNIT_WORKERS 个进程共用 $UNIT_CPUS 核。
# OCR_CPU_THREADS 是真正控制推理并行的开关（每实例 $UNIT_THR 线程）；
# OMP_NUM_THREADS 只影响 OpenCV/Pillow 解码，对推理无效，保留只为万一。
# 每实例内同时只跑 $UNIT_INFER 个推理（Paddle predictor 非线程安全）
Environment=OCR_CPU_THREADS=$UNIT_THR
Environment=OCR_REC_BATCH=$UNIT_REC_BATCH
Environment=OMP_NUM_THREADS=$UNIT_OMP
Environment=OCR_INFER_CONCURRENCY=$UNIT_INFER
Environment=OCR_INFER_TIMEOUT=${OCR_INFER_TIMEOUT:-60}
ExecStart=$VENV_DIR/bin/python -m uvicorn app:app --host $SERVICE_HOST --port %i --no-access-log
Restart=always
RestartSec=5
# 模型加载 + 下载可能较慢，放宽启动超时
TimeoutStartSec=600
SuccessExitStatus=143

[Install]
WantedBy=multi-user.target
EOF

  info "写入 $UNIT_PATH（模板单元，%i = 端口，用户 $SERVICE_USER）"
  $SUDO install -m 0644 "$TMP_UNIT" "$UNIT_PATH"

  # 旧版本是单实例 ocr-engine.service，会和 %i 抢同一个端口，先停掉并清掉
  if [ -f "$UNIT_DIR/ocr-engine.service" ]; then
    warn "检测到旧的单实例 ocr-engine.service，停止并移除（避免与 ocr-engine@$SERVICE_PORT 抢端口）"
    $SUDO systemctl disable --now ocr-engine >/dev/null 2>&1 || true
    $SUDO rm -f "$UNIT_DIR/ocr-engine.service"
  fi

  $SUDO systemctl daemon-reload

  UNITS=""
  for (( i = 0; i < UNIT_WORKERS; i++ )); do
    UNITS="$UNITS ocr-engine@$(( SERVICE_PORT + i ))"
  done
  # shellcheck disable=SC2086
  $SUDO systemctl enable --now $UNITS
  sleep 2
  for (( i = 0; i < UNIT_WORKERS; i++ )); do
    $SUDO systemctl --no-pager --lines=3 status "ocr-engine@$(( SERVICE_PORT + i ))" || true
  done

  ENDPOINTS=""
  for (( i = 0; i < UNIT_WORKERS; i++ )); do
    ENDPOINTS="$ENDPOINTS${ENDPOINTS:+,}http://127.0.0.1:$(( SERVICE_PORT + i ))"
  done
  info "已启用 $UNIT_WORKERS 个实例，日志：journalctl -u 'ocr-engine@*' -f"
  info "Java 侧 base-url 要与实例数一致："
  echo "    export OCR_ENGINE_HTTP_BASEURL=$ENDPOINTS"
  echo "    export OCR_MAX_INFLIGHT=$(( UNIT_WORKERS * UNIT_INFER ))"
  if [ "$SERVICE_USER" != "$(id -un)" ]; then
    warn "模型缓存位于 $SERVICE_USER 的 ~/.paddlex，若上面预热是以 $(id -un) 跑的，服务首次请求会重新下载"
  fi
fi

cat <<EOF

  启动前台   ./run.sh
  后台启动   ./run.sh start     （日志 logs/engine.<端口>.log）
  健康检查   curl http://$SERVICE_HOST:$SERVICE_PORT/health
  停止       ./run.sh stop
  重启       ./run.sh restart
  状态       ./run.sh status
EOF
info "完成"
