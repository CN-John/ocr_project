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

    # 并发压测：8 并发跑 30 秒，输出 QPS 与 P50/P95/P99（用来找 max-inflight 拐点）
    .venv/Scripts/python.exe api-test.py 你的图.jpg -c 8 -d 30

    # 依次跑 1/2/4/8/16 并发，每个 20 秒，一次看完整曲线
    .venv/Scripts/python.exe api-test.py 你的图.jpg --sweep 20
"""
import argparse
import os
import sys
import json
import threading
import time
import urllib.request
import urllib.error
import mimetypes
import uuid

DEFAULT_BASE = "http://localhost:8089"


def _post_multipart(url, fields, files, api_key=None):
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
    if api_key:
        # 服务端令牌桶按 X-Api-Key 分桶，压测时每个线程用一个独立 key，
        # 避免 20 QPS 的单桶限流掩盖真实并发能力（要测限流本身请加 --respect-rate-limit）
        req.add_header("X-Api-Key", api_key)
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


def _percentile(values, p):
    if not values:
        return 0.0
    if len(values) == 1:
        return values[0]
    index = int(round((p / 100.0) * (len(values) - 1)))
    return values[max(0, min(len(values) - 1, index))]


def _load_once(base, args, api_key):
    """压测一轮：concurrency 个线程持续打 duration 秒。返回统计 dict。"""
    url = f"{base}/api/v1/ocr/recognize"
    params = json.dumps({"returnWords": False, "returnBoxes": False})
    fields = {"docType": args.doc_type, "params": params}
    files = {"file": args.file}

    latencies = []
    ok_latencies = []   # 只统计 200 的延迟：过载时 503 会瞬间返回，混进去会把 P50 拉低成"变快了"
    codes = {}
    samples = {}   # 状态码 -> 首个失败响应体，用来定位 500 的真实原因
    lock = threading.Lock()
    deadline = time.time() + args.duration

    def worker(index):
        key = None if args.respect_rate_limit else f"loadtest-{index}"
        local_latencies = []
        local_ok = []
        local_codes = {}
        local_samples = {}
        while time.time() < deadline:
            started = time.time()
            status, raw = _post_multipart(url, fields, files, api_key=key)
            elapsed = time.time() - started
            local_latencies.append(elapsed)
            if status == 200:
                local_ok.append(elapsed)
            local_codes[status] = local_codes.get(status, 0) + 1
            if status != 200 and status not in local_samples:
                local_samples[status] = (raw or "")[:600]
        with lock:
            latencies.extend(local_latencies)
            ok_latencies.extend(local_ok)
            for code, count in local_codes.items():
                codes[code] = codes.get(code, 0) + count
            for code, body in local_samples.items():
                samples.setdefault(code, body)

    threads = [threading.Thread(target=worker, args=(i,), daemon=True)
               for i in range(args.concurrency)]
    started_at = time.time()
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    wall = max(0.001, time.time() - started_at)

    latencies.sort()
    ok_latencies.sort()
    total = len(latencies)
    ok = codes.get(200, 0)
    return {
        "concurrency": args.concurrency,
        "duration": wall,
        "total": total,
        "ok": ok,
        "qps": total / wall,
        # 成功吞吐才是容量：过载时 total/wall 里大半是 503，会被误读成"吞吐涨了"
        "ok_qps": ok / wall,
        "min": latencies[0] if latencies else 0.0,
        "p50": _percentile(latencies, 50),
        "p95": _percentile(latencies, 95),
        "p99": _percentile(latencies, 99),
        "max": latencies[-1] if latencies else 0.0,
        "ok_min": ok_latencies[0] if ok_latencies else 0.0,
        "ok_p50": _percentile(ok_latencies, 50),
        "ok_p95": _percentile(ok_latencies, 95),
        "ok_p99": _percentile(ok_latencies, 99),
        "ok_max": ok_latencies[-1] if ok_latencies else 0.0,
        "codes": codes,
        "samples": samples,
        "success_rate": (ok / total * 100.0) if total else 0.0,
    }


def _print_load(result):
    codes = " ".join(f"{code}={count}" for code, count in sorted(result["codes"].items()))
    print(f"\n=== 压测结果 · 并发 {result['concurrency']} · 时长 {result['duration']:.1f}s ===")
    print(f"请求 {result['total']} · 成功 {result['ok']} · 成功率 {result['success_rate']:.1f}%")
    print(f"请求率 {result['qps']:.2f}/s（含被拒）· 成功吞吐 {result['ok_qps']:.2f}/s")
    print(f"延迟(秒) min {result['min']:.2f} / P50 {result['p50']:.2f} / "
          f"P95 {result['p95']:.2f} / P99 {result['p99']:.2f} / max {result['max']:.2f}")
    if result["ok"] and result["ok"] != result["total"]:
        # 过载档位必看这一行：只有它是"用户真正感知到的识别耗时"
        print(f"成功请求延迟(秒) min {result['ok_min']:.2f} / P50 {result['ok_p50']:.2f} / "
              f"P95 {result['ok_p95']:.2f} / P99 {result['ok_p99']:.2f} / max {result['ok_max']:.2f}")
    print(f"状态码 {codes}")
    for code, body in sorted(result["samples"].items()):
        print(f"  --- 失败样本 {code} ---")
        for line in body.splitlines():
            print(f"  {line}")


def _probe_engine(url):
    """打印边车的真实状态。压测结果异常时，第一件要确认的就是「引擎是不是热的」。

    边车默认只监听 127.0.0.1，所以这里必须从本机回环探活，不能用对外 IP。
    """
    if not url:
        return None
    status, raw = _get(url.rstrip("/") + "/health")
    if status != 200:
        print(f"[警告] 边车 {url} 探活失败（HTTP {status}）：{raw[:200]}")
        print("       边车默认只绑 127.0.0.1，请在本机执行；确认进程在跑：./run.sh status")
        return None
    try:
        data = json.loads(raw)
    except ValueError:
        print(f"[警告] 边车 {url}/health 返回非 JSON：{raw[:200]}")
        return None
    print(f"边车状态 pid={data.get('pid')} ready={data.get('ready')} "
          f"infer={data.get('inferConcurrency')} mkldnn={data.get('mkldnn')} "
          f"langs={data.get('loadedLanguages')}")
    if not data.get("ready"):
        print("[警告] 边车 ready=false：模型还没加载完，现在压测量到的是冷启动，数据没有意义。")
    return data


def _probe_engines(base, spec):
    """打印边车每个进程的状态。

    压测前必须先确认「引擎是不是热的、有几个」——边车是多进程（一进程一端口），
    只探 8100 会漏掉「配了 4 个地址但只起来 1 个进程」这种静默降容。
    默认从 Java 的 /health.engineEndpoints 取实际在用的地址，也可以用 --engine-url 指定
    （逗号分隔）。
    """
    urls = []
    if spec in (None, "", "auto"):
        status, raw = _get(f"{base}/api/v1/ocr/health")
        if status == 200:
            try:
                urls = json.loads(raw).get("engineEndpoints") or []
            except ValueError:
                urls = []
        if not urls:
            urls = ["http://127.0.0.1:8100"]
        print(f"边车端点（取自 Java 配置）：{len(urls)} 个")
    else:
        urls = [u.strip().rstrip("/") for u in spec.split(",") if u.strip()]

    ready = 0
    for url in urls:
        data = _probe_engine(url)
        if data and data.get("ready"):
            ready += 1
    if ready != len(urls):
        print(f"[警告] 边车就绪 {ready}/{len(urls)} 个进程 —— 少于配置数，"
              f"说明有进程没起来或还在加载，压测数据会失真；用 ./run.sh status 逐个看。")
    else:
        print(f"边车就绪 {ready}/{len(urls)} 个进程")
    return ready, len(urls)


def _run_load(base, args):
    print(f"压测目标 {base} · 文件 {os.path.basename(args.file)} · docType={args.doc_type}")
    _probe_engines(base, args.engine_url)
    print("提示：QPS 不再上涨、P99 开始陡增的那个并发值就是拐点，"
          "把 ocr.engine.max-in-flight 设成拐点附近（不要设到拐点之后）。")

    if args.sweep:
        levels = [level for level in (1, 2, 4, 8, 16, 32) if level <= max(1, args.sweep_max)]
        print(f"\n扫描并发 {levels}，每档 {args.sweep:.0f}s")
        results = []
        for level in levels:
            args.concurrency = level
            args.duration = args.sweep
            result = _load_once(base, args, None)
            _print_load(result)
            results.append(result)
        print("\n=== 汇总 ===")
        # 只看「成功吞吐」和「成功 P50」：过载档位的请求率会被 503 灌高，延迟分位会被 503 拉低，
        # 两列都容易误读成"又快了"。
        print(f"{'并发':>6} {'成功QPS':>9} {'成功P50':>9} {'成功P95':>9} {'成功率':>8} {'503率':>8}")
        for result in results:
            rejected = result["codes"].get(503, 0)
            reject_rate = (rejected / result["total"] * 100.0) if result["total"] else 0.0
            ok_p50 = result["ok_p50"] if result["ok"] else 0.0
            ok_p95 = result["ok_p95"] if result["ok"] else 0.0
            print(f"{result['concurrency']:>6} {result['ok_qps']:>9.2f} {ok_p50:>9.2f} "
                  f"{ok_p95:>9.2f} {result['success_rate']:>7.1f}% {reject_rate:>7.1f}%")
        return

    _print_load(_load_once(base, args, None))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("file", nargs="?", default=None, help="要识别的图片/PDF（必填，样例已移除）")
    ap.add_argument("--base-url", default=DEFAULT_BASE)
    ap.add_argument("--doc-type", default="business_license")
    ap.add_argument("--all", action="store_true", help="额外测 /batch 与 /tasks")
    ap.add_argument("-c", "--concurrency", type=int, default=0,
                    help="压测并发数；给出该参数即只跑压测（不跑单次用例）")
    ap.add_argument("-d", "--duration", type=float, default=30.0, help="压测每档持续秒数，默认 30")
    ap.add_argument("--sweep", type=float, default=0,
                    help="按 1/2/4/8/16/32 逐档扫描，参数值是每档秒数")
    ap.add_argument("--sweep-max", type=int, default=32, help="扫描的最高并发，默认 32")
    ap.add_argument("--respect-rate-limit", action="store_true",
                    help="压测时不按线程分散 X-Api-Key（默认分散，避免 20 QPS 单桶限流干扰）")
    ap.add_argument("--engine-url", default="auto",
                    help="边车地址，逗号分隔可给多个；默认 auto = 取 Java /health.engineEndpoints；"
                         "传空字符串跳过探活")
    args = ap.parse_args()

    if not args.file or not os.path.exists(args.file):
        print("用法: python-engine\\.venv\\Scripts\\python.exe api-test.py 你的图片.jpg [--doc-type business_license] [--all]")
        print("     并发压测: ... api-test.py 你的图片.jpg -c 8 -d 30   或   --sweep 20")
        print("样例图片已移除，请传入你自己的图片路径。")
        sys.exit(2)

    base = args.base_url.rstrip("/")

    status, raw = _get(f"{base}/api/v1/ocr/health")
    _print("GET /health", status, raw)

    if args.sweep or args.concurrency > 0:
        if args.sweep:
            args.concurrency = 32
        _run_load(base, args)
        print("\n完成。")
        return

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
