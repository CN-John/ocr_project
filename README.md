# 通用多类型文档 OCR 识别服务

按《通用OCR识别服务设计文档》v1.0 实现的平台化 OCR 服务：**文件进、结构化数据出**，与具体业务系统解耦。

核心原则：**识别通用、解析分型、结果开放**。

## 1. 已实现能力

| 设计文档章节 | 实现位置 | 状态 |
|---|---|---|
| §3 接入层（鉴权/限流/参数校验/类型路由） | `security/`、`controller/`、`service/OcrService` | ✅ |
| §3 预处理层（PDF→图、多页切片、纠偏、缩放、二值化） | `preprocess/` | ✅ |
| §3 识别层（文本+坐标+置信度） | `engine/` + `python-engine/` | ✅ |
| §4.1 通用识别接口 | `POST /api/v1/ocr/recognize` | ✅ |
| §4.2 统一返回 Schema | `dto/RecognizeResponse` | ✅ |
| §4.3 auto 类型分类 | `classify/DocTypeClassifier` | ✅ 关键词+结构打分 |
| §5.1 Parser 插件机制 | `parser/DocParser` + `ParserRegistry` | ✅ |
| §5.2 Engine SPI | `engine/OcrEngine` + `EngineRouter` | ✅ 支持降级 |
| §5.3 批量/异步/字段映射 | `/batch`、`/tasks`、`params.fieldMapping` | ✅ |
| §2 11 种文档类型 | `parser/impl/` | ✅ 全部注册 |

特殊能力（印章/车牌/表格）的**精度取决于引擎模型**：Java 侧已完成调用链、开关与字段解析，边车默认关闭表格/印章模型（见 §6），按需开启。

## 2. 架构

```
调用方 ──multipart(file, docType, params)──► Spring Boot 平台
                                             │
                    ┌────────────────────────┼─────────────────────────┐
                    ▼                        ▼                         ▼
              接入层 鉴权/限流        预处理层 PDF→图/纠偏/缩放    类型解析层 Parser
                                             │
                                             ▼
                                   EngineRouter（SPI + 降级）
                                             │ HTTP
                                             ▼
                                  PaddleOCR 边车（PP-OCRv5）
```

- Java 服务不加载模型，只做编排与解析；引擎可替换为商业 OCR / VLM。
- 多页 PDF 逐页识别后合并，单页失败只产生 `warnings`，不拖垮整次请求。

## 3. 目录

```
src/main/java/com/john3/ocr/
├── classify/        文档类型自动分类
├── common/          统一响应、异常、requestId
├── config/          配置绑定、拦截器注册
├── controller/      对外接口
├── dto/             请求参数、响应、异步任务
├── engine/          OcrEngine SPI、HTTP 引擎、引擎路由
├── model/           word/box/page/table/seal 通用模型
├── parser/          DocParser SPI、注册表、版面模型、11 个 Parser
├── preprocess/      PDF/图片预处理
├── security/        API Key 鉴权、令牌桶限流
└── service/         识别编排、异步任务
build.sh             Spring Boot 打包（mvn package → target/*.jar）
start.sh             Spring Boot 启停（PID + 日志，仅 Java 进程）
deploy/              部署产物
├── ocr-engine@.service  边车 systemd 模板 unit（%i = 端口，一实例一单元）
├── ocr-service.service  Java systemd unit
└── start.sh             一键拉起两个进程（nohup，无 PID 管理）
python-engine/       PaddleOCR 边车（FastAPI）
├── app.py           识别服务
├── run.bat          Windows 启动脚本
├── run.sh           Linux/macOS 启动脚本（前台 / start / stop / status / logs）
└── install.sh       Linux 部署脚本（venv + 依赖 + 预热 + systemd）
```

## 4. 快速开始

### 4.1 安装依赖并启动边车（真实引擎）

推荐 Python 3.12（模型生态最稳；3.13 需 PaddlePaddle ≥ 3.3）：

```bash
cd python-engine
python -m venv .venv
.venv\Scripts\activate
pip install -r requirements.txt          # paddlepaddle + paddleocr + paddlex[ocr]
```

> `requirements.txt` 已包含 `paddlex[ocr]` 可选依赖（opencv / scikit-learn / scipy / tokenizers 等）。
> 这是 **印章、表格识别（PP-StructureV3）** 的硬性前置；只装 `paddleocr` 主包会在 `OCR_ENABLE_SEAL=1` 或
> `OCR_ENABLE_TABLE=1` 启动时报 `A dependency error occurred during pipeline creation`，务必用本文件的完整依赖安装。

启动（两个平台都有封装脚本，自动优先使用同目录 `.venv`）：

```bat
REM Windows
run.bat                                  :: 真实 PaddleOCR，首次会下载模型；印章默认可用（color 策略）
```

```bash
# Linux / macOS：装环境 + 启动（详见 §9.8）
./install.sh                             # 创建 .venv 并装依赖，可选 --systemd 注册服务
./run.sh                                 # 前台启动；./run.sh start 后台，./run.sh status 查状态
```

也可以不用脚本，直接调 uvicorn：

```bash
uvicorn app:app --host 0.0.0.0 --port 8100
```

首次识别会自动下载 PP-OCR 模型（缓存在 `~/.paddlex/official_models`）。

> **印章识别默认策略（`OCR_SEAL_STRATEGY=color`）**：不依赖 PP-StructureV3，也不需要额外的印章模型。
> 流程为「整页红色连通域定位印章 → 按红色范围收紧并正方形化 → 只保留红色像素（抹掉黑色签名/压字）
> → 极坐标展开弧形文字并镜像校正 → 在文字首尾的空缺处切开 → 整条一次 OCR（按横坐标排序）」，
> 只复用已经加载的通用 OCR 模型，内存增量几乎为零。
>
> 找切点时分两步：先按整条条带找留白；若公章在留白处加印了**印章编码数字**（这些数字在外圈、字形很小，
> 会把留白切成碎段），再只看内圈半幅（大字所在半径）重新定位，避免切口落在字上导致整串文字被旋转。
> 文字铺满整圈、确实找不到留白时（如中英双环的长英文单位名）自动退回「上下半圆分段」读取。
> 实测：H3C 证书约 20 秒、毕业证（淡色扫描章）约 40 秒、投保确认函单页印章约 2 秒，
> 能读出「新华三技术有限公司 * H3C TECHNOLOGIES」「重庆城市科技学院」「巴中薇轩劳务有限公司」这类环形章文。
>
> **不需要设 `OCR_ENABLE_SEAL=1`**：印章是否识别由请求里的 `enableSeal`（Java 侧按 `docType` 决定）控制，
> `OCR_ENABLE_SEAL` 现在只用来打开重量级的 PP-StructureV3 印章通道（`structure` / `both` 策略）。
> 排查时先看边车 `GET /health`：`sealEnabled=true` 表示 color 通道可用。
>
> 其他取值：`structure` 走 PP-StructureV3 的 `seal_res_list`（老逻辑）；`model` 走官方印章模型；
> `both` 依次尝试 color → model → structure，前一级有结果就返回。

#### 印章模型策略（`OCR_SEAL_STRATEGY=model`）

如果不想依赖自研的极坐标展开，可以改用 PaddleOCR 官方的**印章专用文字检测模型**：

| 组件 | 模型 | 大小 | 说明 |
|---|---|---|---|
| 印章文字检测 | `PP-OCRv4_server_seal_det` | 109 MB | 专门针对印章弧形文字训练，输出弧形文字行的框 |
| 文字识别 | `PP-OCRv6_medium_rec` | 74 MB | 与通用 OCR 复用同一份，不额外占内存 |

关键是**关掉版面分析和文档预处理**：

```python
SealRecognition(
    use_doc_orientation_classify=False,
    use_doc_unwarping=False,
    use_layout_detection=False,          # 不加载 PP-DocLayout（数 GB）
    seal_text_detection_model_name="PP-OCRv4_server_seal_det",
    text_recognition_model_name="PP-OCRv6_medium_rec",
)
```

