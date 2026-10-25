package com.john3.ocr.engine;

import com.john3.ocr.common.ErrorCode;
import com.john3.ocr.common.OcrException;
import com.john3.ocr.config.OcrProperties;
import com.john3.ocr.model.OcrImage;
import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.model.SealResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 引擎路由：按配置选择主引擎，失败时按 fallback 顺序降级，并记录告警。
 * 上层只看到一次调用，不感知降级过程。
 */
@Component
public class EngineRouter {

    private static final Logger log = LoggerFactory.getLogger(EngineRouter.class);

    private final Map<String, OcrEngine> engines = new LinkedHashMap<>();
    private final List<String> candidates = new ArrayList<>();
    private final String primaryName;
    private final InFlightGuard guard;

    public EngineRouter(List<OcrEngine> engineBeans, OcrProperties properties, InFlightGuard guard) {
        for (OcrEngine engine : engineBeans) {
            engines.put(engine.name(), engine);
        }
        this.primaryName = properties.getEngine().getPrimary();
        this.guard = guard;

        Set<String> ordered = new LinkedHashSet<>();
        ordered.add(primaryName);
        ordered.addAll(properties.getEngine().getFallback());
        ordered.addAll(engines.keySet());
        for (String name : ordered) {
            OcrEngine engine = engines.get(name);
            if (engine != null && engine.available()) {
                candidates.add(name);
            }
        }
        log.info("识别引擎初始化: primary={}, available={}, candidates={}",
                primaryName, engines.keySet(), candidates);
    }

    public RawOcrResult recognize(OcrImage image, EngineOptions options) {
        List<String> warnings = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            String name = candidates.get(i);
            try {
                // 所有入口的并发都在这里收口，见 InFlightGuard
                RawOcrResult result = guard.call(() -> engines.get(name).recognize(image, options));
                if (i > 0) {
                    warnings.add("主引擎 " + primaryName + " 不可用，本次已降级到 " + name);
                }
                result.getWarnings().addAll(0, warnings);
                return result;
            } catch (OcrException ex) {
                // 容量不足是整机级别的问题，换引擎也没用，直接上抛成 503
                if (ex.getErrorCode() == ErrorCode.SERVICE_BUSY) {
                    throw ex;
                }
                log.warn("引擎 {} 识别失败: {}", name, ex.getMessage());
                warnings.add("引擎 " + name + " 调用失败: " + ex.getMessage());
            } catch (Exception ex) {
                log.warn("引擎 {} 识别失败: {}", name, ex.getMessage());
                warnings.add("引擎 " + name + " 调用失败: " + ex.getMessage());
            }
        }
        throw new OcrException(ErrorCode.ENGINE_ERROR,
                "所有识别引擎均不可用: " + String.join(" | ", warnings));
    }

    public List<SealResult> detectSeals(OcrImage image, EngineOptions options) {
        for (String name : candidates) {
            try {
                return guard.call(() -> engines.get(name).detectSeals(image, options));
            } catch (OcrException ex) {
                if (ex.getErrorCode() == ErrorCode.SERVICE_BUSY) {
                    throw ex;
                }
                log.warn("引擎 {} 印章检测失败: {}", name, ex.getMessage());
            } catch (Exception ex) {
                log.warn("引擎 {} 印章检测失败: {}", name, ex.getMessage());
            }
        }
        return new ArrayList<>();
    }

    public String primaryName() {
        return primaryName;
    }

    public Set<String> availableEngines() {
        return new LinkedHashSet<>(candidates);
    }

    /**
     * 主引擎的端点列表，供健康检查展示。
     * 边车跑 N 个进程时这里是 N 个地址（8100、8101…），少一个就说明边车降容了。
     */
    public List<String> primaryEndpoints() {
        OcrEngine engine = engines.get(primaryName);
        if (engine instanceof HttpOcrEngine httpEngine) {
            return httpEngine.endpoints();
        }
        return new ArrayList<>();
    }
}
