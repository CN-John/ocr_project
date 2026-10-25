package com.john3.ocr.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.john3.ocr.classify.Classification;
import com.john3.ocr.classify.DocTypeClassifier;
import com.john3.ocr.common.ErrorCode;
import com.john3.ocr.common.OcrException;
import com.john3.ocr.common.RequestContext;
import com.john3.ocr.config.OcrProperties;
import com.john3.ocr.dto.RecognizeParams;
import com.john3.ocr.dto.RecognizeResponse;
import com.john3.ocr.dto.SummaryResponse;
import com.john3.ocr.engine.EngineOptions;
import com.john3.ocr.engine.EngineRouter;
import com.john3.ocr.model.OcrImage;
import com.john3.ocr.model.OcrWord;
import com.john3.ocr.model.PageResult;
import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.model.SealResult;
import com.john3.ocr.parser.DocTypes;
import com.john3.ocr.parser.ParseOptions;
import com.john3.ocr.parser.ParserRegistry;
import com.john3.ocr.parser.support.DocLayout;
import com.john3.ocr.preprocess.FilePreprocessor;
import com.john3.ocr.preprocess.PreprocessResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * 识别编排：校验 → 预处理 → 通用识别 → (auto 分类) → 类型解析 → 统一 Schema 组装。
 * 业务判断（名称比对、金额校验、风险拦截）不在此层，也不在本服务内。
 */
@Service
public class OcrService {

    private static final Logger log = LoggerFactory.getLogger(OcrService.class);

    private final FilePreprocessor preprocessor;
    private final EngineRouter engineRouter;
    private final ParserRegistry parserRegistry;
    private final DocTypeClassifier classifier;
    private final OcrProperties properties;
    private final ObjectMapper objectMapper;
    private final ExecutorService pageExecutor;

    public OcrService(FilePreprocessor preprocessor, EngineRouter engineRouter,
                      ParserRegistry parserRegistry, DocTypeClassifier classifier,
                      OcrProperties properties, ObjectMapper objectMapper,
                      @Qualifier("pageExecutor") ExecutorService pageExecutor) {
        this.preprocessor = preprocessor;
        this.engineRouter = engineRouter;
        this.parserRegistry = parserRegistry;
        this.classifier = classifier;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.pageExecutor = pageExecutor;
    }

    /**
     * 供 HTTP 层使用的入口：params 是 JSON 字符串，解析后走
     * {@link #recognize(byte[], String, String, String, RecognizeParams, String)}。
     * <p>
     * 不叫 {@code recognize} 是为了避免与解析后的重载在传 {@code null} 时产生歧义
     * （两个重载仅第 5 个参数类型不同，字面量 {@code null} 会同时匹配）。
     */
    public RecognizeResponse recognizeJson(byte[] data, String fileName, String contentType,
                                           String docTypeParam, String paramsJson, String requestId) {
        return recognize(data, fileName, contentType, docTypeParam,
                RecognizeParams.fromJson(paramsJson, objectMapper), requestId);
    }

