#!/usr/bin/env python3
"""测试 Java 后端 OCR 接口（仅用标准库，无需 requests）。

用法：
    # 默认打本机 8089，测 /health、/doc-types、/recognize
    .venv/Scripts/python.exe api-test.py

    # 指定文件与类型
    .venv/Scripts/python.exe api-test.py 营业执照.jpg --doc-type business_license

    # 测其它地址 / 端口
    .venv/Scripts/python.exe api-test.py --base-url http://localhost:8089

    # 同时测批量与异步任务接口
    .venv/Scripts/python.exe api-test.py --all
"""
import argparse
import os
import sys
import json
import urllib.request
import urllib.error
import mimetypes
import uuid

DEFAULT_BASE = "http://localhost:8089"


def _post_multipart(url, fields, files):
    boundary = "----wbtest" + uuid.uuid4().hex
    body = bytearray()
    for name, value in fields.items():
        body += f"--{boundary}\r\n".encode()
        body += f'Content-Disposition: form-data; name="{name}"\r\n\r\n'.encode()
        body += value.encode("utf-8") + b"\r\n"
    for name, path in files.items():
        filename = os.path.basename(path)
        ctype = mimetypes.guess_type(filename)[0] or "application/octet-stream"
        with open(path, "rb") as fh:
            data = fh.read()
        body += f"--{boundary}\r\n".encode()
        body += f'Content-Disposition: form-data; name="{name}"; filename="{filename}"\r\n'.encode()
        body += f"Content-Type: {ctype}\r\n\r\n".encode()
        body += data + b"\r\n"
    body += f"--{boundary}--\r\n".encode()
    req = urllib.request.Request(url, data=bytes(body), method="POST")
    req.add_header("Content-Type", f"multipart/form-data; boundary={boundary}")
    return _send(req)


def _get(url):
    return _send(urllib.request.Request(url, method="GET"))


def _send(req):
    try:
        with urllib.request.urlopen(req, timeout=180) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, raw
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8", "replace")
        return exc.code, raw
    except Exception as exc:  # noqa: BLE001
        return 0, f"连接失败: {exc}"


def _print(title, status, raw):
    print(f"\n=== {title} (HTTP {status}) ===")
    try:
        print(json.dumps(json.loads(raw), ensure_ascii=False, indent=2))
    except (ValueError, TypeError):
        print(raw[:1500])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("file", nargs="?", default=None, help="要识别的图片/PDF（必填，样例已移除）")
    ap.add_argument("--base-url", default=DEFAULT_BASE)
    ap.add_argument("--doc-type", default="business_license")
    ap.add_argument("--all", action="store_true", help="额外测 /batch 与 /tasks")
    args = ap.parse_args()

    if not args.file or not os.path.exists(args.file):
        print("用法: python-engine\\.venv\\Scripts\\python.exe api-test.py 你的图片.jpg [--doc-type business_license] [--all]")
        print("样例图片已移除，请传入你自己的图片路径。")
        sys.exit(2)

    base = args.base_url.rstrip("/")

    status, raw = _get(f"{base}/api/v1/ocr/health")
    _print("GET /health", status, raw)

    status, raw = _get(f"{base}/api/v1/ocr/doc-types")
    _print("GET /doc-types", status, raw)

    status, raw = _post_multipart(
        f"{base}/api/v1/ocr/recognize",
        {"docType": args.doc_type, "params": json.dumps({"returnBoxes": True})},
        {"file": args.file},
    )
    _print(f"POST /recognize (docType={args.doc_type})", status, raw)

    if args.all:
        status, raw = _post_multipart(
            f"{base}/api/v1/ocr/batch",
            {"docType": args.doc_type},
            {"files": args.file},
        )
        _print("POST /batch", status, raw)

        status, raw = _post_multipart(
            f"{base}/api/v1/ocr/tasks",
            {"docType": args.doc_type},
            {"file": args.file},
        )
        _print("POST /tasks", status, raw)
        try:
            task_id = json.loads(raw).get("taskId")
            if task_id:
                import time
                time.sleep(1)
                s2, r2 = _get(f"{base}/api/v1/ocr/tasks/{task_id}")
                _print(f"GET /tasks/{task_id}", s2, r2)
        except (ValueError, TypeError):
            pass

    print("\n完成。")


if __name__ == "__main__":
    main()