之前 PP-StructureV3 走不通，不是因为印章，而是它默认会把版面检测、表格、公式一整套模型都拉起来
（2~4 GB，16G 机器直接 OOM）。这里只加载检测 + 识别两个模型，内存增量约 200 MB。

分工上仍然是「红色连通域做粗定位」+「模型做精检测」：连通域定位又快又稳，不需要模型；
而"哪些是印章文字、弧形文字怎么排"这种真正困难的部分交给模型，
从而去掉了自研里最容易出错的三段——**极坐标展开、断口切点、镜像翻转**。

```bash
# oneDNN 默认关闭：Paddle 3.x 的 PIR + oneDNN 组合在部分 CPU（实测 Xeon Gold 5115）上
# 首次推理就抛 ConvertPirAttribute2RuntimeAttribute，导致整机所有请求 500。
# 确认本机 CPU 没问题再开：export OCR_ENABLE_MKLDNN=1
export OCR_SEAL_STRATEGY=both        # color 先跑，读不出再上模型
python -m uvicorn app:app --host 127.0.0.1 --port 8100
```

| 参数 | 默认 | 说明 |
|---|---|---|
| `OCR_SEAL_STRATEGY` | `color` | `model` 只用模型；`both` 逐级兜底 |
| `OCR_SEAL_MODEL_DET` | `PP-OCRv4_server_seal_det` | 可换 `PP-OCRv4_mobile_seal_det`（约 6 MB） |
| `OCR_SEAL_MODEL_DET_LIMIT` | `960` | 检测边长上限，`max` 类型不放大裁剪图 |

> 速度上模型并不占优：Windows 关闭 mkldnn 时单枚印章 16~27 秒，而 color 策略约 2 秒。
> 模型的价值在于**读得出 color 读不出的章**（淡色、压字、非红色），所以推荐 `both` 而不是 `model`。
> 真实效果必须在 Linux + mkldnn 用生产样本实测后再决定是否切换。
> 调 `OCR_SEAL_MAX_CANDIDATES`（默认 3）可限制单页最多处理几个候选章，控制耗时。
>
> **说明与限制**：淡色/扫描件印章会自动降低红色阈值重试一次；印章中心定位偏差较大、
> 或章文被大面积文字压盖时，识别出的字可能齐全但**顺序会有出入**，属该类图像的正常表现。
>
> **若坚持用 structure 策略**：需先装 `paddlex[ocr]`（否则报 `A dependency error occurred during pipeline creation`），
> 且 PP-StructureV3 默认加载 `PP-OCRv5_server` 系列大模型，单次识别常占 2~4GB 内存。内存吃紧（被 OOM 杀掉、
> Java 侧报 `Connection reset`）时设 `OCR_SEAL_LIGHT=1`：用轻量 `PP-OCRv6_medium` 替换 server 级模型并关闭
> 公式/图表/区域识别，代价是精度略降。若**启动阶段**就因预热崩掉，再叠加 `OCR_NO_SEAL_WARMUP=1`，
> 启动只预热基础 OCR（几秒就绪），印章模型推迟到首个请求时懒加载。

### 4.2 启动 Java 服务

```bash
mvn spring-boot:run
# 或 IDEA 直接运行 OcrProjectApplication
```

> 注意：Spring Boot 3.2.5 要求 **JDK 17+**。原骨架的 `java.version=1.8` 与 Boot 3 冲突，已改为 17。

### 4.3 联调验证

边车起来后，用 Java 侧的接口联调脚本 `api-test.py`（见 §8.2）可一键验证全链路；
也可直接拿你自己的图片发请求：

```bash
curl -X POST http://localhost:8089/api/v1/ocr/recognize \
  -F "file=@你的图片.jpg" -F "docType=business_license"
```

> **oneDNN 已知问题（Windows 与部分 Linux CPU）**：Paddle 3.x 开启 oneDNN 后会抛
> `NotImplementedError: ConvertPirAttribute2RuntimeAttribute not support [pir::ArrayAttribute<pir::DoubleAttribute>]`，
> 边车返回 500、Java 侧表现为「引擎 http 识别失败: 识别引擎 HTTP 500」。边车默认已关闭
> （`OCR_ENABLE_MKLDNN=0`）。实测 Xeon Gold 5115 在 Linux 上同样会触发，所以**不要想当然在服务器上打开**；
> 打开后若命中该缺陷，`app.py` 会自动关掉 oneDNN、重建引擎并重试一次（`/health` 里
> `mkldnn` 会变 false，日志有一条 `检测到 oneDNN 兼容性问题`）。

## 5. 接口

### 5.1 通用识别

```bash
curl -X POST http://localhost:8089/api/v1/ocr/recognize \
  -F "file=@营业执照.jpg" \
  -F "docType=business_license" \
  -F 'params={"returnBoxes":true,"fieldMapping":{"company_name":"companyName"}}'
```

`docType` 可省略（等价 `auto`），服务自动分类并把结果写回 `docType`。

响应（节选）：

```json
{
  "code": "200",
  "msg": "success",
  "requestId": "req-8f3c...",
  "docType": "business_license",
  "engine": "pp-ocrv5",
  "pageCount": 1,
  "pages": [
    {
      "pageNo": 1,
      "width": 1200,
      "height": 1600,
      "words": [{"text": "名称", "confidence": 0.99, "box": [120, 210, 240, 250]}],
      "tables": [],
      "seals": []
    }
  ],
  "fields": {
    "companyName": "示例科技有限公司",
    "creditCode": "91330106MA2ABCDE0D",
    "legalPerson": "张三"
  },
  "warnings": [],
  "elapsedSeconds": 0.51
}
```

- `pages`：通用原始结果，任何调用方都可直接消费。
- `fields`：按 `docType` 抽取的结构化字段，未识别为 `null`。
- `warnings`：降级、页数截断、单页失败、字段为空、**字段被校正**等提示。
  例：号牌第 2 位被认成数字 `0` 时会校正为公安专段「O 牌」并给出一条提示，
  同时 `fields.confidence` 封顶 `0.6`，提示原图需要复核。
- `elapsedSeconds`：整次识别墙钟耗时，秒，两位小数。

只要字段、不要 words 明细时，用更轻的 `/summary`（见 §5.5）。

### 5.2 params 开关

| 字段 | 默认 | 说明 |
|---|---|---|
| `returnWords` / `returnBoxes` | true / true | 是否返回 words、是否返回坐标 |
| `language` | ch | 引擎语言 |
| `enableTable` / `enableSeal` | 按类型 | 覆盖特殊检测开关 |
| `minConfidence` | 0 | 引擎侧置信度过滤 |
| `fieldMapping` | {} | `输出别名: 规范字段名` |
| `extra` | {} | 透传引擎的扩展参数 |

### 5.3 批量 / 异步 / 能力清单

```bash
# 批量（单文件失败不影响整批）
curl -X POST http://localhost:8089/api/v1/ocr/batch \
  -F "files=@a.jpg" -F "files=@b.pdf" -F "docType=invoice"

# 异步：提交后轮询
curl -X POST http://localhost:8089/api/v1/ocr/tasks -F "file=@a.pdf" -F "docType=auto"
curl http://localhost:8089/api/v1/ocr/tasks/{taskId}

# 健康检查（不鉴权/不限流）、能力清单
curl http://localhost:8089/api/v1/ocr/health
curl http://localhost:8089/api/v1/ocr/doc-types
```

错误响应统一为 `{"code","msg","requestId"}`，HTTP 状态与 code 对应（400/401/413/415/429/500）。

### 5.4 接口参数说明

所有写接口（`/recognize`、`/batch`、`/tasks`、`/summary`）均为 `multipart/form-data`。开启鉴权后，除
`/health`、`/doc-types` 外均需请求头 `X-Api-Key`。密钥在 `application.yml` 的 `ocr.security.api-keys`
（明文列表，快速起服务）或 `ocr.security.key-specs`（带元数据，可**逐键设置限流 QPS/突发、每日配额、过期时间**）
中配置；也可经管理接口在运行时创建（见 §5.6）。

