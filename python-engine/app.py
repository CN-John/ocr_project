"""
PaddleOCR 边车服务：Java 平台通过 HTTP 调用本服务，引擎与 JVM 解耦。

启动：
    uvicorn app:app --host 0.0.0.0 --port 8100

可选环境变量：
    OCR_LANG=ch         默认语言
    OCR_ENABLE_MKLDNN=0 是否启用 oneDNN 加速。默认关闭：Windows 与部分 Linux CPU
                        （实测 Xeon Gold 5115）在 Paddle 3.x 的 PIR + oneDNN 组合下会抛
                        ConvertPirAttribute2RuntimeAttribute 导致整机 500。
                        开启后若命中该缺陷，服务会自动关掉 oneDNN 重建引擎并重试一次。
    OCR_ENABLE_TABLE=0  是否启用 PP-StructureV3 表格识别（首次使用会下载模型）
    OCR_ENABLE_SEAL=0   是否启用 PP-StructureV3 印章通道（仅 structure / both 策略需要）。
                       color 策略默认就可用，不需要打开本开关——印章是否识别由请求里的
                       enableSeal（Java 侧按 docType 决定）控制。
    OCR_SEAL_LIGHT=0  印章识别内存优化模式（机器内存紧张时设 1）：
                       用轻量 PP-OCRv6_medium 替换默认的 server 级大模型，
                       并关闭公式/图表/区域识别，显著降低内存占用。
                       识别精度略有下降，仅用于内存不足（如 OOM / Connection reset）时。
    OCR_NO_SEAL_WARMUP=0  设 1 时启动【不】预热 PP-StructureV3（印章/表格）模型，
                       只预热基础 OCR，run.bat 几秒即可就绪；印章模型推迟到
                       首个印章/表格请求时再加载（在 Java 侧读超时内完成）。
                       用于内存紧张、启动预热阶段就被 OOM 杀掉的应急场景。
    OCR_SEAL_STRATEGY=color  印章识别策略：
                       color     —— 默认。红框定位 + 去黑留红 + 极坐标展开 + 通用 OCR，
                                    不依赖版面模型，速度快、内存小，适合中文红章。
                       structure —— 走 PP-StructureV3 的 seal_res_list（老逻辑）。
                       both      —— 先 color，结果为空再退回 structure。
    OCR_SEAL_MAX_CANDIDATES=3  单页最多处理几个印章候选区域（控制耗时）

说明：表格依赖 PP-StructureV3，模型体积较大，默认关闭；开启后按需懒加载。
      印章默认走 color 策略，只用已加载的通用 OCR 模型，不额外占用内存。
"""
import base64
import io
import logging
import math
import os
import threading
import time
from contextlib import asynccontextmanager, contextmanager
from html.parser import HTMLParser
from typing import Any, Dict, List, Optional

import cv2
import numpy as np
from fastapi import FastAPI, HTTPException
from PIL import Image
from pydantic import BaseModel

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
logger = logging.getLogger("ocr-engine")

DEFAULT_LANG = os.getenv("OCR_LANG", "ch")
# Paddle 3.x 开启 oneDNN 后，Windows 与部分 Linux CPU 会抛
# NotImplementedError: ConvertPirAttribute2RuntimeAttribute not support ...
# 默认关闭；确认本机 CPU 没问题再设 OCR_ENABLE_MKLDNN=1 换性能（命中缺陷会自动降级）。
ENABLE_MKLDNN = os.getenv("OCR_ENABLE_MKLDNN", "0").lower() in ("1", "true", "yes")
ENABLE_TABLE = os.getenv("OCR_ENABLE_TABLE", "0").lower() in ("1", "true", "yes")
ENABLE_SEAL = os.getenv("OCR_ENABLE_SEAL", "0").lower() in ("1", "true", "yes")
# 印章识别内存优化模式：内存不足（OOM / Connection reset）时打开，用轻量模型替换 server 级大模型
SEAL_LIGHT = os.getenv("OCR_SEAL_LIGHT", "0").lower() in ("1", "true", "yes")
# 启动不预热 PP-StructureV3（印章/表格）模型，避免预热阶段被 OOM 杀掉；首个请求时再懒加载
NO_SEAL_WARMUP = os.getenv("OCR_NO_SEAL_WARMUP", "0").lower() in ("1", "true", "yes")
# 印章识别策略：color（默认，不依赖印章模型）/ model / structure / both
SEAL_STRATEGY = os.getenv("OCR_SEAL_STRATEGY", "color").lower()
# model 策略使用的印章文字检测模型。server 版精度高（109MB），mobile 版轻（约 6MB）
SEAL_MODEL_DET = os.getenv("OCR_SEAL_MODEL_DET", "PP-OCRv4_server_seal_det")
# 送模型前的检测边长上限。裁剪出来的印章图本身不大，用 max 类型避免被放大到 736 白耗算力
SEAL_MODEL_DET_LIMIT = int(os.getenv("OCR_SEAL_MODEL_DET_LIMIT", "960"))
# 单页最多处理几个印章候选区域，控制耗时
SEAL_MAX_CANDIDATES = max(1, int(os.getenv("OCR_SEAL_MAX_CANDIDATES", "3")))
# 文本检测的边长上限（0 = 不限制，按原图分辨率检测）。
# 无 oneDNN 的 Windows CPU 上检测耗时随像素线性增长：实测一张 2339x1653 的 200 DPI 证书页
# 不限制需 ~165s，限制到 960 仅 ~90s，且小字并未丢失。密集小字文档可调大到 1280/1600。
DET_LIMIT = int(os.getenv("OCR_DET_LIMIT", "960"))
# 单次送进 rec 模型的行数。默认 1，不要随意调大：
# PaddleOCR 内置默认走多行批处理，批内按最长行 padding，短行全是无效算力。
# 实测 45 行的营业执照（Xeon Gold 5115，无 oneDNN）：批 8 要 26.1s，批 1 只要 13.7s —— 批处理在这里是负优化。
# 另一个试过并**放弃**的优化：限制 rec 输入宽度（paddlex 按「行宽/行高」铺开，最长可到 3200）。
# 只压宽行、窄行逐像素不变的做法实测：上限 320 省 28% 但丢字——「证照编号 14000000202007290093」
# 被认成「1000207290093」、整条 URL 被吞；上限 640 省 13% 表面上 45 行零差异，但同一行 URL 在
# 压缩更轻的 800 下反而出错（bttp→btp），说明长数字/URL 这类行贴着模型决策边界，任何重采样都可能翻转。
# 收益 13% 换静默错字不划算，因此不提供该开关；要提速请走「降线程+加进程」或加机器。
REC_BATCH = max(1, int(os.getenv("OCR_REC_BATCH", "1") or "1"))
# 识别（rec）模型名。空 = 按 lang / ocr_version 自动选（当前为 PP-OCRv6_medium_rec）。
# 同一张图实测：medium 13.7s / small 9.1s / tiny 6.5s，但 small、tiny 的中文小字精度会下降，
# 换之前必须用真实样本把识别文本逐行比对过（尤其统一社会信用代码、金额这类数字字段）。
# 注意：一旦指定模型名，lang 与 ocr_version 会被 PaddleOCR 忽略。
REC_MODEL = os.getenv("OCR_REC_MODEL", "").strip()
# 单请求的算子线程数，这是**唯一真正生效**的推理并行开关。
# paddlex 的 paddle_static runner 会调用 set_cpu_math_library_num_threads(cpu_threads) 覆盖它，
# 默认值就是 10；OMP_NUM_THREADS 对推理无效（实测设 1 和设 8 都是 13.7s，因为都被这里盖掉了）。
# 多进程部署时 进程数 × 本值 不要超过物理核数，否则各进程互相抢核，总吞吐反而下降。
CPU_THREADS = max(1, int(os.getenv("OCR_CPU_THREADS", "10") or "10"))
# 单进程内的推理并发。Paddle 的 predictor 不是线程安全的，同一进程里必须串行推理，
# 否则轻则文字错乱、重则进程崩溃。想提高单机吞吐请加进程（OCR_WORKERS），不要调大这个数。
INFER_CONCURRENCY = max(1, int(os.getenv("OCR_INFER_CONCURRENCY", "1") or "1"))
# 拿不到推理槽位时最多等多久（秒）。超时直接 503，避免请求一直挂着把上游读超时。
# 60s 而不是 120s：实测单张 6s 时，120s 的排队上限会让调用方 P50 直接卡在 122s。
INFER_QUEUE_TIMEOUT = float(os.getenv("OCR_INFER_TIMEOUT", "60") or "60")

