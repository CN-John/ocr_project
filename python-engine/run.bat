@echo off
REM Real PaddleOCR mode. First run downloads models (needs network).
setlocal
cd /d "%~dp0"

if exist ".venv\Scripts\python.exe" (
  set "PY=.venv\Scripts\python.exe"
) else (
  set "PY=python"
)

REM Table needs PP-StructureV3 models; seal uses the built-in color strategy and needs no switch.
if "%OCR_ENABLE_TABLE%"=="" set "OCR_ENABLE_TABLE=0"
REM Only enables the PP-StructureV3 seal channel (structure/both); color works without it.
if "%OCR_ENABLE_SEAL%"=="" set "OCR_ENABLE_SEAL=0"
REM 内存紧张（OOM / Connection reset）时设 1：用轻量模型替换 server 级大模型
if "%OCR_SEAL_LIGHT%"=="" set "OCR_SEAL_LIGHT=0"
REM 设 1 时启动不预热印章/表格模型，run.bat 几秒就绪；模型推迟到首个请求加载
if "%OCR_NO_SEAL_WARMUP%"=="" set "OCR_NO_SEAL_WARMUP=0"
REM 印章策略：color(默认，自研，不需要模型) / model(官方印章模型) / structure / both(逐级兜底)
if "%OCR_SEAL_STRATEGY%"=="" set "OCR_SEAL_STRATEGY=color"
REM model 策略使用的印章文字检测模型；内存紧张可换 PP-OCRv4_mobile_seal_det
if "%OCR_SEAL_MODEL_DET%"=="" set "OCR_SEAL_MODEL_DET=PP-OCRv4_server_seal_det"
REM 文本检测边长上限，越小越快；密集小字文档可调大到 1280/1600，0 表示不限制
if "%OCR_DET_LIMIT%"=="" set "OCR_DET_LIMIT=960"

echo [ocr-engine] PaddleOCR mode on http://127.0.0.1:8100 table=%OCR_ENABLE_TABLE% seal=%OCR_ENABLE_SEAL%(%OCR_SEAL_STRATEGY%) light=%OCR_SEAL_LIGHT% nowarmup=%OCR_NO_SEAL_WARMUP% det_limit=%OCR_DET_LIMIT%
"%PY%" -m uvicorn app:app --host 127.0.0.1 --port 8100 %*