**API Key 是真正的「调用限制」维度**：每个 key 使用自己的限流与每日配额，彼此互不影响；单 key 用尽自己的额度即被限流，
不会拖垮其他 key。未开启鉴权时，限流回退到按客户端 IP 的全局令牌桶。

**POST `/recognize` — 通用识别（单文件）**

| 参数 | 位置 | 必填 | 含义 |
|---|---|---|---|
| `file` | form-data 文件 | 是 | 待识别图片或 PDF。格式见 `ocr.preprocess.allowed-suffixes`，大小受 `ocr.limits.max-file-size` 限制 |
| `docType` | form-data 文本 | 否 | 文档类型，取值见 `/doc-types`（如 `business_license`/`id_card`/`invoice`）。省略或传 `auto` 时自动分类并回写响应 |
| `params` | form-data 文本 | 否 | 识别开关 JSON 字符串，字段见 §5.2 |

**POST `/batch` — 批量识别**

| 参数 | 位置 | 必填 | 含义 |
|---|---|---|---|
| `files` | form-data 文件（可重复） | 是（至少 1 个） | 一个或多个待识别文件，键名固定为 `files` |
| `docType` | form-data 文本 | 否 | 作用于整批的统一类型；不传或 `auto` 时逐文件自动分类 |
| `params` | form-data 文本 | 否 | 作用于整批的统一开关 JSON，语义同 `/recognize` |

单文件失败不影响整批，错误条目写入 `items[]` 并带对应错误码。

**POST `/tasks` — 异步提交**

| 参数 | 位置 | 必填 | 含义 |
|---|---|---|---|
| `file` | form-data 文件 | 是 | 待识别图片或 PDF，语义同 `/recognize` |
| `docType` | form-data 文本 | 否 | 文档类型，语义同 `/recognize` |
| `params` | form-data 文本 | 否 | 识别开关 JSON，语义同 `/recognize` |

立即返回 `taskId`（HTTP 202），随后用 `GET /tasks/{taskId}` 轮询。

**GET `/tasks/{taskId}` — 查询任务**

| 参数 | 位置 | 必填 | 含义 |
|---|---|---|---|
| `taskId` | 路径 | 是 | `POST /tasks` 返回的任务 ID；不存在返回 404 |

**GET `/tasks/{taskId}/text` — 任务纯文本视图**

| 参数 | 位置 | 必填 | 含义 |
|---|---|---|---|
| `taskId` | 路径 | 是 | 任务 ID；不存在返回 404。按页返回拼接全文，不含坐标/字段 |

**GET `/health` — 健康检查**

无参数。返回 `{status, service, primaryEngine, availableEngines, docTypes, runningTasks, time}`。
不鉴权、不限流。

**GET `/doc-types` — 能力清单**

无参数。返回所有文档类型及其 `parserRegistered`、`sealDetection`、`table` 标志。
不鉴权、不限流。

### 5.5 精简识别（只要关键字段）

```bash
curl -X POST http://localhost:8089/api/v1/ocr/summary \
  -F "file=@id-card.pdf" -F docType=id_card
```

与 `/recognize` 同一条识别链路、同一套 `docType` / `params`，但**不返回 pages、words、坐标、
表格单元格和印章明细**，只返回业务真正要用的部分。响应体积通常只有完整结果的百分之几到三分之一
（文字越密，省得越多）。

响应：

```json
{
  "code": "200",
  "msg": "success",
  "requestId": "req-8f3c...",
  "docType": "id_card",
  "engine": "paddleocr",
  "pageCount": 1,
  "fields": {
    "side": "front",
    "name": "吴思翰",
    "gender": "男",
    "ethnicity": "汉",
    "birthDate": "2003-11-24",
    "address": "重庆市万州区厦门大道1441号2单元3-2",
    "idNumber": "50010120031124101X"
  },
  "text": "姓名吴思翰\n性别男民族汉\n出生 2003 年11 月 24 日\n…",
  "warnings": [],
  "elapsedSeconds": 46.66
}
```

- `fields`：与 `/recognize` 完全一致的结构化字段。
- `text`：按版面阅读顺序（自上而下、自左而右）拼接的纯文本，多页之间空一行；
  `params.returnWords` 在此接口下被忽略，因为拼 `text` 必须用到 words。
- 需要排查识别效果（框位置、置信度）时，仍请用 `/recognize`。

## 5.6 API Key 管理与逐键限流

密钥是**运行时可管理**的，而不是只能在配置文件里写死。所有管理接口在 `/api/v1/admin/**` 下，
受 `AdminKeyFilter` 保护：配置了 `ocr.security.admin-key`（环境变量 `OCR_ADMIN_KEY`）后，
调用管理接口必须带请求头 `X-Admin-Key`；未配置时开发模式放行（生产务必配置）。

### 5.6.1 创建密钥（明文只在此刻返回一次）

```bash
curl -X POST http://localhost:8089/api/v1/admin/keys \
  -H "X-Admin-Key: <管理员密钥>" \
  -H "Content-Type: application/json" \
  -d '{"name":"内部服务A","permitsPerSecond":10,"burst":20,"dailyQuota":10000,"expiresAt":"2026-12-31T23:59:59"}'
```

返回（`key` 字段是**唯一一次**出现明文，请妥善保存）：

```json
{
  "id": "key_1a2b3c4d",
  "name": "内部服务A",
  "enabled": true,
  "permitsPerSecond": 10,
  "burst": 20,
  "dailyQuota": 10000,
  "createdAt": "2026-10-25T17:00:00",
  "expiresAt": "2026-12-31T23:59:59",
  "lastUsedAt": null,
  "usageToday": 0,
  "key": "ocr_xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"
}
```

`permitsPerSecond` / `burst` / `dailyQuota` / `expiresAt` 均可省略：省略即「沿用全局默认」或「不限制」。

### 5.6.2 列出 / 吊销

```bash
curl http://localhost:8089/api/v1/admin/keys -H "X-Admin-Key: <管理员密钥>"
curl -X DELETE http://localhost:8089/api/v1/admin/keys/key_1a2b3c4d -H "X-Admin-Key: <管理员密钥>"
```

列表与详情**不含明文与哈希**，只含限额、用量（`usageToday` 按自然日重置）与状态，便于监控各调用方消耗。

### 5.6.3 限额如何生效

- **限流（QPS/突发）**：每个 key 单独一个令牌桶，参数为该 key 的 `permitsPerSecond`/`burst`（缺省用全局默认 20/40）。
  超出发回 `429`。
- **每日配额（dailyQuota）**：每个 key 每天最多 `dailyQuota` 次调用，自然日 0 点重置；用尽发回 `429`
  （提示「今日调用额度已用尽」）。这是比 QPS 更硬的「限制调用」手段，适合按调用方计费/封顶。
- **过期（expiresAt）**：过期 key 在鉴权阶段即被拒绝（`401`），无需手动吊销。
- 鉴权未开启时，限流按客户端 IP 走全局令牌桶（保留旧行为）。

> 与限流器一样，密钥存储与配额计数都是**单实例内存态**；多副本部署需外置 Redis/DB 或在网关侧统一鉴权限流。

## 6. 配置

`src/main/resources/application.yml`：