@asynccontextmanager
async def lifespan(_: FastAPI):
    # 启动时就把默认语言模型加载好并预热一次，避免首个请求替服务承担模型加载耗时
    # （否则服务“已启动”但模型未就绪，首次请求极易超过上游 Java 的 read-timeout 而 500）。
    logger.info("启动时预加载 PaddleOCR 模型 lang=%s ...", DEFAULT_LANG)
    get_ocr(DEFAULT_LANG)
    try:
        dummy = np.zeros((64, 64, 3), dtype=np.uint8)
        predict_with_fallback(lambda: get_ocr(DEFAULT_LANG).predict(dummy))
        logger.info("PaddleOCR 模型预热完成，服务就绪（mkldnn=%s）", mkldnn_enabled())
    except Exception as exc:  # noqa: BLE001
        logger.warning("模型预热失败（可忽略，首次真实请求时再加载）: %s", exc)

    # 印章/表格依赖 PP-StructureV3，模型较重；启用时一并预热，
    # 避免首个印章/表格请求才承担加载耗时（与上文冷启动超时同理）。
    # 印章走 color 策略时不需要 PP-StructureV3，只有表格或 structure 策略才预热。
    # 内存紧张、预热阶段就被 OOM 杀掉时，设 OCR_NO_SEAL_WARMUP=1 跳过本段，
    # 改由首个印章/表格请求懒加载（在 Java 侧读超时内完成）。
    need_structure = ENABLE_TABLE or (ENABLE_SEAL and SEAL_STRATEGY in ("structure", "both"))
    if need_structure and not NO_SEAL_WARMUP:
        try:
            logger.info("启动时预加载 PP-StructureV3 (seal=%s table=%s light=%s) ...", ENABLE_SEAL, ENABLE_TABLE, SEAL_LIGHT)
            get_structure(DEFAULT_LANG)
            logger.info("PP-StructureV3 模型预热完成")
        except Exception as exc:  # noqa: BLE001
            logger.warning("PP-StructureV3 预热失败（可忽略，首次请求时再加载）: %s", exc)

    # 印章模型策略只需印章检测 + 通用识别两个模型，加载很快，同样提前热好
    if SEAL_STRATEGY in ("model", "both") and not NO_SEAL_WARMUP:
        try:
            logger.info("启动时预加载印章模型 det=%s ...", SEAL_MODEL_DET)
            get_seal_model(DEFAULT_LANG)
            logger.info("印章模型预热完成")
        except Exception as exc:  # noqa: BLE001
            logger.warning("印章模型预热失败（可忽略，首次请求时再加载）: %s", exc)
    yield


app = FastAPI(title="ocr-engine", version="1.0.0", lifespan=lifespan)

_lock = threading.Lock()
# 推理槽位：每个进程内同时只允许 INFER_CONCURRENCY 个请求进入推理区。
# FastAPI 的同步端点跑在 40 线程的线程池里，没有这层闸门时最多 40 个线程会同时调用
# 同一个 PaddleOCR 实例 —— 这才是并发下最危险的地方（不是慢，是结果错/进程崩）。
_request_gate = threading.BoundedSemaphore(INFER_CONCURRENCY)
_ocr_engines: Dict[str, Any] = {}
_structure_pipes: Dict[str, Any] = {}
_seal_model_pipes: Dict[str, Any] = {}

# 运行期降级开关：Paddle 3.x 在部分 CPU（如 Xeon Gold 5115）上开启 oneDNN 后，
# 首次推理直接抛 NotImplementedError: ConvertPirAttribute2RuntimeAttribute not support
# [pir::ArrayAttribute<pir::DoubleAttribute>]。命中后自动关掉 oneDNN、重建引擎并重试一次，
# 否则整台机器上所有请求都会 500。
PIR_MKLDNN_MARKER = "ConvertPirAttribute2RuntimeAttribute"
_mkldnn_disabled = False


def mkldnn_enabled() -> bool:
    """当前是否启用 oneDNN：既要环境变量打开，又要没在运行期被降级关掉。"""
    return ENABLE_MKLDNN and not _mkldnn_disabled


