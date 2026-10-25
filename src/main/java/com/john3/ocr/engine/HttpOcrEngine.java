package com.john3.ocr.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.john3.ocr.common.ErrorCode;
import com.john3.ocr.common.OcrException;
import com.john3.ocr.config.OcrProperties;
import com.john3.ocr.model.BoundingBox;
import com.john3.ocr.model.OcrImage;
import com.john3.ocr.model.OcrWord;
import com.john3.ocr.model.PageResult;
import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.model.SealResult;
import com.john3.ocr.model.TableResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * 通过 HTTP 调用 PaddleOCR 边车（python-engine）的引擎实现。
 * <p>
 * 之所以走边车而非 JNI：Python 侧模型升级/换引擎不影响 JVM 稳定性，也便于 GPU 独立扩容。
 */
@Component
public class HttpOcrEngine implements OcrEngine {

    private static final Logger log = LoggerFactory.getLogger(HttpOcrEngine.class);

    private final OcrProperties properties;
    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate;
    /**
     * 边车地址列表。支持逗号分隔多个：边车跑 N 个进程时是 N 个端口
     * （8100、8101…），每个进程一份模型、各自一个推理槽位。
     */
    private final List<String> endpoints;
    private final AtomicInteger cursor = new AtomicInteger();
    /**
     * 每个端点的冷却截止时间（毫秒时间戳）。连不上的端点在 {@link #COOLDOWN_MS} 内不再尝试，
     * 避免「配了 4 个地址但只起了 1 个进程」时每次轮到死地址都白连一次、还刷一条 WARN。
     */
    private final AtomicLongArray cooldownUntil;

    /** 端点连接失败后的冷却时长。进程崩掉重启通常要几十秒，太久反而会漏掉恢复。 */
    private static final long COOLDOWN_MS = 15_000L;