| 配置 | 默认 | 说明 |
|---|---|---|
| `ocr.engine.primary` | http | 主引擎名 |
| `ocr.engine.fallback` | [] | 降级顺序 |
| `ocr.engine.http.base-url` | 8100~8103 四个地址 | 边车地址，**逗号分隔可写多个**（一进程一端口），轮询+失效转移 |
| `ocr.preprocess.dpi` | 200 | PDF 栅格化 DPI |
| `ocr.preprocess.max-pages` | 20 | 单次最大页数，超出截断并告警 |
| `ocr.preprocess.max-edge` | 2600 | 长边缩放上限 |
| `ocr.preprocess.deskew` | true | 投影方差法纠偏（±3°） |
| `ocr.limits.max-file-bytes` | 30MB | 业务侧文件上限 |
| `ocr.security.enabled` / `api-keys` | false / [] | `X-Api-Key` 鉴权；`api-keys` 为明文密钥列表（快速起服务，自动启用、用全局默认限流） |
| `ocr.security.key-specs` | [] | 带元数据的密钥：`key` / `name` / `enabled` / `permitsPerSecond` / `burst` / `dailyQuota` / `expiresAt`，可**逐键限制调用** |
| `ocr.security.admin-key` | "" | 管理接口（`/api/v1/admin/**`）凭证，配置后需 `X-Admin-Key`；留空开发模式放行 |
| `ocr.rate-limit.*` | 20 QPS / 40 突发 | 全局默认令牌桶；开启鉴权后每个 API Key 用自己的 `permitsPerSecond`/`burst`（缺省才落回全局），并按 `dailyQuota` 叠加每日配额 |
| `ocr.engine.max-in-flight` | 4 | **全局识别并发上限**（同步/异步/批量/逐页共用），应等于「边车进程数 × 每进程推理并发」 |
| `ocr.engine.acquire-timeout-ms` | 5000 | 拿不到槽位的等待上限，超时 503 |
| `ocr.engine.http.read-timeout-ms` | 180000 | 单页/单图读超时，别设成几分钟（会占死 Tomcat 线程） |
| `ocr.parallel.page-pool-size` | 0 | PDF 逐页并行线程数，0 表示同 `max-in-flight` |
| `ocr.parallel.batch-pool-size` | 3 | `/batch` 多文件并行线程数 |
| `ocr.parallel.queue-capacity` | 32 | 池的排队上限，满了由提交线程自己跑 |
| `ocr.task.max-concurrent` | 3 | 异步任务执行线程数（应小于 `max-in-flight`） |

环境变量：`OCR_ENGINE_HTTP_BASEURL`、`OCR_SECURITY_ENABLED`、`OCR_MAX_INFLIGHT`、
`OCR_ACQUIRE_TIMEOUT_MS`、`OCR_PAGE_POOL`、`OCR_BATCH_POOL`、`OCR_TASK_CONCURRENT` 等（Spring 宽松绑定）。

边车开关：`OCR_ENABLE_TABLE=1`（表格，需 PP-StructureV3）。印章默认走 color 策略，无需开关；
`OCR_ENABLE_SEAL=1` 仅在改用 `structure` / `both` 策略时才需要。

## 7. 扩展

### 7.1 新增文档类型（不改引擎与接口）

```java
@Component
public class BankStatementParser extends AbstractParser {
    @Override public String docType() { return "bank_statement"; }

    @Override public Map<String, Object> parse(RawOcrResult raw, ParseOptions opt) {
        return parseBestPage(raw, opt, (layout, page) -> {
            Map<String, Object> f = fields();
            put(f, "accountName", layout.valueAfterLabel("户名", "账户名称"));
            put(f, "accountNo", FieldUtils.digitsOnly(layout.valueAfterLabel("账号")));
            return f;
        });
    }
}
```

新增 Bean 即自动注册；`auto` 分类如需识别新类型，在 `DocTypeClassifier.RULES` 增加关键词权重即可。

### 7.2 替换引擎

实现 `OcrEngine`（`name()` / `recognize()` / 可选 `detectSeals()`），注册为 Bean，把 `ocr.engine.primary` 指过去即可。上层 Parser 与接口完全不变。

### 7.3 版式取值能力（`DocLayout`）

`valueAfterLabel` / `valueBelow` 已经处理了三类真实版式的坑，新增 Parser 直接复用即可：

| 版式问题 | 表现 | 处理方式 |
|---|---|---|
| 大字距标签被拆成两个框 | 营业执照的「名&nbsp;&nbsp;&nbsp;&nbsp;称」出成 `名` + `称上海某某公司`，「类&nbsp;&nbsp;&nbsp;&nbsp;型」出成 `型` + 值 | `valueAfterLabel` 在标签匹配失败后，尝试「前半截 + 下一词开头」与「缺首字的尾字」两种合并 |
| 左右两栏并排 | 「经营范围」在左栏折行七行，右栏同高度并列着「住所」，整行拼接会把两栏串成乱序文本 | `valueBelow` 按标签所在栏的右边界过滤文字，边界由标签行内连续文字的间距推出 |
| 红章压字切出碎片 | 印章弧线被切成远高于字高的窄框（如 `限公司`、`管理局`），混进字段值 | 高度超过 `1.8 × 中位字高` 的框在取值时跳过 |

`valueBelow` 的栏边界判断是**保守**的：如果标签右侧本来就没有同栏文字（标签与值分处上下两行），就不做任何过滤，退回到整行取值，单栏证件（身份证、驾驶证）行为不变。

## 8. 测试

### 8.1 单元测试（不依赖 Spring）

```bash
mvn test
```

覆盖：字段校验位（统一社会信用代码/身份证/Luhn/车牌）、版面取值（右侧/下方/防串列）、6 类 Parser 抽取、auto 分类。

### 8.2 接口联调（测 Java 后端）

**先决条件**：Java 服务在 `http://localhost:8089` 运行（IDEA 里 `mvn spring-boot:run`，或构建后 `java -jar`），且 Python 边车在 8100 运行（详见 §4）。

**最省事的方式——用脚本（推荐，不踩 shell 转义坑）：**

```bat
cd /d D:\workspace\ocr-project
python-engine\.venv\Scripts\python.exe api-test.py 你的图片.jpg --all
```

脚本会依次测 `/health`、`/doc-types`、`/recognize`，加上 `--all` 时连 `/batch`、`/tasks` 一起测，输出格式化 JSON。需要传入你自己的图片路径：`api-test.py 你的图.jpg --doc-type business_license`。

**用 curl 测（注意 Windows shell 差异）：**

- `cmd` 不支持 `\` 换行，必须写**一行**，或用 `^` 续行：

  ```bat
  curl -X POST http://localhost:8089/api/v1/ocr/recognize -F "file=@你的图片.jpg;type=image/png" -F "docType=business_license" -F "params={\"returnBoxes\":true}"
  ```

- PowerShell 用 `` ` `` 续行，且 `curl` 是 `Invoke-WebRequest` 的别名，要调真实 curl 用 `curl.exe`：

  ```powershell
  curl.exe -X POST http://localhost:8089/api/v1/ocr/recognize `
    -F "file=@你的图片.jpg;type=image/png" `
    -F "docType=business_license" `
    -F "params={\"returnBoxes\":true}"
  ```

- 有 Git Bash / WSL 时，原来的 `\` 多行写法可直接用。

> 你之前看到 `500` + `curl: (3) URL rejected`，就是因为 `cmd` 把 `\` 当成普通字符、把 `-F` 行当成独立命令执行，请求根本没带文件就发出去了——换上面任一种写法即可。

## 9. 部署（传统方式：裸机 / 虚拟机）

**需要两个进程，但不要求同一台机器。** Java 只通过 HTTP 调边车，二者是独立的可部署单元：

```
客户端 → ocr-service(Java, 8089) → HTTP → ocr-engine(PaddleOCR, 8100)
```

不依赖 Docker / K8s，直接用系统进程（systemd 或后台脚本）托管即可。PaddleOCR 是 Python + 原生推理库，只能以独立进程存在，无法打进 jar。

### 9.1 构建产物

```bash
# Java：打可执行 jar（在仓库根）
./build.sh                      # 等价 mvn clean package -DskipTests；--tests 连测试一起跑
# 产物：target/ocr-project-0.0.1-SNAPSHOT.jar