def _disable_mkldnn(reason: str) -> None:
    """关掉 oneDNN 并清空已加载引擎，使下一次调用按 enable_mkldnn=False 重建。"""
    global _mkldnn_disabled
    with _lock:
        if _mkldnn_disabled:
            return
        _mkldnn_disabled = True
        _ocr_engines.clear()
        _structure_pipes.clear()
        _seal_model_pipes.clear()
        logger.error("检测到 oneDNN 兼容性问题，已自动关闭 oneDNN 并重建引擎（本次请求会重新加载模型）: %s", reason)


def predict_with_fallback(call):
    """执行一次推理；若命中 PIR + oneDNN 缺陷，降级重试一次。"""
    try:
        return call()
    except Exception as exc:  # noqa: BLE001
        if _mkldnn_disabled or PIR_MKLDNN_MARKER not in str(exc):
            raise
        _disable_mkldnn(str(exc)[:300])
        return call()


@contextmanager
def inference_slot():
    """领取本进程的推理槽位，整个请求期间独占（解码、推理、印章/表格都在里面）。

    没抢到槽位就排队等 INFER_QUEUE_TIMEOUT 秒，仍然等不到则 503：
    宁可让调用方立刻拿到明确错误，也不要把 HTTP 请求一直挂着。
    """
    acquired = _request_gate.acquire(timeout=INFER_QUEUE_TIMEOUT)
    if not acquired:
        raise HTTPException(status_code=503,
                            detail=f"识别引擎繁忙：进程内推理并发已达 {INFER_CONCURRENCY}，"
                                   f"排队 {INFER_QUEUE_TIMEOUT:.0f}s 仍无空位，请稍后重试")
    try:
        yield
    finally:
        _request_gate.release()



class OcrRequest(BaseModel):
    image: str
    mimeType: Optional[str] = None
    pageNo: int = 1
    sourceName: Optional[str] = None
    language: str = DEFAULT_LANG
    returnBoxes: bool = True
    enableTable: bool = False
    enableSeal: bool = False
    minConfidence: float = 0.0


def decode_image(value: str) -> np.ndarray:
    try:
        raw = base64.b64decode(value)
        image = Image.open(io.BytesIO(raw)).convert("RGB")
        return np.array(image)
    except Exception as exc:  # noqa: BLE001
        raise HTTPException(status_code=400, detail=f"图片解码失败: {exc}") from exc


def get_ocr(language: str):
    if language not in _ocr_engines:
        with _lock:
            if language not in _ocr_engines:
                from paddleocr import PaddleOCR

                logger.info("初始化 PaddleOCR 模型 lang=%s mkldnn=%s det_limit=%s rec_batch=%s rec=%s thr=%s",
                            language, mkldnn_enabled(), DET_LIMIT, REC_BATCH, REC_MODEL or "auto", CPU_THREADS)
                kwargs: Dict[str, Any] = dict(
                    lang=language,
                    use_doc_orientation_classify=False,
                    use_doc_unwarping=False,
                    use_textline_orientation=False,
                    enable_mkldnn=mkldnn_enabled(),
                    # rec 批内 padding 在无 oneDNN 的 CPU 上是负优化，默认 1（见 REC_BATCH 注释）
                    text_recognition_batch_size=REC_BATCH,
                    cpu_threads=CPU_THREADS,
                )
                if REC_MODEL:
                    # 指定模型名后 PaddleOCR 会忽略 lang/ocr_version，这里显式提示，避免换语言时静默失效
                    logger.warning("已指定 rec 模型 %s，lang=%s 将被忽略；如需多语言请清空 OCR_REC_MODEL",
                                   REC_MODEL, language)
                    kwargs["text_recognition_model_name"] = REC_MODEL
                if DET_LIMIT > 0:
                    kwargs.update(text_det_limit_side_len=DET_LIMIT, text_det_limit_type="max")
                _ocr_engines[language] = PaddleOCR(**kwargs)
    return _ocr_engines[language]


def get_structure(language: str):
    key = f"{language}-{'seal' if ENABLE_SEAL else 'plain'}"
    if key not in _structure_pipes:
        with _lock:
            if key not in _structure_pipes:
                from paddleocr import PPStructureV3

                logger.info("初始化 PP-StructureV3 lang=%s seal=%s mkldnn=%s light=%s", language, ENABLE_SEAL, mkldnn_enabled(), SEAL_LIGHT)
                kwargs: Dict[str, Any] = dict(
                    lang=language,
                    use_doc_orientation_classify=False,
                    use_doc_unwarping=False,
                    use_table_recognition=ENABLE_TABLE,
                    use_seal_recognition=ENABLE_SEAL,
                    enable_mkldnn=mkldnn_enabled(),
                )
                if SEAL_LIGHT:
                    # 内存优化：用轻量 PP-OCRv6_medium 替换默认的 server 级大模型，
                    # 并关闭与印章无关的公式/图表/区域识别，避免 OOM。
                    kwargs.update(
                        use_textline_orientation=False,
                        use_chart_recognition=False,
                        use_region_detection=False,
                        use_formula_recognition=False,
                        text_detection_model_name="PP-OCRv6_medium_det",
                        text_recognition_model_name="PP-OCRv6_medium_rec",
                        seal_text_recognition_model_name="PP-OCRv6_medium_rec",
                    )
                _structure_pipes[key] = PPStructureV3(**kwargs)
    return _structure_pipes[key]


def unwrap(result: Any) -> Dict[str, Any]:
    """兼容 PaddleOCR 3.x 的 Result 对象与 2.x 的 list 结构。"""
    data = result
    if hasattr(result, "json"):
        try:
            data = result.json
        except Exception:  # noqa: BLE001
            data = getattr(result, "res", {})
    while isinstance(data, dict) and "res" in data and isinstance(data["res"], dict):
        data = data["res"]
    return data if isinstance(data, dict) else {}


def box_of(value: Any) -> List[int]:
    if value is None:
        return [0, 0, 0, 0]
    if hasattr(value, "tolist"):
        value = value.tolist()
    if not isinstance(value, (list, tuple)) or len(value) == 0:
        return [0, 0, 0, 0]
    if len(value) == 4 and all(isinstance(v, (int, float)) for v in value):
        return [int(round(v)) for v in value]
    xs: List[float] = []
    ys: List[float] = []
    for point in value:
        if hasattr(point, "tolist"):
            point = point.tolist()
        if isinstance(point, (list, tuple)) and len(point) >= 2:
            xs.append(float(point[0]))
            ys.append(float(point[1]))
    if not xs:
        return [0, 0, 0, 0]
    return [int(min(xs)), int(min(ys)), int(max(xs)), int(max(ys))]


