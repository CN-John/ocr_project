package com.john3.ocr.controller;

import com.john3.ocr.common.ErrorCode;
import com.john3.ocr.common.OcrException;
import com.john3.ocr.common.RequestContext;
import com.john3.ocr.dto.BatchResponse;
import com.john3.ocr.dto.OcrTask;
import com.john3.ocr.dto.RecognizeResponse;
import com.john3.ocr.dto.SummaryResponse;
import com.john3.ocr.engine.EngineRouter;
import com.john3.ocr.engine.InFlightGuard;
import com.john3.ocr.model.PageResult;
import com.john3.ocr.parser.DocTypes;
import com.john3.ocr.parser.ParserRegistry;
import com.john3.ocr.service.AsyncOcrTaskService;
import com.john3.ocr.service.OcrService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * 唯一对外入口：文件进、结构化数据出。
 * 业务规则不在此实现，调用方基于 pages / fields 自行处理。
 *
 * <p>鉴权：开启 {@code ocr.security.enabled} 后，除 {@code /health}、{@code /doc-types} 外的所有
 * {@code /api/**} 接口都要求请求头 {@code X-Api-Key} 命中白名单（见 {@code application.yml} 的
 * {@code ocr.security.api-keys}），否则返回 401。</p>
 */
@RestController
@RequestMapping("/api/v1/ocr")
public class OcrController {

    private final OcrService ocrService;
    private final AsyncOcrTaskService taskService;
    private final EngineRouter engineRouter;
    private final ParserRegistry parserRegistry;
    private final InFlightGuard inFlightGuard;
    private final ExecutorService batchExecutor;

    public OcrController(OcrService ocrService, AsyncOcrTaskService taskService,
                         EngineRouter engineRouter, ParserRegistry parserRegistry,
                         InFlightGuard inFlightGuard,
                         @Qualifier("batchExecutor") ExecutorService batchExecutor) {
        this.ocrService = ocrService;
        this.taskService = taskService;
        this.engineRouter = engineRouter;
        this.parserRegistry = parserRegistry;
        this.inFlightGuard = inFlightGuard;
        this.batchExecutor = batchExecutor;
    }

    /**
     * 通用识别：单个图片/PDF，识别后按 docType 抽取结构化字段。
     *
     * @param file     必填。待识别文件（图片或 PDF）。支持的格式见 {@code application.yml} 的
     *                {@code ocr.preprocess.allowed-suffixes} / {@code allowed-content-types}；
     *                单文件大小受 {@code ocr.limits.max-file-size} 限制。
     * @param docType 选填。文档类型，取值见 {@code GET /doc-types}（如 business_license / id_card / invoice）。
     *                省略或传 {@code auto} 时由服务自动分类，并把判定结果写回响应 {@code docType}。
     * @param params  选填。识别开关 JSON 字符串（见 §5.2），字段包括：
     *                {@code returnWords}、{@code returnBoxes}、{@code language}、
     *                {@code enableTable}/{@code enableSeal}、
     *                {@code minConfidence}、{@code fieldMapping}、{@code extra}。
     * @return 统一识别结果（code / pages / fields / warnings 等）
     */
    @PostMapping(value = "/recognize", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public RecognizeResponse recognize(@RequestPart("file") MultipartFile file,
                                       @RequestParam(value = "docType", required = false) String docType,
                                       @RequestParam(value = "params", required = false) String params)
            throws IOException {
        return ocrService.recognizeJson(file.getBytes(), file.getOriginalFilename(), file.getContentType(),
                docType, params, null);
    }

    /**
     * 精简识别：只要「关键有用的信息」，不要 words 明细与坐标。
     * <p>
     * 与 {@code /recognize} 同一套参数与识别链路，只是返回体裁到
     * {@code docType / fields / text / warnings}，响应体积通常只有完整结果的百分之几到三分之一。
     *
     * @param file    必填。待识别文件（图片或 PDF）。
     * @param docType 选填。语义同 {@code /recognize}，省略时自动分类。
     * @param params  选填。识别开关 JSON 字符串；{@code returnWords} 会被忽略（内部需要拼 text）。
     * @return 精简结果（不含 pages / words / 坐标 / 表格 / 印章明细）
     */
    @PostMapping(value = "/summary", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public SummaryResponse summary(@RequestPart("file") MultipartFile file,
                                   @RequestParam(value = "docType", required = false) String docType,
                                   @RequestParam(value = "params", required = false) String params)
            throws IOException {
        return ocrService.recognizeSummary(file.getBytes(), file.getOriginalFilename(),
                file.getContentType(), docType, params, null);
    }

    /**
     * 批量识别：同一请求内的所有文件共享 docType 与 params；单文件失败不影响整批，
     * 失败的条目会出现在 {@code items} 里并带对应错误码。
     *
     * @param files   选填（为空时报 400）。一个或多个待识别文件，键名固定为 {@code files}（可重复出现）。
     * @param docType 选填。作用于整批的统一文档类型；传 {@code auto} 或不传时按文件逐个自动分类。
     * @param params  选填。作用于整批的统一识别开关 JSON 字符串，语义同 {@code /recognize} 的 params。
     * @return 批量结果（total / success / failed / items[]）
     */
    @PostMapping(value = "/batch", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public BatchResponse batch(@RequestParam(value = "files", required = false) MultipartFile[] files,
                               @RequestParam(value = "docType", required = false) String docType,
                               @RequestParam(value = "params", required = false) String params) {
        if (files == null || files.length == 0) {
            throw new OcrException(ErrorCode.BAD_REQUEST, "请通过 files 字段上传至少一个文件");
        }
        BatchResponse response = new BatchResponse();
        String parentRequestId = RequestContext.currentRequestId();
        response.setRequestId(parentRequestId);
        response.setTotal(files.length);

        // 文件级并行：多文件同时提交，结果按提交顺序回填，保证响应顺序与上传顺序一致。
        // 并发上限仍由 InFlightGuard 收口，这里只是不再让 10 个文件排成一列。
        // 单文件不进池：池队列没有超时，排进去就绕开了 InFlightGuard 的 503 快速失败，
        // 过载时会一直占着 Tomcat 线程干等（原因详见 OcrService#recognizePages 的注释）。
        List<Future<BatchResponse.BatchItem>> futures = new ArrayList<>(files.length);
        for (MultipartFile file : files) {
            if (files.length == 1) {
                futures.add(CompletableFuture.completedFuture(
                        recognizeOne(file, docType, params, parentRequestId)));
            } else {
                futures.add(batchExecutor.submit(() -> recognizeOne(file, docType, params, parentRequestId)));
            }
        }

        for (int i = 0; i < futures.size(); i++) {
            String fileName = files[i].getOriginalFilename();
            BatchResponse.BatchItem item;
            try {
                item = futures.get(i).get();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                futures.forEach(future -> future.cancel(true));
                throw new OcrException(ErrorCode.INTERNAL_ERROR, "批量识别被中断");
            } catch (ExecutionException ex) {
                Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                if (cause instanceof OcrException
                        && ((OcrException) cause).getErrorCode() == ErrorCode.SERVICE_BUSY) {
                    futures.forEach(future -> future.cancel(true));
                    throw (OcrException) cause;
                }
                item = new BatchResponse.BatchItem(fileName, ErrorCode.INTERNAL_ERROR.getCode(),
                        "处理失败: " + cause.getMessage(), null);
            }
            response.getItems().add(item);
            if ("200".equals(item.getCode())) {
                response.setSuccess(response.getSuccess() + 1);
            } else {
                response.setFailed(response.getFailed() + 1);
            }
        }
        if (response.getFailed() > 0) {
            response.setMsg(response.getSuccess() + " 个成功，" + response.getFailed() + " 个失败");
        }
        return response;
    }

    /** 批量里的单个文件：异常收敛成 BatchItem，不打断其余文件。 */
    private BatchResponse.BatchItem recognizeOne(MultipartFile file, String docType,
                                                 String params, String requestId) {
        String fileName = file.getOriginalFilename();
        try {
            RecognizeResponse result = ocrService.recognizeJson(file.getBytes(), fileName,
                    file.getContentType(), docType, params, requestId);
            return new BatchResponse.BatchItem(fileName, "200", "success", result);
        } catch (OcrException ex) {
            return new BatchResponse.BatchItem(fileName,
                    ex.getErrorCode().getCode(), ex.getMessage(), null);
        } catch (IOException ex) {
            return new BatchResponse.BatchItem(fileName,
                    ErrorCode.INTERNAL_ERROR.getCode(), "读取上传文件失败: " + ex.getMessage(), null);
        }
    }

    /**
     * 提交异步任务：文件入队后立即返回 {@code taskId}（HTTP 202），不阻塞等待识别完成；
     * 调用方随后通过 {@code GET /tasks/{taskId}} 轮询结果。
     *
     * @param file     必填。待识别文件（图片或 PDF），语义同 {@code /recognize} 的 file。
     * @param docType 选填。文档类型，语义同 {@code /recognize} 的 docType。
     * @param params  选填。识别开关 JSON 字符串，语义同 {@code /recognize} 的 params。
     * @return 任务句柄（taskId / status / submitTime 等），状态初始为 {@code PENDING} 或 {@code RUNNING}。
     */
    @PostMapping(value = "/tasks", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<OcrTask> createTask(@RequestPart("file") MultipartFile file,
                                              @RequestParam(value = "docType", required = false) String docType,
                                              @RequestParam(value = "params", required = false) String params)
            throws IOException {
        OcrTask task = taskService.submit(file.getBytes(), file.getOriginalFilename(),
                file.getContentType(), docType, params, RequestContext.currentRequestId());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(task);
    }

    /**
     * 查询异步任务结果。任务未完成时返回当前状态（PENDING/RUNNING）；
     * 完成后 {@code result} 字段为完整的识别结果（结构与 {@code /recognize} 响应一致）。
     *
     * @param taskId 必填（路径参数）。{@code POST /tasks} 返回的 taskId。
     * @return 任务当前状态与结果；taskId 不存在时返回 404。
     */
    @GetMapping("/tasks/{taskId}")
    public OcrTask getTask(@PathVariable("taskId") String taskId) {
        return taskService.get(taskId);
    }

    /**
     * 健康检查：不鉴权、不限流。返回服务状态、主引擎、可用引擎、已注册文档类型与运行中任务数，
     * 用于探活与边缘车/Paser 状态的快速排查。
     * 无任何请求参数。
     */
    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("service", "ocr-service");
        body.put("primaryEngine", engineRouter.primaryName());
        body.put("availableEngines", engineRouter.availableEngines());
        body.put("docTypes", DocTypes.list());
        body.put("runningTasks", taskService.runningTasks());
        body.put("engineInFlight", inFlightGuard.inFlight());
        body.put("engineMaxInFlight", inFlightGuard.maxConcurrent());
        // 边车端点：多进程边车 = 多个端口。数量对不上就是有进程没起来或在启动中被跳过
        body.put("engineEndpoints", engineRouter.primaryEndpoints());
        // 累计值：单看 inFlight 永远是 0（health 是另一个请求），
        // 要看闸门是否真的在起作用得看这三个数
        body.put("engineCalls", inFlightGuard.totalCalls());
        body.put("engineQueued", inFlightGuard.totalWaited());
        body.put("engineRejected", inFlightGuard.totalRejected());
        body.put("time", System.currentTimeMillis());
        return body;
    }

    /**
     * 能力清单：列出所有文档类型及其 Parser 注册情况、是否需要印章/表格检测，方便接入方自检能力边界。
     * 无任何请求参数（也不受鉴权/限流影响，同 health）。
     */
    @GetMapping("/doc-types")
    public Map<String, Object> docTypes() {
        Map<String, Object> body = new LinkedHashMap<>();
        List<Map<String, Object>> types = new ArrayList<>();
        for (String docType : DocTypes.list()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("docType", docType);
            item.put("parserRegistered", parserRegistry.find(docType).isPresent());
            item.put("sealDetection", DocTypes.needsSealDetection(docType));
            item.put("table", DocTypes.needsTable(docType));
            types.add(item);
        }
        body.put("types", types);
        body.put("auto", true);
        return body;
    }

    /**
     * 读取异步任务的纯文本视图：按页返回每页拼接后的全文，便于快速预览，
     * 不改变统一 Schema（不含坐标/字段）。任务未完成时 {@code pages} 为空。
     *
     * @param taskId 必填（路径参数）。{@code POST /tasks} 返回的 taskId；不存在时返回 404。
     * @return 任务状态与按页文本数组（pages[]）。
     */
    @GetMapping("/tasks/{taskId}/text")
    public Map<String, Object> taskText(@PathVariable("taskId") String taskId) {
        OcrTask task = taskService.get(taskId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taskId", taskId);
        body.put("status", task.getStatus());
        List<String> texts = new ArrayList<>();
        if (task.getResult() != null) {
            for (PageResult page : task.getResult().getPages()) {
                texts.add(page.text());
            }
        }
        body.put("pages", texts);
        return body;
    }
}