# Python 边车：无需“构建”，装完依赖直接跑（详见 §9.8）
cd python-engine
./install.sh                     # 一步完成 venv + 依赖；Windows 见 §4.1
```

### 9.2 目录规划（建议）

把两个组件放到同一台机的约定目录，便于 systemd 托管：

```
/opt/ocr/
├── ocr-project.jar          # Java 产物
├── python-engine/           # 边车源码（含 .venv）
└── logs/                    # 运行日志
```

> 模型缓存：PaddleX 缓存在运行用户的 `~/.paddlex`（不是 `~/.paddleocr`），
> 因为是宿主机目录，重启不会丢，**无需额外挂载**。

### 9.3 用 systemd 托管（推荐生产）

仓库 `deploy/` 下已提供 unit 文件，按需改路径后安装。边车是**模板单元**，`@` 后面填端口，
启几个实例就有几个进程、几个推理槽位：

```bash
sudo cp deploy/ocr-engine@.service /etc/systemd/system/
sudo cp deploy/ocr-service.service /etc/systemd/system/
sudo systemctl daemon-reload
# 4 个进程 = 4 个端口；8 核机器只起一个 @8100 就够
sudo systemctl enable --now ocr-engine@8100 ocr-engine@8101 ocr-engine@8102 ocr-engine@8103
sudo systemctl enable --now ocr-service
```

边车的 unit 也可以由脚本按**实际安装路径**自动生成（不用手工改 `/opt/ocr`，会按核数算好实例数）：

```bash
cd python-engine
sudo ./install.sh --systemd --port 8100     # 生成 /etc/systemd/system/ocr-engine@.service 并按核数启用
```

常用运维：

```bash
sudo systemctl status 'ocr-engine@*' ocr-service
sudo journalctl -u ocr-service -f          # 看 Java 日志
sudo journalctl -u 'ocr-engine@*' -f       # 看全部边车进程日志
sudo journalctl -u ocr-engine@8101 -f      # 只看某一个进程
```

- `ocr-service` 用 `Requires=ocr-engine@8100.service` + `After=`，保证边车先起（其余实例各自独立）。
- 边车只绑 `127.0.0.1:8100~8103`，不对外暴露；Java 监听 `8089`。
- **Java 的 base-url 必须写全端口**：`OCR_ENGINE_HTTP_BASEURL=http://127.0.0.1:8100,...,:8103`，
  并让 `OCR_MAX_INFLIGHT` 与「实例数 × `OCR_INFER_CONCURRENCY`」一致。
- 配置经环境变量注入：`OCR_ENGINE_HTTP_BASEURL`（边车地址）、`OCR_SECURITY_ENABLED`（鉴权开关）、
  `OCR_LANG` / `OCR_ENABLE_MKLDNN` / `OCR_ENABLE_TABLE` / `OCR_ENABLE_SEAL`
  （边车开关）、`OCR_SEAL_STRATEGY` / `OCR_SEAL_MAX_CANDIDATES`（印章策略）、
  `OCR_SEAL_MODEL_DET` / `OCR_SEAL_MODEL_DET_LIMIT`（印章模型策略）。

### 9.4 手动启动（开发 / 无 systemd）

三个脚本的分工：

| 脚本 | 管哪个进程 | 特点 |
|---|---|---|
| `python-engine/run.sh` | 边车 8100 | PID + 日志，`start/stop/status/logs` |
| `start.sh` | Java 8089 | PID + 日志，`start/stop/status/logs` |
| `deploy/start.sh` | 两个一起起 | `nohup` 拉起，无 PID 文件，用 `pgrep` 停 |

分别管理（推荐，两个进程互不影响）：

```bash
cd python-engine && ./run.sh start
cd .. && ./start.sh start          # 需要先 ./build.sh 产出 jar
```

一条命令全起（临时环境 / 首次验证）：

```bash
bash deploy/start.sh
# 停止：kill $(pgrep -f 'uvicorn app:app') $(pgrep -f 'ocr-project.jar')
```

也可以前台直跑，日志直接打到终端：

```bash
cd python-engine && ./run.sh       # 终端 A
./start.sh                         # 终端 B
```

Java 的 `JAVA_OPTS`（默认 `-Xms512m -Xmx2g -Duser.timezone=Asia/Shanghai`）、`SERVER_PORT`（8089）、
`OCR_ENGINE_HTTP_BASEURL`（边车地址）都在启动前 `export` 即可覆盖；额外参数（如
`--spring.profiles.active=prod`）直接跟在命令后面。

日志都在 `logs/` 下：

| 文件 | 内容 |
|---|---|
| `app.log` | 完整输出（stdout，INFO/WARN/ERROR 全都有），`./start.sh logs` 跟踪 |
| `error.log` | 只收 ERROR（`logback-spring.xml` 配置，按天 + 20MB 滚动，留 14 天），`./start.sh logs error` 跟踪 |

`app.log` 由 `start.sh` 的 stdout 重定向产生；`error.log` 由 logback 单独写，两者不重复记录同一行。
systemd 部署时 `app.log` 由 journal 承担（`journalctl -u ocr-service -f`），`error.log` 仍落在 `LOG_PATH`。

### 9.5 端口与暴露

| 组件 | 端口 | 绑定 | 说明 |
|---|---|---|---|
| ocr-service (Java) | 8089 | 0.0.0.0 | 对外服务端口；如需公网，前置 Nginx 反代 |
| ocr-engine (边车) | 8100~8103 | 127.0.0.1 | 一进程一端口，仅本机回环，不对外 |

```bash
curl http://localhost:8089/api/v1/ocr/health   # 应返回 status=UP
```

### 9.6 跨机部署

引擎独立机器（生产、要 GPU 或独立扩容）时，把 `OCR_ENGINE_HTTP_BASEURL` 指到内网地址即可，
Java 代码不动：

```bash
# 在 ocr-service.service 里改：
Environment=OCR_ENGINE_HTTP_BASEURL=http://10.0.0.12:8100
```

### 9.7 实际约束

1. **启动顺序**：Java 不硬依赖边车（首次请求才调用）；生产用 systemd `Requires` 让边车先就绪。
2. **资源配比**：边车是瓶颈，建议 4C8G 起（模型常驻约 1–2G 内存，单页 CPU 数十毫秒到数百毫秒）；Java 1C2G 足够。
3. **扩副本**：边车无状态（除模型缓存）可水平扩，前置 Nginx/网关；Java 的异步任务和限流都是**单实例内存态**，多副本要外置存储或会话粘性。
4. **升级契约**：两边接口就是 `/v1/ocr` 的 JSON 字段，边车字段改名要同步 Java 的 `HttpOcrEngine`；建议 jar 与边车配置按同一版本号一起发。
5. **数据不出域**：Java 与边车均可内网部署；模型缓存即运行用户家目录下的 `~/.paddlex`，重启不丢。

### 9.8 Python 边车一键部署（`install.sh` / `run.sh`）

`python-engine/` 下两个脚本，只负责边车本身（Java 侧仍按 §9.1 打包）：

| 脚本 | 职责 |
|---|---|
| `install.sh` | 一次性：检查 Python → 建 `.venv` → 装依赖 → 预热模型 → 可选注册 systemd |
| `run.sh` | 日常：前台 / 后台启动、停止、重启、状态、日志（对标 Windows 的 `run.bat`） |

典型流程（Ubuntu / Debian / CentOS 通用）：

```bash
cd python-engine
chmod +x install.sh run.sh            # git 检出不保留可执行位时才需要
./install.sh --mirror                 # 国内网络走阿里云 PyPI；首次会下载模型
./run.sh                              # 前台启动；后台用 ./run.sh start
curl http://127.0.0.1:8100/health     # "ready": true 即就绪
```

生产环境一步到位（装系统库 + 装依赖 + 注册开机自启）：

```bash
cd python-engine
sudo ./install.sh --sysdeps --systemd --mirror
sudo systemctl status 'ocr-engine@*'
```

`install.sh` 参数：