    public RecognizeResponse recognize(byte[] data, String fileName, String contentType,
                                       String docTypeParam, RecognizeParams params, String requestId) {
        long start = System.currentTimeMillis();
        String effectiveRequestId = requestId == null ? RequestContext.currentRequestId() : requestId;
        // 直接调用（如单测、内部复用）时可能不传 params，统一兜到默认值
        RecognizeParams effectiveParams = params == null ? RecognizeParams.defaultParams() : params;

        validateFile(data, fileName, contentType);

        String docType = DocTypes.normalize(docTypeParam);
        if (!DocTypes.isKnown(docType)) {
            throw new OcrException(ErrorCode.UNSUPPORTED_DOC_TYPE,
                    "不支持的文档类型: " + docTypeParam + "，可选值: " + DocTypes.list());
        }

        PreprocessResult preprocessed = preprocessor.toImages(data, fileName, contentType);
        Set<String> warnings = new LinkedHashSet<>(preprocessed.getWarnings());

        EngineOptions engineOptions = buildOptions(docType, effectiveParams);
        RawOcrResult raw = recognizePages(preprocessed.getImages(), engineOptions, warnings);
        if (raw.getPages().isEmpty()) {
            throw new OcrException(ErrorCode.ENGINE_ERROR, "全部页面识别失败: " + String.join(" | ", warnings));
        }
        // 印章专类：主识别未带印章结果时，走引擎的独立印章检测通道
        if (DocTypes.SEAL.equals(docType) && engineOptions.isEnableSeal()
                && raw.getPages().stream().allMatch(page -> page.getSeals().isEmpty())) {
            List<SealResult> seals = engineRouter.detectSeals(preprocessed.getImages().get(0), engineOptions);
            if (!seals.isEmpty()) {
                raw.getPages().get(0).setSeals(seals);
            }
        }

        if (DocTypes.AUTO.equals(docType)) {
            Classification classification = classifier.classify(raw);
            docType = classification.getDocType();
            if (classification.getConfidence() < 0.6) {
                warnings.add("自动分类置信度较低(" + classification.getConfidence() + ")，已按 "
                        + docType + " 解析，建议调用方复核");
            }
            log.debug("auto 分类 {} confidence={} scores={}",
                    docType, classification.getConfidence(), classification.getScores());
        }

        Map<String, Object> fields = parseFields(docType, raw, effectiveParams, warnings);
        fields = effectiveParams.applyMapping(fields);

        List<PageResult> pages = new ArrayList<>(raw.getPages());
        pages.sort(Comparator.comparingInt(PageResult::getPageNo));
        if (!effectiveParams.isReturnWords()) {
            for (PageResult page : pages) {
                page.setWords(new ArrayList<>());
            }
        } else if (!effectiveParams.isReturnBoxes()) {
            for (PageResult page : pages) {
                for (OcrWord word : page.getWords()) {
                    word.setBox(null);
                }
            }
        }

        if (fields.values().stream().noneMatch(v -> v != null)) {
            warnings.add("未抽取到类型化字段，调用方可直接消费 pages[].words 自行解析");
        }

        RecognizeResponse response = new RecognizeResponse();
        response.setRequestId(effectiveRequestId);
        response.setDocType(docType);
        response.setEngine(raw.getEngine());
        response.setPageCount(pages.size());
        response.setPages(pages);
        response.setFields(fields);
        response.setWarnings(new ArrayList<>(warnings));
        long elapsedMs = System.currentTimeMillis() - start;
        double elapsedSeconds = Math.round(elapsedMs / 10.0) / 100.0;
        response.setElapsedSeconds(elapsedSeconds);
        log.info("识别完成 requestId={} docType={} pages={} engine={} fields={} 耗时={}s",
                effectiveRequestId, docType, pages.size(), raw.getEngine(), fields.size(),
                String.format("%.2f", elapsedSeconds));
        return response;
    }

    /**
     * 精简识别：与 {@link #recognize} 走同一条链路，只把「关键有用」的部分返回——
     * 类型、结构化字段、纯文本，丢掉 words 明细与所有坐标。
     * <p>
     * 内部强制保留 words（解析和拼文本都要用），但不会出现在返回值里，所以响应体只是完整结果的零头。
     */
    public SummaryResponse recognizeSummary(byte[] data, String fileName, String contentType,
                                            String docTypeParam, String paramsJson, String requestId) {
        RecognizeParams params = RecognizeParams.fromJson(paramsJson, objectMapper);
        params.setReturnWords(true);
        RecognizeResponse full = recognize(data, fileName, contentType, docTypeParam, params, requestId);

        SummaryResponse summary = new SummaryResponse();
        summary.setRequestId(full.getRequestId());
        summary.setDocType(full.getDocType());
        summary.setEngine(full.getEngine());
        summary.setPageCount(full.getPageCount());
        summary.setFields(full.getFields());
        summary.setWarnings(full.getWarnings());
        summary.setText(joinText(full.getPages()));
        summary.setElapsedSeconds(full.getElapsedSeconds());
        return summary;
    }

    /** 按版面阅读顺序拼接多页纯文本，页间空一行。 */
    private String joinText(List<PageResult> pages) {
        StringBuilder sb = new StringBuilder();
        for (PageResult page : pages) {
            String text = DocLayout.of(page.getWords()).text();
            if (text.isBlank()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("\n\n");
            }
            sb.append(text);
        }
        return sb.toString();
    }

