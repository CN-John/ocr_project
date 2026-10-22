@echo off
setlocal EnableDelayedExpansion
rem ==========================================================================
rem OCR 后端接口一键自测（Windows cmd 版）
rem 用法:
rem   test-api.bat 图片或PDF路径 [docType] [base-url]
rem 示例:
rem   test-api.bat 营业执照.jpg business_license
rem   test-api.bat D:\test\发票.pdf invoice http://localhost:8089
rem 说明: 所有 curl 均为单行，避免 cmd 不支持 bash 的 \ 续行问题。
rem ==========================================================================

set "BASE=%~3"
if "%BASE%"=="" set "BASE=http://localhost:8089"

if "%~1"=="" (
  echo 用法: test-api.bat 图片或PDF路径 [docType] [base-url]
  echo 示例: test-api.bat 营业执照.jpg business_license
  goto :eof
)
set "FILE=%~1"
if not exist "%FILE%" (
  echo [错误] 文件不存在: %FILE%
  goto :eof
)
set "DT=%~2"
if "%DT%"=="" set "DT=auto"

rem 可选鉴权：设置环境变量 OCR_API_KEY 后自动加请求头
set "AUTH="
if not "%OCR_API_KEY%"=="" set "AUTH=-H X-Api-Key:%OCR_API_KEY%"

echo ======================================================
echo 目标: %BASE%   文件: %FILE%   类型: %DT%
echo ======================================================

echo.
echo [1/6] 健康检查
curl -s %AUTH% %BASE%/api/v1/ocr/health
echo.

echo [2/6] 能力清单
curl -s %AUTH% %BASE%/api/v1/ocr/doc-types
echo.

echo [3/6] 通用识别（指定类型 %DT%）
curl -s %AUTH% -X POST %BASE%/api/v1/ocr/recognize -F "file=@%FILE%" -F "docType=%DT%"
echo.

echo [4/6] 通用识别（自动分类）
curl -s %AUTH% -X POST %BASE%/api/v1/ocr/recognize -F "file=@%FILE%"
echo.

echo [5/6] 批量识别（同文件两次模拟多文件）
curl -s %AUTH% -X POST %BASE%/api/v1/ocr/batch -F "files=@%FILE%" -F "files=@%FILE%" -F "docType=%DT%"
echo.

echo [6/6] 异步任务：提交
curl -s %AUTH% -X POST %BASE%/api/v1/ocr/tasks -F "file=@%FILE%" -F "docType=%DT%"
echo.
echo ------------------------------------------------------
echo 上面返回的 JSON 里含 "taskId"。复制它，手动轮询结果：
echo   curl -s %BASE%/api/v1/ocr/tasks/^<taskId^>
echo   curl -s %BASE%/api/v1/ocr/tasks/^<taskId^>/text
echo （或用 Python 版一键轮询：python api-test.py %FILE% --doc-type %DT% --all）
echo ------------------------------------------------------
endlocal