| 参数 | 说明 |
|---|---|
| `--mirror` | PyPI 走阿里云镜像 |
| `--gpu cuda118` / `--gpu cuda126` | 装 `paddlepaddle-gpu`（按 CUDA 版本选官方源）；不传为 CPU 版 |
| `--systemd` | 生成 `/etc/systemd/system/ocr-engine@.service`（路径/用户/端口按实际填），按核数启用 N 个实例并开机自启 |
| `--sysdeps`（旧名 `--apt`） | 按包管理器补系统库：apt 装 `python3-venv libgl1 libglib2.0-0 libgomp1`；dnf/yum 装 `mesa-libGL glib2 libgomp libgfortran gcc`（Rocky/RHEL） |
| `--python PATH` / `--venv PATH` | 指定解释器 / 虚拟环境目录 |
| `--host` / `--port` / `--user` | systemd 服务的监听地址、端口、运行用户（默认 `127.0.0.1` / `8100` / `sudo` 前的登录用户） |
| `--no-warmup` / `--warmup-timeout N` | 跳过预热 / 预热超时秒数（默认 900） |

`run.sh` 子命令：

```bash
./run.sh          # 前台单进程，Ctrl+C 退出；加 --reload 热重载
./run.sh start    # 后台启动 OCR_WORKERS 个进程：PID logs/engine.<端口>.pid，日志 logs/engine.<端口>.log
./run.sh status   # 逐个查看进程状态 + /health
./run.sh logs     # 同时 tail -f 全部进程日志
./run.sh stop | restart
```

环境变量（`run.sh` 与自动生成的 systemd unit 都读）：`OCR_ENGINE_HOST`、`OCR_ENGINE_PORT`、`OCR_WORKERS`、
`OCR_ENABLE_MKLDNN`、`OCR_SEAL_STRATEGY` 等，完整清单见 `app.py` 文件头注释。默认值与 Windows 一致：
**`OCR_ENABLE_MKLDNN=0`**——oneDNN 在部分 Xeon（实测 Gold 5115）上会让 Paddle 3.x 直接抛
`ConvertPirAttribute2RuntimeAttribute`，服务全量 500；需要性能时手动设 `1`，命中缺陷会自动降级。

注意事项：

1. 模型缓存落**运行用户**的 `~/.paddlex`。`sudo ./install.sh --systemd` 生成的服务用户是 `SUDO_USER`，
   若与实际执行预热的用户不一致，服务首次请求会重新下载模型（脚本结束时会提示）。
2. `OCR_WORKERS>1` 时是一进程一端口（8100、8101…），每个进程各加载一份模型，内存按倍数增长；
   Java 侧 base-url 要写全端口。8 核机器默认 `OCR_WORKERS=1`。
3. GPU 版要求驱动与 CUDA 运行时匹配（`nvidia-smi` 能出卡）；Tesla P4（sm_61）只能用 **CUDA 11.8** 的 wheel，
   即 `--gpu cuda118`。
4. `install.sh` 只装依赖、不改系统配置；除 `--sysdeps`（装系统库）与 `--systemd`（写 unit + 启服务）外不需要 root。

### 9.9 Rocky Linux / RHEL 部署（首次上线清单）

Rocky 9 最小化安装，从零到可用的完整顺序。**除第 1、2、7 步外都以部署用户 `ocr` 执行**，避免模型缓存落到别的用户家目录。

#### 1) 系统依赖（root）

```bash
sudo dnf install -y git python3.11 python3.11-pip python3.11-devel \
    gcc gcc-c++ mesa-libGL glib2 libgomp libgfortran ca-certificates
# 只在同机跑 Java 服务时才需要
sudo dnf install -y java-17-openjdk-headless
```

> `mesa-libGL` 提供 `libGL.so.1`、`glib2` 提供 `libglib-2.0.so.0`，缺任意一个 `import cv2` 就报错；
> `libgomp` / `libgfortran` 是 Paddle、numpy/scipy 的运行时依赖。Rocky 8 同样适用（自带的 python3.9 也能跑 Paddle 3.x）。

#### 2) 服务账号与目录（root）

```bash
sudo useradd --system --create-home --home-dir /var/lib/ocr --shell /sbin/nologin ocr
sudo mkdir -p /opt/ocr && sudo chown ocr:ocr /opt/ocr
```

- 代码必须放 `/opt/ocr`（`usr_t`，SELinux 默认放行）；放 `/root`、`/home` 下 systemd 服务会读不到。
- 模型缓存是运行用户的 `~/.paddlex`，即 `/var/lib/ocr/.paddlex`。

#### 3) 拉代码（`ocr` 身份）

私有仓库二选一。**Deploy Key（只读）推荐**：

```bash
sudo install -d -o ocr -g ocr -m 700 /var/lib/ocr/.ssh
sudo -u ocr ssh-keygen -t ed25519 -N '' -f /var/lib/ocr/.ssh/id_ed25519
sudo cat /var/lib/ocr/.ssh/id_ed25519.pub      # 粘到 GitHub → Settings → Deploy keys，不要勾 Allow write

sudo -u ocr -H ssh -o StrictHostKeyChecking=accept-new -T git@github.com   # 预置 known_hosts，退出码 1 属正常
sudo -u ocr -H git clone git@github.com:CN-John/ocr_project.git /opt/ocr/app
```

服务器出不了网 / 拉不动 GitHub 时，在本地打成 bundle 再传：

```bash
# 本地（Windows 也可）
git bundle create ocr.bundle --all
scp ocr.bundle user@server:/tmp/
# 服务器
sudo -u ocr -H git clone /tmp/ocr.bundle /opt/ocr/app
```

#### 4) 装边车（`ocr` 身份：venv + 依赖 + 预热）

```bash
sudo -u ocr -H bash -lc 'cd /opt/ocr/app/python-engine && ./install.sh --mirror --warmup-timeout 1800'
```

第 1 步已经手工装过系统库，所以这里**不加 `--sysdeps`**（`ocr` 用户没有 sudo，加了会失败）。
预热会把模型下到 `/var/lib/ocr/.paddlex`，跑完脚本会自动停掉临时进程。

#### 5) 注册 systemd（root）

```bash
cd /opt/ocr/app/python-engine
sudo ./install.sh --systemd --user ocr --no-warmup
sudo systemctl status 'ocr-engine@*'
journalctl -u 'ocr-engine@*' -f
```

`--no-warmup` 是因为第 4 步已预热；重复执行会复用 `.venv`，pip 只会做依赖检查。

#### 6) Java 服务

本地 `./build.sh` 后上传（Windows 用 Git Bash 跑，或直接 `mvn clean package -DskipTests`），服务器不需要装 Maven：

```bash
scp target/ocr-project-0.0.1-SNAPSHOT.jar user@server:/tmp/
sudo install -m 0644 -o ocr -g ocr /tmp/ocr-project-0.0.1-SNAPSHOT.jar /opt/ocr/ocr-project.jar
sudo cp /opt/ocr/app/deploy/ocr-service.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now ocr-service
```

`deploy/ocr-service.service` 里的 `WorkingDirectory=/opt/ocr`、`User=ocr`、jar 路径与这套布局正好对应。

#### 7) 防火墙 / SELinux（root）

```bash
systemctl is-active firewalld || sudo systemctl enable --now firewalld   # 最小化安装可能没装
sudo firewall-cmd --permanent --add-port=8089/tcp && sudo firewall-cmd --reload
sudo firewall-cmd --list-ports
```

- 边车只绑 `127.0.0.1:8100`，**不要**对公网放行 8100。
- SELinux 保持 enforcing 即可（自定义 unit 以 `unconfined_service_t` 跑，读 `/opt/ocr` 没问题）。
  若前面挂 Nginx 反代 8089，需要 `sudo setsebool -P httpd_can_network_connect 1`。

#### 8) 验证

```bash
curl http://127.0.0.1:8100/health                  # ready=true
curl http://127.0.0.1:8089/api/v1/ocr/health       # status=UP
```