def _red_mask(image_rgb: np.ndarray, strong: bool = True) -> np.ndarray:
    """提取红色像素（印章主体）。strong=True 用于候选定位，阈值更严；
    否则用于裁剪切图去杂，阈值放宽以保留淡红边缘。"""
    diff = 40 if strong else 20
    floor = 110 if strong else 90
    blue, green, red = cv2.split(cv2.cvtColor(image_rgb, cv2.COLOR_RGB2BGR))
    red_i = red.astype(np.int16)
    mask = ((red_i - green.astype(np.int16) > diff)
            & (red_i - blue.astype(np.int16) > diff)
            & (red > floor))
    return mask


def _ink_fill(patch_rgb: np.ndarray) -> float:
    """印章框内切椭圆中的红色像素占比。

    真印章是“空心”的：外圈细边框 + 环形文字 + 内圈，占比通常 0.2~0.55；
    而印刷出来的圆形 Logo / 徽标多半是实心图案，占比常在 0.7 以上，据此排除误检。
    """
    mask = _red_mask(patch_rgb, strong=False)
    height, width = mask.shape[:2]
    grid_y, grid_x = np.mgrid[0:height, 0:width]
    radius_x, radius_y = max(width / 2.0, 1.0), max(height / 2.0, 1.0)
    ellipse = (((grid_x - width / 2.0) / radius_x) ** 2
               + ((grid_y - height / 2.0) / radius_y) ** 2) <= 1.0
    if not ellipse.any():
        return 0.0
    return float(mask[ellipse].mean())


def find_seal_candidates(image_rgb: np.ndarray, relaxed: bool = False) -> List[tuple]:
    """在整页图上用红色连通域定位印章候选框，返回 [(x, y, w, h, area), ...]，按面积降序。

    relaxed=True 时放宽红色阈值和面积下限，用于淡色印章（如扫描件上的浅红章、
    被表格线压住的骑缝章）——首轮严格模式无结果时才会启用。
    """
    height, width = image_rgb.shape[:2]
    mask = _red_mask(image_rgb, strong=not relaxed).astype(np.uint8) * 255
    # 闭运算核要足够大才能把印章外圈断裂的红线连成一整块：
    # 淡色扫描章的上下半圆之间常有断口，核偏小会把一枚章拆成两条，长宽比超标后被丢弃。
    # 核大小随图片尺寸缩放，并限幅，避免小图粘连、大图拖慢。
    kernel = int(max(5, min(21, round(min(height, width) / 180.0))))
    mask = cv2.morphologyEx(mask, cv2.MORPH_CLOSE, np.ones((kernel, kernel), np.uint8))
    mask = cv2.morphologyEx(mask, cv2.MORPH_OPEN, np.ones((3, 3), np.uint8))
    total, _labels, stats, _centroids = cv2.connectedComponentsWithStats(mask, 8)

    min_area = max(2000.0, (0.0006 if relaxed else 0.0012) * width * height)
    min_side = max(140.0 if relaxed else 50.0, 0.018 * min(height, width))
    max_side = 0.6 * min(height, width)
    found: List[tuple] = []
    for index in range(1, total):
        x, y, w, h, area = (int(v) for v in stats[index])
        if area < min_area or min(w, h) < min_side or max(w, h) > max_side:
            continue
        ratio = w / float(h)
        if not 0.6 <= ratio <= 1.65:  # 圆章/椭圆章，排除长条红字
            continue
        found.append((x, y, w, h, area))
    found.sort(key=lambda item: -item[4])
    return found[:SEAL_MAX_CANDIDATES]


def _unwrap_ring(seal_rgb: np.ndarray, inner_ratio: float = 0.55,
                 outer_ratio: float = 0.96) -> np.ndarray:
    """极坐标展开：把环形排版的弧形文字拉成水平长条，并做镜像校正。"""
    height, width = seal_rgb.shape[:2]
    center_x, center_y = width / 2.0, height / 2.0
    radius = min(width, height) / 2.0
    inner, outer = radius * inner_ratio, radius * outer_ratio
    out_w = int(min(2048, max(1024, 2 * math.pi * outer)))
    out_h = max(64, int(out_w * (outer - inner) / (2 * math.pi * outer)))
    theta = np.linspace(0, 2 * math.pi, out_w, endpoint=False)
    radii = np.linspace(outer, inner, out_h)
    grid_t, grid_r = np.meshgrid(theta, radii)
    map_x = (center_x + grid_r * np.cos(grid_t)).astype(np.float32)
    map_y = (center_y - grid_r * np.sin(grid_t)).astype(np.float32)
    strip = cv2.remap(seal_rgb, map_x, map_y, cv2.INTER_CUBIC,
                      borderMode=cv2.BORDER_CONSTANT, borderValue=(255, 255, 255))
    # 极坐标到直角的映射会镜像字形（例如 H3C TECHNOLOGIES 会左右反写），横向翻转校正
    return cv2.flip(strip, 1)


def _ocr_lines(engine: Any, patch: np.ndarray, min_score: float = 0.45) -> List[tuple]:
    lines: List[tuple] = []
    for res in engine.predict(patch) or []:
        data = unwrap(res)
        texts = data.get("rec_texts") or []
        scores = data.get("rec_scores") or []
        for index, text in enumerate(texts):
            text = (text or "").strip()
            score = float(scores[index]) if index < len(scores) else 0.0
            if text and score >= min_score:
                lines.append((text, score))
    return lines


def _ocr_lines_by_x(engine: Any, patch: np.ndarray, min_score: float = 0.45) -> List[tuple]:
    """识别并按横坐标排序——环形文字展开成条带后必须按位置拼接，不能依赖模型的输出顺序。"""
    items: List[tuple] = []
    for res in engine.predict(patch) or []:
        data = unwrap(res)
        texts = data.get("rec_texts") or []
        scores = data.get("rec_scores") or []
        boxes = data.get("rec_boxes")
        polys = data.get("rec_polys") or data.get("dt_polys") or []
        for index, text in enumerate(texts):
            text = (text or "").strip()
            score = float(scores[index]) if index < len(scores) else 0.0
            if not text or score < min_score:
                continue
            if boxes is not None and index < len(boxes):
                left = float(boxes[index][0])
            elif index < len(polys):
                left = float(np.min([point[0] for point in polys[index]]))
            else:
                left = 0.0
            items.append((left, index, text, score))
    items.sort(key=lambda item: (item[0], item[1]))
    return [(text, score) for _left, _index, text, score in items]