    /**
     * 逐页识别。单页（绝大多数同步请求）直接在请求线程上跑；多页（PDF）才提交到池里并行，仍按页序汇总。
     * <p>
     * 单页为什么不进池：池子的队列（{@code queue-capacity}，默认 32）**没有超时**，
     * 请求一旦排进队列就在那里干等，根本走不到 {@code InFlightGuard} 的
     * {@code tryAcquire(acquireTimeoutMs)}，于是过载时既拿不到 503 快速失败，
     * 又一直占着 Tomcat 线程——实测 16 并发单图时有 12 个请求在队列里躺满 180 秒、
     * 最终以客户端超时（状态码 0）收场，而 engineRejected 一个都没有。
     * 走内联后每个请求直接面对闸门：5 秒拿不到槽位就 503，不占线程傻等。
     * <p>
     * 多页保留池子是因为一个 PDF 本来就要跑 N 批，并行是它的固有收益；
     * 并行度由池子大小限制，真正能同时打到边车的数量由 {@code InFlightGuard} 收口。
     * <p>
     * 容量不足（503）时整单失败而不是记一条 warning：那是全机过载，
     * 把半截结果当成功返回会更难排查。
     */
    private RawOcrResult recognizePages(List<OcrImage> images, EngineOptions options, Set<String> warnings) {
        RawOcrResult aggregated = new RawOcrResult();
        aggregated.setEngine(engineRouter.primaryName());

        if (images.size() == 1) {
            OcrImage image = images.get(0);
            RawOcrResult pageResult = engineRouter.recognize(image, options);
            aggregated.setEngine(pageResult.getEngine());
            warnings.addAll(pageResult.getWarnings());
            for (PageResult page : pageResult.getPages()) {
                page.setPageNo(image.getPageNo());
                aggregated.getPages().add(page);
            }
            return aggregated;
        }

        int failed = 0;

        List<Future<RawOcrResult>> futures = new ArrayList<>(images.size());
        for (OcrImage image : images) {
            futures.add(pageExecutor.submit(() -> engineRouter.recognize(image, options)));
        }

        for (int i = 0; i < futures.size(); i++) {
            OcrImage image = images.get(i);
            try {
                RawOcrResult pageResult = futures.get(i).get();
                aggregated.setEngine(pageResult.getEngine());
                warnings.addAll(pageResult.getWarnings());
                for (PageResult page : pageResult.getPages()) {
                    page.setPageNo(image.getPageNo());
                    aggregated.getPages().add(page);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                futures.forEach(future -> future.cancel(true));
                throw new OcrException(ErrorCode.INTERNAL_ERROR, "逐页识别被中断");
            } catch (ExecutionException ex) {
                Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                if (cause instanceof OcrException && ((OcrException) cause).getErrorCode() == ErrorCode.SERVICE_BUSY) {
                    futures.forEach(future -> future.cancel(true));
                    throw (OcrException) cause;
                }
                failed++;
                warnings.add("第 " + image.getPageNo() + " 页识别失败: " + cause.getMessage());
            }
        }
        if (failed > 0 && !aggregated.getPages().isEmpty()) {
            warnings.add("共 " + images.size() + " 页，其中 " + failed + " 页识别失败");
        }
        return aggregated;
    }

    private Map<String, Object> parseFields(String docType, RawOcrResult raw,
                                            RecognizeParams params, Set<String> warnings) {
        try {
            ParseOptions options = ParseOptions.defaults()
                    .setMinConfidence(params.getMinConfidence())
                    .setExtra(params.getExtra())
                    .setWarningSink(warnings::add);
            return parserRegistry.parse(docType, raw, options);
        } catch (OcrException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("字段解析失败 docType={}", docType, ex);
            warnings.add("字段解析失败: " + ex.getMessage());
            return new java.util.LinkedHashMap<>();
        }
    }

    private EngineOptions buildOptions(String docType, RecognizeParams params) {
        boolean auto = DocTypes.AUTO.equals(docType);
        EngineOptions options = EngineOptions.defaults()
                .setLanguage(params.getLanguage())
                .setReturnBoxes(params.isReturnBoxes())
                .setMinConfidence(params.getMinConfidence())
                .setExtra(params.getExtra());
        options.setEnableSeal(params.getEnableSeal() != null
                ? params.getEnableSeal()
                : DocTypes.needsSealDetection(docType));
        options.setEnableTable(params.getEnableTable() != null
                ? params.getEnableTable()
                : DocTypes.needsTable(docType));
        if (auto) {
            options.setEnableTable(true);
        }
        return options;
    }

    private void validateFile(byte[] data, String fileName, String contentType) {
        if (data == null || data.length == 0) {
            throw new OcrException(ErrorCode.BAD_REQUEST, "上传文件为空");
        }
        if (data.length > properties.getLimits().getMaxFileBytes()) {
            throw new OcrException(ErrorCode.PAYLOAD_TOO_LARGE,
                    "文件大小 " + data.length + " 字节，超过上限 "
                            + properties.getLimits().getMaxFileBytes() + " 字节");
        }
        String extension = extensionOf(fileName);
        if (extension.isEmpty()) {
            extension = extensionOfContentType(contentType);
        }
        List<String> allowed = properties.getLimits().getAllowedExtensions();
        if (!allowed.contains(extension)) {
            throw new OcrException(ErrorCode.UNSUPPORTED_MEDIA_TYPE,
                    "不支持的文件类型: " + (extension.isEmpty() ? "unknown" : extension)
                            + "，仅支持 " + allowed);
        }
    }

    private String extensionOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        int index = fileName.lastIndexOf('.');
        if (index < 0 || index == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(index + 1).toLowerCase(Locale.ROOT);
    }

    private String extensionOfContentType(String contentType) {
        if (contentType == null) {
            return "";
        }
        String value = contentType.toLowerCase(Locale.ROOT);
        if (value.contains("pdf")) {
            return "pdf";
        }
        if (value.contains("jpeg") || value.contains("jpg")) {
            return "jpg";
        }
        if (value.contains("png")) {
            return "png";
        }
        if (value.contains("bmp")) {
            return "bmp";
        }
        if (value.contains("tiff")) {
            return "tiff";
        }
        if (value.contains("webp")) {
            return "webp";
        }
        return "";
    }
}