#### 常见报错对照

| 现象 | 原因与处理 |
|---|---|
| `libGL.so.1: cannot open shared object file` | 缺 `mesa-libGL` |
| `libglib-2.0.so.0` / `libgomp.so.1` 缺失 | 缺 `glib2` / `libgomp` |
| `pip install` 卡住或 SSL 超时 | 加 `--mirror`，或 `pip config set global.index-url https://mirrors.aliyun.com/pypi/simple/` |
| systemd 启动报 `Permission denied` / 退出码 200 | 代码放在 `/root`、`/home`，或 `.venv` 属主不是 `ocr`（`chown -R ocr:ocr /opt/ocr/app`） |
| 首次请求要几十秒 | 模型仍在下载，看 `/var/lib/ocr/.paddlex` 的大小；预热没跑完就重启会重下 |
| 模型每次重启都重新下载 | 预热用户与服务用户不一致，检查 `.paddlex` 属主是否为 `ocr` |
| 8089 外部访问不通 | `firewall-cmd --list-ports` 确认 8089/tcp 已放行 |
| 找不到日志 / `error.log` 是空的 | 后台模式看 `logs/app.log`；`error.log` 只收 ERROR（没出现 ERROR 时不会生成）；systemd 看 `journalctl -u ocr-service` |
| `import paddle` 报 `GLIBC_2.xx not found` | Python/系统过旧，Rocky 8 需 ≥ 8.6，建议直接上 Rocky 9 |
| 边车日志 / Java 日志出现 `ConvertPirAttribute2RuntimeAttribute not support` | Paddle 3.x 的 PIR + oneDNN 缺陷（Xeon Gold 5115 等 CPU 会触发）；设 `OCR_ENABLE_MKLDNN=0` 重启边车，`/health` 里 `mkldnn` 应为 `false` |
| `java -jar` 报「没有主清单属性」 | jar 是普通瘦 jar，`spring-boot-maven-plugin` 的 `repackage` 没执行；确认 pom.xml 中该插件绑定了 `repackage`，并重新 `./build.sh` |
| 接口返回 415「无法解析图片内容」 | 文件实际格式与扩展名不符（最常见是 `xxx.jpg` 其实是 WebP）或文件损坏。看返回里的「文件头是…」提示：WebP/AVIF/GIF 会原样透传给边车，正常也能识别；HEIC 需先转 JPG |

#### 升级

```bash
sudo -u ocr -H git -C /opt/ocr/app pull
sudo systemctl restart 'ocr-engine@*' ocr-service
```

依赖没变就不用重跑 `install.sh`；`requirements.txt` 有改动时再执行一次第 4 步（`--no-warmup` 可跳过预热）。

## 10. 并发与容量

### 10.1 一次识别实际能并行多少

识别是 CPU-bound，而且**单个推理内部已经吃满多线程**（Paddle 默认按核数开线程），
所以"把并发调大"不等于"吞吐变大"。真正决定吞吐的是：

```
吞吐上限 ≈ 边车进程数 × 每进程推理并发 ÷ 单张耗时
```

Java 侧只有一个数字需要调：`ocr.engine.max-in-flight`，它**统一收口**四条入口
（`/recognize`、`/tasks`、`/batch`、PDF 逐页并行），所有调用都要先领一个槽位；
领不到等 5s 仍无空位就返回 **503 SERVICE_BUSY**，而不是排队到 180s 读超时。

取值建议：`max-in-flight = 边车进程数 × OCR_INFER_CONCURRENCY`，最多 +1 掩盖预处理空档；
**不要按 CPU 核数拍，也不要"反正大了不亏"**。设得比边车槽位多，多出来的请求只会在边车里排队，
排队时间会一分不少地算进调用方延迟——实测 6 路打进 1 个槽位时 P50 从 6s 拖到 122s，
还伴随大量超时。默认 16 = 边车跑 16 个进程（8100~8115），**改边车进程数要同步改这个值**。

### 10.2 边车侧

边车是**一进程一端口**：`OCR_WORKERS=4` 就是 8100、8101、8102、8103 四个独立进程，
各自一份模型、各自一个推理槽位、各自一个日志文件。

> 为什么不用 `uvicorn --workers N`：它把 N 个子进程的输出混进同一个流，某个进程起不来时
> 既看不出是哪个、也看不到它的报错；进程挂掉后它也不会补起，静默降容。实机就在
> 「4 进程卡在 3/4」上耗了两轮——日志里全是别的 worker 的输出和上一次 stop 的
> `Termination signal`，根本定位不到。改成一进程一端口后，谁慢谁死一眼可见。

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `OCR_WORKERS` | `nproc/2`，限 1~16 | 进程数 = 端口个数。每个进程一份模型（约 1.5~2GB RSS） |
| `OCR_ENGINE_PORT` | 8100 | **起始**端口，第 i 个进程用 `8100+i` |
| `OCR_CPU_THREADS` | `nproc / OCR_WORKERS`，限 1~10 | **真正生效的推理线程数**，paddlex 会用它覆盖 OMP |
| `OMP_NUM_THREADS` | `nproc / OCR_WORKERS` | 只影响 OpenCV/Pillow 解码等非 Paddle 算子，对推理无效 |
| `OCR_REC_BATCH` | 1 | 单次送进 rec 模型的行数。批处理按最长行 padding，在这里是负优化 |
| `OCR_INFER_CONCURRENCY` | 1 | 单进程内同时推理的请求数 |
| `OCR_INFER_TIMEOUT` | 60 | 排队等推理槽位的最长秒数，超时返回 503 |
| `OCR_STARTUP_TIMEOUT` | 300 | 每个进程加载完模型的最长秒数（首次下载模型时调大） |

`OCR_INFER_CONCURRENCY` 默认 1 不是保守，是**必须**：Paddle 的 predictor 不是线程安全的，
FastAPI 的同步端点跑在 40 线程池里，没有这层闸门时最多 40 个线程会同时进同一个 predictor，
轻则文字错乱、重则进程崩。想提高吞吐请加进程，不要加这个数。

32 核 / 251GB 的机器（Xeon Gold 5115，2×16C，无 GPU）：`OCR_WORKERS=16`、
`OCR_CPU_THREADS=2`（run.sh 自动算出来的就是这组），实测峰值 **0.319 张/s ≈ 27,500 张/天**。
**8 核机器自动算出来是 `OCR_WORKERS=4`**——吞吐约为 `4 ÷ 单张耗时`，想再快只能换机器、上 GPU
或换小模型，调参数没用。

Java 侧的 `ocr.engine.http.base-url` 支持逗号分隔，**数量必须与进程数一致**：

```bash
# 32 核定档：16 个端点，端口 8100~8115
export OCR_ENGINE_HTTP_BASEURL=$(printf 'http://127.0.0.1:%s,' {8100..8115} | sed 's/,$//')
export OCR_MAX_INFLIGHT=16
```

请求按轮询分发；连不上的端点会冷却 15s 并自动跳过（所以多配了地址也不会把请求打死，
但会白连一次并刷 WARN）。`/health` 里的 `engineEndpoints` 就是实际在用的地址列表，
数量对不上就是边车降容了。

`./run.sh start|restart` 会**串行启动**每个进程，并逐个等到 `/health.ready` 才继续，
最后打印「就绪 N/N」和该配的 base-url；任何进程没起来就打印它**自己那个日志文件**的末尾，
不再需要从混流日志里猜。启动总耗时 = N × 单进程加载时间，别 Ctrl+C。

注意多进程的代价：
- **内存**：每进程一份模型，16 进程约 30GB RSS（模型缓存 `~/.paddlex` 共享，不重复下载）；
- **端口**：占 8100~8115，Java 侧 base-url 漏写一个就等于少一进程的算力，
  多写一个（边车没起那么多）会白连并刷 WARN；
