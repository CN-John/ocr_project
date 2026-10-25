#!/usr/bin/env python3
"""探针：Paddle 3.3.1 上 PP-OCRv6 + oneDNN(mkldnn) 到底还能不能开。

背景（2026-10-25 实测，Xeon Gold 5115 / 无 GPU / Paddle 3.3.1 + PaddleOCR 3.7.0）：
  enable_mkldnn=True 必然抛
    ConvertPirAttribute2RuntimeAttribute not support [pir::ArrayAttribute<pir::DoubleAttribute>]
  在 **Paddle 3.3.1** 里 PIR 已经是唯一 IR：
    - Config.enable_new_ir(False)      -> 空操作，报错一字不差（PIR 仍生效）
    - Config.enable_new_executor(False) -> predictor 注册表里找不到 memory_optimize_pass，直接崩
  也就是说这不是"参数没调对"，而是 oneDNN kernel 侧对 PP-OCRv6 里某个算子属性
  （ArrayAttribute<DoubleAttribute>，典型来源是 fc 的 Scale_in/Scale_weights）没有实现转换器。

本探针只试最后一个开关：全局 FLAGS_enable_pir_api=0（退回老 ProgramDesc IR）。
  - 若报 "flag 'FLAGS_enable_pir_api' is not found" —— 该 flag 在本版本已被删除，
    oneDNN 路线彻底关闭，别再花时间，改走「加机器」或「Paddle2ONNX → ONNX Runtime」。
  - 若 mkldnn 跑通 —— 记下耗时并逐行比对文本，再做集成。

用法：
  cd /app/ocr/python-engine
  .venv/bin/python tools/probe_pir0.py --image /tmp/crop.png --out /tmp/pir0_mk1.txt

输出文件格式为 "序号<TAB>文本"，与 /tmp/rec_off.txt 同构，可直接 diff。
"""

import argparse
import os
import sys
import time
import traceback

# 必须在 import paddle / paddleocr 之前设置才可能生效
os.environ.setdefault("FLAGS_enable_pir_api", "0")
os.environ.setdefault("OMP_NUM_THREADS", "2")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--image", required=True, help="单张测试图（推荐用之前限宽实验的同一张证书页）")
    ap.add_argument("--out", default="/tmp/pir0_mk1.txt", help="识别文本输出路径")
    ap.add_argument("--threads", type=int, default=2, help="cpu_threads，与线上一致用 2")
    args = ap.parse_args()

    import numpy as np
    import paddle

    print("paddle", paddle.__version__)

    # 1) flag 是否还存在
    try:
        pir = paddle.get_flags(["FLAGS_enable_pir_api"])["FLAGS_enable_pir_api"]
        print("FLAGS_enable_pir_api =", pir)
    except Exception as exc:  # noqa: BLE001
        print("FLAGS_enable_pir_api 不存在（本版本已删除老 IR）:", exc)
        print("结论：命令级开关已全部用尽，oneDNN 在本机本版本不可用。")
        return 2

    from paddleocr import PaddleOCR

    kwargs = dict(
        lang="ch",
        use_doc_orientation_classify=False,
        use_doc_unwarping=False,
        use_textline_orientation=False,
        enable_mkldnn=True,          # 本次要验证的就是这个
        text_recognition_batch_size=1,
        cpu_threads=args.threads,
        text_det_limit_side_len=960,
        text_det_limit_type="max",
    )

    t0 = time.time()
    try:
        ocr = PaddleOCR(**kwargs)
        print(f"建模 {time.time() - t0:.2f}s")
    except Exception as exc:  # noqa: BLE001
        print("FAILED (建模阶段)", type(exc).__name__, str(exc)[:400])
        traceback.print_exc()
        return 1

    t0 = time.time()
    try:
        results = list(ocr.predict(args.image) or [])
    except Exception as exc:  # noqa: BLE001
        print("FAILED (推理阶段)", type(exc).__name__, str(exc)[:400])
        traceback.print_exc()
        return 1
    elapsed = time.time() - t0

    texts = []
    for res in results:
        data = getattr(res, "json", None)
        payload = data.get("res", data) if isinstance(data, dict) else {}
        for item in payload.get("rec_texts") or []:
            texts.append(str(item).replace("\t", " ").replace("\n", " "))

    with open(args.out, "w", encoding="utf-8") as fp:
        for i, line in enumerate(texts):
            fp.write(f"{i}\t{line}\n")

    print(f"mkldnn=1 可用  {elapsed:.2f}s  {len(texts)} 行 -> {args.out}")
    print(f"对比基线:  diff <(cat /tmp/rec_off.txt) {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
