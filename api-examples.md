# OCR 后端接口自测示例

本文给出 **Java 后端（`ocr-service`）** 全部对外接口的本地自测方法。后端默认端口 `8089`，
调用前需保证：

1. Java 后端已启动（默认 `http://localhost:8089`）。
2. PaddleOCR 边车已启动（默认 `http://127.0.0.1:8100`），否则识别类接口会报 500。
3. `application.yml` 中 `ocr.security.enabled=false`（默认）时无需鉴权；
   若开启，所有 `/api/**` 接口（除 `/health`、`/doc-types`）都要带请求头 `X-Api-Key`。

> 自测用图片/PDF 需自行准备（仓库不含样例）。下文以 `营业执照.jpg` 为例，请替换为你本机的文件路径。
> **所有 curl 示例均为单行**，可直接粘贴到 Windows `cmd` / PowerShell / bash 执行。
> 原因：Windows 的 `cmd` 不认 bash 的 `\` 续行（会漏带 `file` 直接发请求 → 500）。
> 若图片不在当前目录，建议用绝对路径：`file=@D:/workspace/ocr-project/营业执照.jpg`。

---

## 1. 健康检查（无需鉴权 / 不限流）

```bash
curl -s http://localhost:8089/api/v1/ocr/health
```

返回示例：

```json
{
  "status": "UP",
  "service": "ocr-service",
  "primaryEngine": "http",
  "availableEngines": ["http"],
  "docTypes": ["business_license", "id_card", "driver_license", "vehicle_license",
               "plate", "bank_card", "invoice", "seal", "table", "handwriting", "general"],
  "runningTasks": 0,
  "time": 1760925600000
}
```

---

## 2. 能力清单（无需鉴权 / 不限流）

```bash
curl -s http://localhost:8089/api/v1/ocr/doc-types
```

返回示例：

```json
{
  "types": [
    {"docType": "business_license", "parserRegistered": true, "sealDetection": false, "table": false},
    {"docType": "invoice",          "parserRegistered": true, "sealDetection": false, "table": true},
    ...
  ],
  "auto": true
}
```

---

## 3. 通用识别（单文件，指定类型）

| 参数 | 必填 | 含义 |
|------|------|------|
| `file`    | 是 | 待识别图片/PDF（multipart 表单字段名固定 `file`） |
| `docType` | 否 | 文档类型，见 `/doc-types`；省略或 `auto` 时自动分类 |
| `params`  | 否 | 识别开关 JSON（见第 9 节） |

```bash
curl -s -X POST http://localhost:8089/api/v1/ocr/recognize -F "file=@营业执照.jpg" -F "docType=business_license"
```

---

## 4. 通用识别（自动分类）

不传 `docType` 即由服务判定类型并写回响应：

```bash
curl -s -X POST http://localhost:8089/api/v1/ocr/recognize -F "file=@某图片.png"
```

---

## 5. 通用识别（带识别开关 params）

`params` 为 JSON 字符串，常用字段：`returnWords`（是否返回字词级结果）、
`returnBoxes`（是否返回坐标框）、`language`（识别语言，如 `ch`）、
`enableTable` / `enableSeal`（表格/印章检测）、
`minConfidence`（最低置信度阈值）。

```bash
# Windows cmd：JSON 内部双引号用 \" 转义（整体单行，无续行）
curl -s -X POST http://localhost:8089/api/v1/ocr/recognize -F "file=@发票.jpg" -F "docType=invoice" -F "params={\"returnWords\":true,\"returnBoxes\":false,\"language\":\"ch\"}"
```

```bash
# bash / PowerShell：用单引号包裹 JSON 避免转义（同样单行）
curl -s -X POST http://localhost:8089/api/v1/ocr/recognize -F "file=@发票.jpg" -F "docType=invoice" -F 'params={"returnWords":true,"returnBoxes":false,"language":"ch"}'
```

---

## 6. 批量识别（同一请求多文件）

| 参数 | 必填 | 含义 |
|------|------|------|
| `files`   | 是 | 一个或多个文件，表单字段名固定 `files`（可重复） |
| `docType` | 否 | 作用于整批的统一类型；`auto`/空则逐文件分类 |
| `params`  | 否 | 作用于整批的统一开关，语义同 §5 |

单个失败不影响整批，失败项会出现在 `items` 并带错误码。

```bash
curl -s -X POST http://localhost:8089/api/v1/ocr/batch -F "files=@a.jpg" -F "files=@b.jpg" -F "docType=auto"
```

---

## 7. 提交异步任务（立即返回 taskId，HTTP 202）

| 参数 | 必填 | 含义 |
|------|------|------|
| `file`    | 是 | 待识别文件，语义同 §3 |
| `docType` | 否 | 文档类型，语义同 §3 |
| `params`  | 否 | 识别开关 JSON，语义同 §5 |

```bash
curl -s -X POST http://localhost:8089/api/v1/ocr/tasks -F "file=@营业执照.jpg" -F "docType=auto"
```

返回示例：

```json
{"taskId":"a1b2c3...","status":"PENDING","submitTime":1760925600000,"result":null}
```

---

## 8. 查询异步任务结果 / 纯文本

```bash
# 查结构化结果（未完成时仅返回状态；完成后 result 结构与 /recognize 一致）
curl -s http://localhost:8089/api/v1/ocr/tasks/<taskId>
# 查按页拼接的纯文本（快速预览，不含坐标/字段）
curl -s http://localhost:8089/api/v1/ocr/tasks/<taskId>/text
```

> `<taskId>` 替换为 §7 返回的 `taskId`。任务不存在返回 404。

---

## 9. 识别开关 params 字段说明

| 字段 | 类型 | 默认 | 说明 |
|------|------|------|------|
| `returnWords`    | bool | false | 返回字词级文本与置信度 |
| `returnBoxes`    | bool | false | 返回文本框坐标 |
| `language`       | str  | `ch`  | 识别语言（如 `ch` / `en` / `ch+en`） |
| `enableTable`    | bool | false | 启用表格结构化（PP-StructureV3） |
| `enableSeal`     | bool | false | 启用印章检测 |
| `minConfidence`  | num  | 0.0   | 低于该置信度的字词过滤掉 |
| `fieldMapping`   | obj  | —     | 字段名映射（输出重命名） |
| `extra`          | obj  | —     | 引擎私有扩展参数透传 |

---

## 10. 鉴权用法（当 `ocr.security.enabled=true`）

所有 `/api/**` 接口（除 `/health`、`/doc-types`、以及 `/api/v1/admin/**`）需带 `X-Api-Key` 请求头：

```bash
curl -s -H "X-Api-Key: YOUR_API_KEY" -X POST http://localhost:8089/api/v1/ocr/recognize -F "file=@营业执照.jpg" -F "docType=business_license"
```

API Key 是真正的「调用限制」维度：**每个 key 用自己的限流 QPS/突发，并可叠加每日配额与过期时间**，
彼此互不影响。密钥可在 `application.yml` 的 `ocr.security.api-keys`（明文列表，快速起服务）或
`ocr.security.key-specs`（带元数据，逐键限额/配额/过期）中配置，也可在运行时经管理接口创建/吊销
（详见 README §5.6，接口在 `/api/v1/admin/keys`，由 `X-Admin-Key` 保护）。

不开启鉴权时，限流回退为按客户端 IP 的全局令牌桶（默认 20 QPS / 40 突发）。


---

## 11. 一键自测脚本

仓库根目录附带了两个脚本，免去逐条手敲：

- **Windows**：`test-api.bat 营业执照.jpg business_license`
- **Linux / macOS / 容器**：`bash test-api.sh 营业执照.jpg business_license`
- **Python（无需第三方库）**：`python api-test.py 营业执照.jpg --doc-type business_license --all`

脚本会自动依次跑：健康检查 → 能力清单 → 通用识别 → 自动分类 → 批量 → 异步提交 + 轮询。