- **启动**：串行启动，冷启动时间约为单进程的 N 倍
  （systemd 模板单元的 `TimeoutStartSec=600` 就是给这个留的余量）；
- **改配置后必须整组重启**：`./run.sh restart` 会一起换掉所有进程，不会新旧模型混跑。

### 10.3 怎么定 `max-in-flight`

不要猜，压测扫一遍：

```bash
# 每档 20 秒，依次跑 1/2/4/8/16/32 并发
python-engine/.venv/bin/python api-test.py 你的图.jpg --sweep 20
```

输出形如：

```
 并发      QPS      P50      P95      P99    成功率
     1     0.66     1.51     1.60     1.62    100.0%
     2     1.31     1.52     1.60     1.63    100.0%
     4     2.40     1.66     1.90     2.05    100.0%
     8     2.55     3.10     5.80     6.30    100.0%
    16     2.58     6.10    11.80    13.20    100.0%
```

QPS 不再上涨、P99 开始陡增的那一档就是拐点（上面是 4 → 8 之间）。
`max-in-flight` 取拐点**之前**的值；取到拐点之后只会让所有请求一起变慢，
成功率看着还是 100%，但用户的体感已经从 1.5s 掉到 10s。

压测脚本默认给每个线程一个独立的 `X-Api-Key`（令牌桶按 key 分桶），避免 20 QPS 的单桶限流
掩盖真实能力；要专门测限流本身，加 `--respect-rate-limit`。

压测**开跑前**会先探边车 `/health`，逐个打印每个进程的 `pid / ready / infer / mkldnn`——
地址取自 Java `/health.engineEndpoints`，所以「配了 4 个地址、只起来 1 个进程」会当场报
`边车就绪 1/4`。`ready=false` 直接告警。失败响应体会跟着每档结果一起打出来，别只看状态码——
500 里写着 `识别引擎 HTTP 503: ...` 时，说明是过载排队超时，不是识别出错。

**一张典型的"看起来改坏了"的表**（8 核机器，`max-in-flight=6`，边车 1 个槽位）：

```
 并发      QPS      P50      P95      P99    成功率      状态码
    1     0.06     6.00    27.22    27.22    50.0%   200=1 500=1
    4     0.11    25.55    57.52    57.52    25.0%   200=2 500=6
   16     0.12    71.02   128.18   148.44    38.9%   200=7 500=11
   32     0.18   122.90   180.10   180.11    17.6%   0=4 200=6 500=24
```

怎么读：
- **QPS 一条水平线、P50 随并发线性上涨** → 全程只有 1 路并行，纯排队。
  `P50 ≈ 并发 × 单张耗时` 就是单槽位的铁证（32 × 6s ≈ 190s）；
- **P50 卡在 122s、500 一堆** → 边车 `OCR_INFER_TIMEOUT=120` 排队超时返回 503，
  Java 侧又把它折成 500（现在已改成原样返回 503）；
- **状态码 0** → 客户端自己等到 180s 超时（`_send` 的 timeout），比服务端的 503 还慢，
  说明有请求彻底卡死，不只是慢。

对上表这种形态，调 `max-in-flight` 没用（本来就 1 路），要动的是机器/模型，
或者干脆把 `max-in-flight` 降到 1~2，让第 2 个请求 5s 就拿到 503，而不是陪跑 2 分钟。

### 10.4 已做的三处并行

1. **PDF 逐页**：`OcrService.recognizePages` 并行提交、按 `pageNo` 回填，20 页文档从
   20×1.5s 降到约 `20/6×1.5 + 1.5` 秒；
2. **`/batch` 多文件**：独立线程池，不再一个文件接一个文件；
3. **HTTP 连接**：`HttpOcrEngine` 换成 JDK `HttpClient`（连接池 + keep-alive），
   不再每个请求新建 TCP。

两个线程池**刻意分开**：批量任务若与页任务共池，批量线程会占着线程等自己提交的页任务，
池满时互相等死。两池都用 `CallerRunsPolicy`，过载时只是变慢，不丢任务、不堆内存。

### 10.5 还差什么（P2，暂未做）

- 任务状态在内存里（`ConcurrentHashMap`），多实例部署要换 Redis；
- 令牌桶是单实例内存态，多机需要在网关或 Redis 上做；
- 边车横向扩容目前靠 Java 侧地址列表（轮询 + 15s 冷却跳过），还没有主动健康探测与权重；
  再往上是多机 + Nginx upstream。

### 10.6 定档配置与本机天花板（2026-10，Xeon Gold 5115 / 32 核 / 无 GPU）

**定档：16 进程 × 2 线程，`OCR_MAX_INFLIGHT=16`，单机 0.319 张/s ≈ 27,500 张/天。**

| 项 | 值 | 依据 |
|---|---|---|
| 进程 × 线程 | 16 × 2 | 实测 16×2 = 0.319 > 8×4 = 0.242 > 4×4 = 0.169 |
| 单张延迟 | 约 22s（45 行营业执照） | det 6.18s + rec 15.34s + 其他 0.75s |
| `OCR_REC_BATCH` | 1 | 批 8 反而要 26.1s（按最长行 padding，短行全是无效算力） |
| `OCR_ENABLE_MKLDNN` | 0 | 本机开不起来，见下条 |
| `OCR_REC_MODEL` | 空（medium） | small 有 4 处真字符错（技→鞋、海→上），tiny 连 `MA1G8BPKXG`→`MAlG8BPKXG` |

**0.319 就是本机上限**：32 个物理线程此时已 100% 占满，再加进程只会互相抢核。
剩下能动的只有一个数量级——让 AVX-512 真正生效，而这必须走 oneDNN 或 ONNX Runtime。

**oneDNN 这条路已封死**（`python-engine/tools/probe_pir0.py` 可复验）。Paddle 3.3.1 上
`enable_mkldnn=True` 必抛 `ConvertPirAttribute2RuntimeAttribute not support
[pir::ArrayAttribute<pir::DoubleAttribute>]`，这是 oneDNN kernel 侧没实现该属性转换器：

- `Config.enable_new_ir(False)` —— 报错一字不差（PIR 已是唯一 IR，该开关是空操作）；
- `Config.enable_new_executor(False)` —— `Not find predictor_id 2 / memory_optimize_pass`，直接崩；
- `FLAGS_enable_pir_api=0` —— 同上，flag 已删除。

**同样试过并否定的**：`OMP_NUM_THREADS` 对推理无效（被 `set_cpu_math_library_num_threads` 覆盖，
OMP=1 与 8 都是 13.7s）；限制 rec 输入宽度上限 320 省 28% 但会丢字（证照编号少一位、URL 整段被吞），
480/560/800 各有差异、640 零差异被判为贴着决策边界运气，故整条路径回退，不留开关。

**要继续扩，只有这三条**：① 加第二台机器——零代码，`OCR_ENGINE_HTTP_BASEURL` 加一组地址即线性翻倍，
边车改绑内网 IP 并限制来源；② 换更小的 det 模型——det 占 27% 成本且检测错误肉眼可查（行缺失/合并），
约 +10~15%，需逐行比对；③ Paddle2ONNX 导出 → ONNX Runtime——唯一能让 AVX-512 生效的路，
但需先确认 `paddle2onnx` 支持 PP-OCRv6，未验证前不算方案。

## 11. 生产注意事项

1. **任务存储**：`AsyncOcrTaskService` 用内存 Map + TTL，多实例部署需替换为 Redis/DB（只改存储实现）。
2. **限流**：令牌桶为单实例内存态，集群需网关限流或 Redis 计数。
3. **大文件**：PDF 逐页渲染，注意宿主机内存；建议按 `max-pages` 限制并前置压缩。
4. **样本驱动**：P0 离线评测仍应先做——用真实样本量化各类型基线，再决定是否需要 KIE/VLM 兜底。
5. **数据不出域**：Java 与边车均可内网部署；模型缓存目录即运行用户家目录下的 `~/.paddlex`，重启不丢。
