#!/usr/bin/env bash
# ==========================================================================
# OCR 后端接口一键自测（Linux / macOS / 容器版）
# 用法:
#   bash test-api.sh 图片或PDF路径 [docType] [base-url]
# 示例:
#   bash test-api.sh 营业执照.jpg business_license
#   bash test-api.sh /data/发票.pdf invoice http://localhost:8089
# 依赖: curl（可选 jq 做美化输出）
# ==========================================================================
set -u

BASE="${3:-http://localhost:8089}"

if [ $# -lt 1 ] || [ -z "${1:-}" ]; then
  echo "用法: bash test-api.sh 图片或PDF路径 [docType] [base-url]"
  echo "示例: bash test-api.sh 营业执照.jpg business_license"
  exit 1
fi

FILE="$1"
if [ ! -f "$FILE" ]; then
  echo "[错误] 文件不存在: $FILE"
  exit 1
fi
DT="${2:-auto}"

# 可选鉴权：export OCR_API_KEY=xxx 后自动加请求头
AUTH=()
if [ -n "${OCR_API_KEY:-}" ]; then
  AUTH=(-H "X-Api-Key: $OCR_API_KEY")
fi

pp() { if command -v jq >/dev/null 2>&1; then jq .; else cat; fi; }

echo "======================================================"
echo "目标: $BASE   文件: $FILE   类型: $DT"
echo "======================================================"

echo; echo "[1/6] 健康检查"
curl -s "${AUTH[@]}" "$BASE/api/v1/ocr/health" | pp

echo; echo "[2/6] 能力清单"
curl -s "${AUTH[@]}" "$BASE/api/v1/ocr/doc-types" | pp

echo; echo "[3/6] 通用识别（指定类型 $DT）"
curl -s "${AUTH[@]}" -X POST "$BASE/api/v1/ocr/recognize" \
  -F "file=@$FILE" -F "docType=$DT" | pp

echo; echo "[4/6] 通用识别（自动分类）"
curl -s "${AUTH[@]}" -X POST "$BASE/api/v1/ocr/recognize" \
  -F "file=@$FILE" | pp

echo; echo "[5/6] 批量识别（同文件两次模拟多文件）"
curl -s "${AUTH[@]}" -X POST "$BASE/api/v1/ocr/batch" \
  -F "files=@$FILE" -F "files=@$FILE" -F "docType=$DT" | pp

echo; echo "[6/6] 异步任务：提交"
TASK_RESP=$(curl -s "${AUTH[@]}" -X POST "$BASE/api/v1/ocr/tasks" \
  -F "file=@$FILE" -F "docType=$DT")
echo "$TASK_RESP" | pp
TASK_ID=$(echo "$TASK_RESP" | (command -v jq >/dev/null 2>&1 && jq -r '.taskId' || echo "$TASK_RESP" | sed -n 's/.*"taskId":"\([^"]*\)".*/\1/p'))

if [ -n "$TASK_ID" ] && [ "$TASK_ID" != "null" ]; then
  echo; echo "      轮询结果（最多 10 次，间隔 2 秒）:"
  for i in $(seq 1 10); do
    curl -s "${AUTH[@]}" "$BASE/api/v1/ocr/tasks/$TASK_ID" | pp
    echo
    sleep 2
  done
  echo "纯文本视图:"
  curl -s "${AUTH[@]}" "$BASE/api/v1/ocr/tasks/$TASK_ID/text" | pp
else
  echo "未能解析 taskId，请手动查看上方提交响应。"
fi

echo; echo "完成。"