    public HttpOcrEngine(OcrProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.endpoints = parseEndpoints(properties.getEngine().getHttp().getBaseUrl());
        this.cooldownUntil = new AtomicLongArray(endpoints.size());
        // 用 JDK HttpClient 而不是 SimpleClientHttpRequestFactory：
        // 后者底层是 HttpURLConnection，每次请求都要重新建连（没有连接池、keep-alive 形同虚设），
        // 并发一上来 TCP 握手和 TIME_WAIT 就成了固定开销。HttpClient 自带连接池与复用。
        // 并发上限由 InFlightGuard 保证，所以这里不需要再单独限制连接数。
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(properties.getEngine().getHttp().getConnectTimeoutMs()))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofMillis(properties.getEngine().getHttp().getReadTimeoutMs()));
        this.restTemplate = new RestTemplate(factory);
    }

    private static List<String> parseEndpoints(String baseUrl) {
        List<String> list = new ArrayList<>();
        if (baseUrl == null) {
            return list;
        }
        for (String part : baseUrl.split(",")) {
            String trimmed = trimTrailingSlash(part.trim());
            if (!trimmed.isEmpty()) {
                list.add(trimmed);
            }
        }
        return list;
    }

    /** 供健康检查展示：实际在用的边车端点。 */
    public List<String> endpoints() {
        return List.copyOf(endpoints);
    }

    @Override
    public String name() {
        return "http";
    }

    @Override
    public boolean available() {
        return !endpoints.isEmpty();
    }

    @Override
    public RawOcrResult recognize(OcrImage image, EngineOptions options) {
        long start = System.currentTimeMillis();
        ObjectNode payload = basePayload(image);
        payload.put("language", options.getLanguage());
        payload.put("returnBoxes", options.isReturnBoxes());
        payload.put("enableTable", options.isEnableTable());
        payload.put("enableSeal", options.isEnableSeal());
        payload.put("minConfidence", options.getMinConfidence());
        for (Map.Entry<String, Object> entry : options.getExtra().entrySet()) {
            payload.set(entry.getKey(), objectMapper.valueToTree(entry.getValue()));
        }

        JsonNode root = post(properties.getEngine().getHttp().getRecognizePath(), payload);
        RawOcrResult result = new RawOcrResult();
        result.setEngine(root.path("engine").asText(name()));
        result.setPages(parsePages(root, image));
        result.setElapsedMs(root.path("elapsedMs").asLong(System.currentTimeMillis() - start));
        return result;
    }

    @Override
    public List<SealResult> detectSeals(OcrImage image, EngineOptions options) {
        ObjectNode payload = basePayload(image);
        payload.put("language", options.getLanguage());
        JsonNode root = post(properties.getEngine().getHttp().getSealPath(), payload);
        return parseSeals(root.path("seals"));
    }

    private ObjectNode basePayload(OcrImage image) {
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("image", Base64.getEncoder().encodeToString(image.getData()));
        payload.put("mimeType", image.getMimeType());
        payload.put("pageNo", image.getPageNo());
        payload.put("sourceName", image.getSourceName());
        return payload;
    }

    /**
     * 轮询选端点；连不上就换下一个。
     * <p>
     * 多进程部署时某个进程崩掉是常态（模型 OOM、被内核杀掉），不该让整次识别失败——
     * 连接级错误（拒绝连接、超时、连接被重置）换端点重试；HTTP 层错误不重试，
     * 因为那说明请求本身被引擎拒了，换个进程也一样，重试只会把错误放大。
     */
    private JsonNode post(String path, ObjectNode payload) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String apiKey = properties.getEngine().getHttp().getApiKey();
        if (apiKey != null && !apiKey.isBlank()) {
            headers.set("X-Api-Key", apiKey);
        }
        HttpEntity<String> entity = new HttpEntity<>(payload.toString(), headers);

        int total = endpoints.size();
        if (total == 0) {
            throw new OcrException(ErrorCode.ENGINE_ERROR, "未配置识别引擎地址（ocr.engine.http.base-url）");
        }
        int start = Math.floorMod(cursor.getAndIncrement(), total);
        long now = System.currentTimeMillis();
        // 先排冷却外的端点；全都在冷却（说明全都连不上）时放开全部，否则永远恢复不了
        List<Integer> order = new ArrayList<>(total);
        for (int i = 0; i < total; i++) {
            int idx = (start + i) % total;
            if (cooldownUntil.get(idx) <= now) {
                order.add(idx);
            }
        }
        if (order.isEmpty()) {
            for (int i = 0; i < total; i++) {
                order.add((start + i) % total);
            }
        }

        OcrException unreachable = null;
        for (int k = 0; k < order.size(); k++) {
            int idx = order.get(k);
            String url = endpoints.get(idx) + path;
            try {
                String body = restTemplate.postForObject(url, entity, String.class);
                if (body == null || body.isBlank()) {
                    throw new OcrException(ErrorCode.ENGINE_ERROR, "识别引擎返回空响应: " + url);
                }
                cooldownUntil.set(idx, 0L);
                return objectMapper.readTree(body);
            } catch (ResourceAccessException ex) {
                cooldownUntil.set(idx, System.currentTimeMillis() + COOLDOWN_MS);
                unreachable = new OcrException(ErrorCode.ENGINE_ERROR,
                        "识别引擎不可达(" + url + "): " + ex.getMessage(), ex);
                log.warn("引擎端点 {} 不可达，冷却 {}s 并换下一个（{}/{}）: {}",
                        url, COOLDOWN_MS / 1000, k + 1, order.size(), ex.getMessage());
            } catch (RestClientResponseException ex) {
                String detail = ex.getResponseBodyAsString();
                if (detail != null && detail.length() > 300) {
                    detail = detail.substring(0, 300);
                }
                int status = ex.getStatusCode().value();
                // 边车的 503 是「推理槽位排队超时」，本质是整机容量不够，和本地闸门满了一样：
                // 必须原样暴露成 503，让调用方按可重试处理。之前一律折成 ENGINE_ERROR(500)，
                // 结果压测里只看到 500，误以为是识别出错，实际只是过载。
                if (status == 503) {
                    throw new OcrException(ErrorCode.SERVICE_BUSY,
                            "识别引擎繁忙（边车排队超时）: " + detail, ex);
                }
                throw new OcrException(ErrorCode.ENGINE_ERROR,
                        "识别引擎 HTTP " + status + " (" + url + "): " + detail, ex);
            } catch (OcrException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new OcrException(ErrorCode.ENGINE_ERROR,
                        "识别引擎调用失败(" + url + "): " + ex.getMessage(), ex);
            }
        }
        throw unreachable != null ? unreachable
                : new OcrException(ErrorCode.ENGINE_ERROR, "所有识别引擎端点均不可用: " + endpoints);
    }

    private static String trimTrailingSlash(String url) {
        if (url == null) {
            return "";
        }
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private List<PageResult> parsePages(JsonNode root, OcrImage image) {
        List<PageResult> pages = new ArrayList<>();
        JsonNode pagesNode = root.path("pages");
        if (pagesNode.isArray() && pagesNode.size() > 0) {
            for (JsonNode pageNode : pagesNode) {
                pages.add(parsePage(pageNode, image));
            }
            return pages;
        }
        pages.add(parsePage(root, image));
        return pages;
    }

    private PageResult parsePage(JsonNode node, OcrImage image) {
        PageResult page = new PageResult(node.path("pageNo").asInt(image.getPageNo()));
        page.setWidth(node.path("width").asInt(image.getWidth()));
        page.setHeight(node.path("height").asInt(image.getHeight()));
        page.setWords(parseWords(node.path("words")));
        page.setSeals(parseSeals(node.path("seals")));
        page.setTables(parseTables(node.path("tables")));
        return page;
    }

    private List<OcrWord> parseWords(JsonNode wordsNode) {
        List<OcrWord> words = new ArrayList<>();
        if (!wordsNode.isArray()) {
            return words;
        }
        for (JsonNode wordNode : wordsNode) {
            String text = wordNode.path("text").asText(null);
            if (text == null || text.isEmpty()) {
                continue;
            }
            BoundingBox box = parseBox(wordNode.path("box"));
            if (box == null) {
                box = parsePolygon(wordNode.path("points"));
            }
            words.add(new OcrWord(text, wordNode.path("confidence").asDouble(1.0),
                    box == null ? new BoundingBox() : box));
        }
        return words;
    }

    private List<SealResult> parseSeals(JsonNode sealsNode) {
        List<SealResult> seals = new ArrayList<>();
        if (!sealsNode.isArray()) {
            return seals;
        }
        for (JsonNode node : sealsNode) {
            BoundingBox box = parseBox(node.path("box"));
            if (box == null) {
                box = parsePolygon(node.path("points"));
            }
            seals.add(new SealResult(node.path("text").asText(""),
                    node.path("shape").asText("unknown"),
                    node.path("confidence").asDouble(0.0),
                    box == null ? new BoundingBox() : box));
        }
        return seals;
    }

    private List<TableResult> parseTables(JsonNode tablesNode) {
        List<TableResult> tables = new ArrayList<>();
        if (!tablesNode.isArray()) {
            return tables;
        }
        for (JsonNode node : tablesNode) {
            List<List<String>> cells = new ArrayList<>();
            JsonNode cellsNode = node.path("cells");
            if (cellsNode.isArray()) {
                for (JsonNode rowNode : cellsNode) {
                    List<String> row = new ArrayList<>();
                    if (rowNode.isArray()) {
                        for (JsonNode cell : rowNode) {
                            row.add(cell.asText(""));
                        }
                    }
                    cells.add(row);
                }
            }
            BoundingBox box = parseBox(node.path("box"));
            tables.add(new TableResult(node.path("rows").asInt(cells.size()),
                    node.path("cols").asInt(cells.isEmpty() ? 0 : cells.get(0).size()),
                    cells, box == null ? new BoundingBox() : box,
                    node.path("confidence").asDouble(1.0)));
        }
        return tables;
    }

    private BoundingBox parseBox(JsonNode node) {
        if (node == null || !node.isArray()) {
            return null;
        }
        if (node.size() == 4 && node.get(0).isNumber()) {
            return new BoundingBox(node.get(0).asInt(), node.get(1).asInt(),
                    node.get(2).asInt(), node.get(3).asInt());
        }
        if (node.size() >= 8) {
            return parsePolygon(node);
        }
        return null;
    }

    /**
     * 兼容 4 点 / 多点多边形坐标，统一转轴对齐包围盒。
     */
    private BoundingBox parsePolygon(JsonNode node) {
        if (node == null || !node.isArray() || node.size() < 4) {
            return null;
        }
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        if (node.get(0).isArray()) {
            for (JsonNode point : node) {
                if (!point.isArray() || point.size() < 2) {
                    continue;
                }
                int x = (int) Math.round(point.get(0).asDouble());
                int y = (int) Math.round(point.get(1).asDouble());
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                maxX = Math.max(maxX, x);
                maxY = Math.max(maxY, y);
            }
        } else {
            for (int i = 0; i + 1 < node.size(); i += 2) {
                int x = (int) Math.round(node.get(i).asDouble());
                int y = (int) Math.round(node.get(i + 1).asDouble());
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                maxX = Math.max(maxX, x);
                maxY = Math.max(maxY, y);
            }
        }
        if (minX == Integer.MAX_VALUE) {
            return null;
        }
        return new BoundingBox(minX, minY, maxX, maxY);
    }

    /** 供健康检查展示。 */
    public String targetUrl() {
        return String.join(",", endpoints)
                + properties.getEngine().getHttp().getRecognizePath();
    }
}