def _empty_run(flags: np.ndarray, min_ratio: float, max_ratio: float) -> Optional[tuple]:
    """在环形布尔数组里找最长的「空」段，返回 (右端下标, 长度)。

    长度不在 [min_ratio, max_ratio] 区间内视为无效：太短说明文字铺满一圈，
    太长说明这里根本没有成环的文字。
    """
    total = int(flags.size)
    best_len, best_end, run = 0, -1, 0
    for index in range(2 * total - 1):
        if flags[index % total]:
            run = 0
            continue
        run += 1
        if run > best_len:
            best_len, best_end = run, index + 1
    if best_end < 0 or best_len < total * min_ratio or best_len > total * max_ratio:
        return None
    return best_end % total, best_len


def _ring_gap(strip: np.ndarray) -> Optional[int]:
    """定位环形文字首尾之间的留白，返回留白右端列号（即文字读取起点）。

    印章文字沿弧线排列，起点与终点之间必然留一段空白。从该处切开，
    展开条带就是「从第一个字读到最后一个字」的自然顺序。
    文字铺满整圈（如英文长句章）时留白不明显，返回 None，调用方退回半圆分段。
    """
    mask = _red_mask(strip, strong=False)
    column = mask.sum(axis=0).astype(np.float32)
    peak = float(column.max())
    if peak > 0:
        # 平滑掉笔画起伏，避免把字与字之间的窄缝当成文字空缺
        smooth = cv2.blur(column.reshape(1, -1), (5, 1)).ravel()
        # 阈值取峰值的 20%：纸张纹理、淡墨噪点会填满真正的空缺，阈值偏低时永远找不到空白
        ink = (smooth > 0.20 * peak).astype(np.uint8).reshape(1, -1)
        ink = cv2.morphologyEx(ink, cv2.MORPH_CLOSE, np.ones((1, 9), np.uint8)).ravel()
        found = _empty_run(ink.astype(bool), 0.05, 0.60)
        if found is not None:
            end, best_len = found
            total = int(ink.size)
            # 切点取空缺里红色像素最少的一列：空缺边缘可能沾着半个残字，
            # 从最干净的位置切开才不会被残字带偏顺序
            gap_start = (end - best_len) % total
            candidates = [(gap_start + offset) % total for offset in range(best_len)]
            return min(candidates, key=lambda index: float(smooth[index]))
    # 整条看不到留白时，只看内圈半幅：公章常在留白处加印一串印章编码，
    # 这些数字位于外圈、字形很小，会把整条的留白切成碎段；内圈只有大字，
    # 留白因此连续可辨。行序是外圈→内圈，所以取下半幅。
    inner = mask[mask.shape[0] // 2:]
    if inner.shape[0] >= 8:
        inner_column = inner.sum(axis=0).astype(np.float32)
        # 注意 _empty_run 的约定：True 表示「有墨迹」，空段由 False 连成
        filled = inner_column >= max(2.0, 0.25 * inner.shape[0])
        found = _empty_run(filled, 0.08, 0.60)
        if found is not None:
            end, _length = found
            logger.info("整条未见留白，改用内圈定位切点 col=%d", end)
            return end
    return None


def _text_is_reliable(lines: List[tuple]) -> bool:
    """判定一个方向读出来的是不是“像样”的文字，用于二选一。"""
    if not lines:
        return False
    text = "".join(item[0] for item in lines)
    cjk = sum(1 for ch in text if "\u4e00" <= ch <= "\u9fff")
    latin = sum(1 for ch in text if ch.isascii() and ch.isalnum())
    best = max(item[1] for item in lines)
    return best >= 0.85 and (cjk >= 2 or latin >= 6)


def _read_seal_text(engine: Any, seal_rgb: np.ndarray) -> List[tuple]:
    """弧形文字识别。

    首选：把整圈展成一条水平长条，一次识别并按横坐标排序——只要起点落在
    文字序列的首或尾，语序就天然正确，不依赖切点精度。
    能找到文字首尾的空缺时，从空缺里最干净的一列切开；找不到（文字铺满
    整圈，或缺口被噪点填住）就先按展开原样识别，两种情况都读不出来才
    退回「上下半圆分段」。
    """
    strip = _unwrap_ring(seal_rgb)
    start = _ring_gap(strip)
    if start is not None:
        aligned = np.roll(strip, -start, axis=1)
        logger.info("环形展开 strip=%s 空缺切点=%d(%.0f%%)",
                    strip.shape, start, 100.0 * start / strip.shape[1])
        attempts = [aligned, cv2.rotate(aligned, cv2.ROTATE_180)]
    else:
        logger.info("环形展开 strip=%s 空缺不明显，先按原样整条识别", strip.shape)
        attempts = [strip, cv2.rotate(strip, cv2.ROTATE_180)]
    for candidate in attempts:
        lines = _ocr_lines_by_x(engine, candidate)
        logger.info("整条识别=%r", [text for text, _score in lines])
        if _text_is_reliable(lines):
            return lines
    logger.info("整条识别不可靠，退回半圆分段")
    middle = strip.shape[1] // 2
    # 印章文字从 9 点方向起、顺时针经顶部读到 3 点方向，对应展开图的右半段再到左半段；
    # 按「上半圆 → 下半圆」拼接，语序才和肉眼读章的顺序一致。
    halves = [strip[:, middle:], strip[:, :middle]]
    lines: List[tuple] = []
    for half in halves:
        direct = _ocr_lines(engine, half)
        if _text_is_reliable(direct):
            lines.extend(direct)
            continue
        flipped = _ocr_lines(engine, cv2.rotate(half, cv2.ROTATE_180))
        if sum(item[1] for item in flipped) > sum(item[1] for item in direct):
            lines.extend(flipped)
        else:
            lines.extend(direct)
    return lines


def _read_one_seal(engine: Any, image_rgb: np.ndarray, box: tuple) -> Optional[Dict[str, Any]]:
    """对单个候选框做印章文字识别，返回印章结果或 None（判定为非印章/不可读）。"""
    x, y, w, h = box
    height, width = image_rgb.shape[:2]
    # 用未加白边的原始框算红色占比，避免边距稀释影响判定
    fill = _ink_fill(image_rgb[y:y + h, x:x + w])
    if fill > 0.68:
        logger.info("跳过实心图案候选（非印章）box=(%d,%d,%d,%d) 红色占比=%.2f", x, y, w, h, fill)
        return None
    pad = int(max(w, h) * 0.06)
    patch = image_rgb[max(0, y - pad):min(height, y + h + pad),
                      max(0, x - pad):min(width, x + w + pad)]
    if patch.size == 0:
        return None
    # 只保留红色像素，黑色签名/打印文字一律抹白，避免污染印章文字识别
    mask = _red_mask(patch, strong=False)
    cleaned = np.full_like(patch, 255)
    cleaned[mask] = patch[mask]
    # 按红色像素的实际范围收紧并正方形化：展开时圆心和半径必须贴合章体，
    # 否则多出来的白边会让条带外圈全是空白，既干扰断口定位，也让字形被压扁。
    rows = np.where(mask.any(axis=1))[0]
    cols = np.where(mask.any(axis=0))[0]
    if rows.size == 0 or cols.size == 0:
        return None
    margin = max(2, int(max(w, h) * 0.03))
    top, bottom = max(0, int(rows[0]) - margin), min(patch.shape[0], int(rows[-1]) + 1 + margin)
    left, right = max(0, int(cols[0]) - margin), min(patch.shape[1], int(cols[-1]) + 1 + margin)
    body = cleaned[top:bottom, left:right]
    side_len = max(body.shape[0], body.shape[1])
    square = np.full((side_len, side_len, 3), 255, dtype=np.uint8)
    offset_y = (side_len - body.shape[0]) // 2
    offset_x = (side_len - body.shape[1]) // 2
    square[offset_y:offset_y + body.shape[0], offset_x:offset_x + body.shape[1]] = body
    cleaned = square
    # 印章太小时放大，保证展开后字符高度够 OCR 用
    side = min(cleaned.shape[:2])
    if side < 320:
        scale = 320.0 / side
        cleaned = cv2.resize(cleaned, None, fx=scale, fy=scale, interpolation=cv2.INTER_CUBIC)
    try:
        lines = _read_seal_text(engine, cleaned)
    except Exception as exc:  # noqa: BLE001
        logger.warning("印章文字识别失败 box=(%d,%d,%d,%d): %s", x, y, w, h, exc)
        return None
    if not lines:
        return None
    text = " ".join(item[0] for item in lines)
    confidence = sum(item[1] for item in lines) / len(lines)
    ratio = w / float(h)
    core = "".join(ch for ch in text if ch.isalnum())
    # 真印章至少有 2 个可读字符；单字结果（如红色标题被框住的“7”）视为误检
    if confidence < 0.7 or len(core) < 2:
        logger.info("印章候选已丢弃 box=(%d,%d,%d,%d) text=%r conf=%.3f",
                    x, y, w, h, text, confidence)
        return None
    # 圆形的按圆章处理；明显长条要有多字支撑，避免把红色标题行当椭圆章
    if not 0.72 <= ratio <= 1.45 and len(core) < 4:
        logger.info("印章候选长宽比异常已丢弃 box=(%d,%d,%d,%d) ratio=%.2f text=%r",
                    x, y, w, h, ratio, text)
        return None
    return {
        "text": text,
        "shape": "round" if 0.85 <= ratio <= 1.18 else "oval",
        "confidence": round(confidence, 4),
        "box": [x, y, x + w, y + h],
    }


def detect_seals_color(image_rgb: np.ndarray, language: str) -> List[Dict[str, Any]]:
    """基于颜色的印章检测 + 环形文字识别。

    不依赖版面模型：整页红色连通域定位 → 裁剪 → 去黑留红（抹掉手写签名等杂色）
    → 极坐标展开弧形文字 → 通用 OCR 分半圆识别。
    先用严格阈值，认不出印章时再用放宽阈值重试一次（覆盖淡色/扫描件印章）。
    """
    engine = get_ocr(language)
    for relaxed in (False, True):
        seals: List[Dict[str, Any]] = []
        for candidate in find_seal_candidates(image_rgb, relaxed=relaxed):
            seal = _read_one_seal(engine, image_rgb, candidate[:4])
            if seal is not None:
                seals.append(seal)
        if seals:
            return seals
        if not relaxed:
            logger.info("严格阈值未识别到印章，改用放宽阈值重试")
    return []


def get_seal_model(language: str):
    """官方印章识别管道：印章专用文字检测模型 + 通用文字识别模型。

    只加载检测和识别两个模型——版面分析（PP-DocLayout，数 GB）与文档预处理全部显式关掉。
    之前 PP-StructureV3 走不通就是因为默认会把版面模型一并拉起来，跟印章本身无关。
    """
    if language not in _seal_model_pipes:
        with _lock:
            if language not in _seal_model_pipes:
                from paddleocr import SealRecognition

                logger.info("初始化印章模型管道 lang=%s det=%s mkldnn=%s",
                            language, SEAL_MODEL_DET, mkldnn_enabled())
                _seal_model_pipes[language] = SealRecognition(
                    use_doc_orientation_classify=False,
                    use_doc_unwarping=False,
                    use_layout_detection=False,
                    seal_text_detection_model_name=SEAL_MODEL_DET,
                    text_recognition_model_name="PP-OCRv6_medium_rec",
                    enable_mkldnn=mkldnn_enabled(),
                )
    return _seal_model_pipes[language]


def _order_seal_words(items: List[tuple]) -> List[tuple]:
    """按极角从正左方顺时针排序，还原印章上弧/下弧的阅读顺序。

    items 元素为 (angle, text, score, box)。印章文字沿圆弧排列，按 x 排序会得到
    左-右-中的错乱结果（弧顶的 x 最大），只能按以章心为原点的极角排。
    """
    return sorted(items, key=lambda item: item[0], reverse=True)


def _seal_text_by_model(pipe: Any, patch: np.ndarray, origin_x: int, origin_y: int):
    """对单枚印章裁剪图跑模型，返回 (文本, 平均置信度, 字数) 或 None。"""
    height, width = patch.shape[:2]
    if height < 8 or width < 8:
        return None
    results = list(pipe.predict(
        patch,
        use_layout_detection=False,
        seal_det_limit_side_len=SEAL_MODEL_DET_LIMIT,
        seal_det_limit_type="max",
    ))
    cx, cy = width / 2.0, height / 2.0
    items: List[tuple] = []
    for result in results:
        data = unwrap(result)
        for region in data.get("seal_res_list") or []:
            texts = region.get("rec_texts") or []
            scores = region.get("rec_scores") or []
            boxes = region.get("rec_boxes") or []
            for text, score, box in zip(texts, scores, boxes):
                if not text or len(box) < 4:
                    continue
                x1, y1, x2, y2 = (float(v) for v in box[:4])
                angle = math.degrees(math.atan2(cy - (y1 + y2) / 2.0, (x1 + x2) / 2.0 - cx))
                items.append((angle, text, float(score),
                              (int(x1) + origin_x, int(y1) + origin_y,
                               int(x2) + origin_x, int(y2) + origin_y)))
    if not items:
        return None
    items = _order_seal_words(items)
    joined = "".join(item[1] for item in items)
    confidence = sum(item[2] for item in items) / len(items)
    return joined, confidence, len(items)


def detect_seals_model(image_rgb: np.ndarray, language: str) -> List[Dict[str, Any]]:
    """用官方印章专用模型识别印章文字。

    与 color 策略的分工：红色连通域只负责**粗定位**（快、稳、不依赖模型），
    "哪些是印章文字、弧线文字怎么排"交给 PP-OCRv4_server_seal_det。
    这样就去掉了自研里最脆弱的三段——极坐标展开、断口切点、镜像翻转。
    """
    pipe = get_seal_model(language)
    height, width = image_rgb.shape[:2]
    for relaxed in (False, True):
        seals: List[Dict[str, Any]] = []
        for candidate in find_seal_candidates(image_rgb, relaxed=relaxed)[:SEAL_MAX_CANDIDATES]:
            x, y, w, h = (int(v) for v in candidate[:4])
            if w <= 0 or h <= 0:
                continue
            fill = _ink_fill(image_rgb[y:y + h, x:x + w])
            if fill > 0.68:
                logger.info("跳过实心图案候选（非印章）box=(%d,%d,%d,%d) 红色占比=%.2f", x, y, w, h, fill)
                continue
            pad = int(max(w, h) * 0.08)
            x1, y1 = max(0, x - pad), max(0, y - pad)
            x2, y2 = min(width, x + w + pad), min(height, y + h + pad)
            patch = image_rgb[y1:y2, x1:x2]
            if patch.size == 0:
                continue
            # 去黑留红：黑色签名和正文打印字一律抹白，只把红色弧线喂给模型
            mask = _red_mask(patch, strong=False)
            cleaned = np.full_like(patch, 255)
            cleaned[mask] = patch[mask]
            try:
                parsed = _seal_text_by_model(pipe, cleaned, x1, y1)
            except Exception as exc:  # noqa: BLE001
                logger.warning("印章模型识别失败 box=(%d,%d,%d,%d): %s", x, y, w, h, exc)
                continue
            if parsed is None:
                continue
            text, confidence, word_count = parsed
            core = "".join(ch for ch in text if ch.isalnum())
            if confidence < 0.6 or len(core) < 2:
                logger.info("印章模型候选已丢弃 box=(%d,%d,%d,%d) text=%r conf=%.3f",
                            x, y, w, h, text, confidence)
                continue
            ratio = w / float(h)
            if not 0.72 <= ratio <= 1.45 and len(core) < 4:
                logger.info("印章模型候选长宽比异常已丢弃 box=(%d,%d,%d,%d) ratio=%.2f",
                            x, y, w, h, ratio)
                continue
            seals.append({
                "text": text,
                "shape": "round" if 0.85 <= ratio <= 1.18 else "oval",
                "confidence": round(confidence, 4),
                "box": [x, y, x + w, y + h],
            })
        if seals:
            return seals
        if not relaxed:
            logger.info("印章模型严格阈值未命中，改用放宽阈值重试")
    return []


def parse_words(result: Any) -> List[Dict[str, Any]]:
    words: List[Dict[str, Any]] = []
    data = unwrap(result)
    texts = data.get("rec_texts")
    if texts is None:
        # 兼容 2.x：[[poly, (text, score)], ...]
        payload = result
        if isinstance(payload, list) and payload and isinstance(payload[0], list):
            for item in payload[0]:
                try:
                    poly, (text, score) = item
                except Exception:  # noqa: BLE001
                    continue
                words.append({"text": text, "confidence": float(score), "box": box_of(poly)})
        return words

    scores = data.get("rec_scores") or []
    boxes = data.get("rec_boxes")
    polys = data.get("rec_polys") or data.get("dt_polys") or []
    for index, text in enumerate(texts):
        if not text:
            continue
        score = float(scores[index]) if index < len(scores) else 1.0
        if boxes is not None and index < len(boxes):
            box = box_of(boxes[index])
        elif index < len(polys):
            box = box_of(polys[index])
        else:
            box = [0, 0, 0, 0]
        words.append({"text": str(text), "confidence": round(score, 6), "box": box})
    return words


class TableHTMLParser(HTMLParser):
    """把 PP-StructureV3 输出的 pred_html 还原成单元格矩阵（忽略合并单元格跨度）。"""

    def __init__(self) -> None:
        super().__init__()
        self.rows: List[List[str]] = []
        self._row: List[str] = []
        self._cell: Optional[List[str]] = None

    def handle_starttag(self, tag: str, attrs: Any) -> None:
        if tag == "tr":
            self._row = []
        elif tag in ("td", "th"):
            self._cell = []

    def handle_data(self, data: str) -> None:
        if self._cell is not None:
            self._cell.append(data)

    def handle_endtag(self, tag: str) -> None:
        if tag in ("td", "th") and self._cell is not None:
            self._row.append("".join(self._cell).strip())
            self._cell = None
        elif tag == "tr" and self._row:
            self.rows.append(self._row)
            self._row = []

    def finish(self) -> List[List[str]]:
        if self._row:
            self.rows.append(self._row)
        return self.rows


def html_to_cells(html: str) -> List[List[str]]:
    parser = TableHTMLParser()
    try:
        parser.feed(html)
        return parser.finish()
    except Exception:  # noqa: BLE001
        return []


def parse_tables(result: Any) -> List[Dict[str, Any]]:
    if not ENABLE_TABLE:
        return []
    data = unwrap(result)
    tables: List[Dict[str, Any]] = []
    for item in data.get("table_res_list") or []:
        html = item.get("pred_html") or item.get("html") or ""
        cells = html_to_cells(html)
        if not cells:
            continue
        tables.append({
            "rows": len(cells),
            "cols": max(len(row) for row in cells),
            "cells": cells,
            "box": box_of(item.get("table_box") or item.get("box")),
            "confidence": float(item.get("score", 0.9)),
        })
    return tables


def parse_seals(result: Any) -> List[Dict[str, Any]]:
    if not ENABLE_SEAL:
        return []
    data = unwrap(result)
    seals: List[Dict[str, Any]] = []
    for item in data.get("seal_res_list") or []:
        text = item.get("seal_text") or item.get("text") or item.get("rec_text") or ""
        seals.append({
            "text": text,
            "shape": item.get("shape", "round"),
            "confidence": float(item.get("score", 0.9)),
            "box": box_of(item.get("seal_box") or item.get("box") or item.get("dt_boxes")),
        })
    return seals


def detect_seals(image: np.ndarray, language: str) -> List[Dict[str, Any]]:
    """按 OCR_SEAL_STRATEGY 调度印章识别。

    是否做印章识别由调用方（Java 侧 enableSeal / docType）决定，这里不再看 OCR_ENABLE_SEAL；
    该开关只用于控制重量级的 PP-StructureV3 通道（structure 策略）。

    color     —— 自研：红色连通域 + 极坐标展开 + 通用 rec（最快，默认）
    model     —— 官方印章模型：PP-OCRv4_server_seal_det + 通用 rec
    structure —— PP-StructureV3 的 seal_res_list（重，且默认要加载版面模型）
    both      —— 依次尝试 color → model → structure，前一级有结果就返回
    """
    seals: List[Dict[str, Any]] = []
    if SEAL_STRATEGY in ("color", "both"):
        started = time.time()
        try:
            seals = detect_seals_color(image, language)
            logger.info("印章(color) 命中 %d 枚，耗时 %.1fs", len(seals), time.time() - started)
        except Exception as exc:  # noqa: BLE001
            logger.warning("印章(color) 识别失败: %s", exc)
    if not seals and SEAL_STRATEGY in ("model", "both"):
        started = time.time()
        try:
            seals = detect_seals_model(image, language)
            logger.info("印章(model) 命中 %d 枚，耗时 %.1fs", len(seals), time.time() - started)
        except Exception as exc:  # noqa: BLE001
            logger.warning("印章(model) 识别失败: %s", exc)
    if not seals and ENABLE_SEAL and SEAL_STRATEGY in ("structure", "both"):
        pages = predict_with_fallback(lambda: list(get_structure(language).predict(image) or []))
        for page in pages:
            seals.extend(parse_seals(page))
    return seals


@app.post("/v1/ocr")
def recognize(request: OcrRequest) -> Dict[str, Any]:
    # 整个请求独占一个推理槽位：解码、检测识别、印章/表格都算在使用期内
    with inference_slot():
        return _recognize_impl(request)


def _recognize_impl(request: OcrRequest) -> Dict[str, Any]:
    started = time.time()
    image = decode_image(request.image)
    height, width = image.shape[:2]
    try:
        result = predict_with_fallback(lambda: get_ocr(request.language).predict(image))
    except HTTPException:
        raise
    except Exception as exc:  # noqa: BLE001
        logger.exception("识别失败")
        raise HTTPException(status_code=500, detail=f"识别引擎异常: {exc}") from exc

    words: List[Dict[str, Any]] = []
    tables: List[Dict[str, Any]] = []
    seals: List[Dict[str, Any]] = []

    for page in result or []:
        words.extend(parse_words(page))
        if request.enableTable and ENABLE_TABLE:
            try:
                tables.extend(parse_tables(page))
            except Exception as exc:  # noqa: BLE001
                logger.warning("表格解析失败: %s", exc)

    if request.minConfidence > 0:
        words = [word for word in words if word["confidence"] >= request.minConfidence]

    if request.enableSeal:
        try:
            seals.extend(detect_seals(image, request.language))
        except Exception as exc:  # noqa: BLE001
            logger.warning("印章识别失败: %s", exc)

    return {
        "engine": "paddleocr",
        "width": width,
        "height": height,
        "words": words,
        "tables": tables,
        "seals": seals,
        "elapsedMs": int((time.time() - started) * 1000),
    }


@app.post("/v1/seal")
def detect_seal(request: OcrRequest) -> Dict[str, Any]:
    with inference_slot():
        image = decode_image(request.image)
        started = time.time()
        try:
            seals = detect_seals(image, request.language)
        except HTTPException:
            raise
        except Exception as exc:  # noqa: BLE001
            logger.warning("印章检测失败: %s", exc)
            return {"seals": [], "warning": str(exc)}
        return {"seals": seals, "elapsedMs": int((time.time() - started) * 1000)}


@app.get("/health")
def health() -> Dict[str, Any]:
    return {
        "status": "UP",
        "mode": "paddleocr",
        # 多进程（--workers N）时每个进程各答各的，带上 pid 才能从外面确认
        # 到底有几个进程真正加载完模型；run.sh 的启动等待就是靠它数进程的。
        "pid": os.getpid(),
        "language": DEFAULT_LANG,
        "ready": len(_ocr_engines) > 0,
        "tableEnabled": ENABLE_TABLE,
        # color 策略随时可用，不受 OCR_ENABLE_SEAL 影响；该开关只控制 PP-StructureV3 通道
        "sealEnabled": True,
        "sealStructureEnabled": ENABLE_SEAL,
        "sealStrategy": SEAL_STRATEGY,
        "sealModelDet": SEAL_MODEL_DET if SEAL_STRATEGY in ("model", "both") else None,
        "mkldnn": mkldnn_enabled(),
        "mkldnnRequested": ENABLE_MKLDNN,
        "inferConcurrency": INFER_CONCURRENCY,
        "inferQueueTimeout": INFER_QUEUE_TIMEOUT,
        # 决定单张耗时的三个旋钮，排障时先看这里有没有被环境变量改成意外值
        "recBatch": REC_BATCH,
        "recModel": REC_MODEL or "auto",
        "cpuThreads": CPU_THREADS,
        "loadedLanguages": list(_ocr_engines.keys()),
    }
