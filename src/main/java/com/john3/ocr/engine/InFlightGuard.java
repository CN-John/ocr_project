package com.john3.ocr.engine;

import com.john3.ocr.common.ErrorCode;
import com.john3.ocr.common.OcrException;
import com.john3.ocr.config.OcrProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 全局在途识别闸门：所有引擎调用（同步 {@code /recognize}、异步 {@code /tasks}、
 * {@code /batch} 多文件、PDF 逐页并行）都要先从这里领一个槽位。
 * <p>
 * 为什么必须收口到一处：
 * <ul>
 *   <li>边车单进程里只有一个 Paddle 预测器，而 predictor <b>不是线程安全</b>的，
 *       并发打进去轻则文字错乱、重则进程崩溃；</li>
 *   <li>推理是 CPU-bound，放进去超过核数的并发不会提高吞吐，只会让每张图的延迟一起变长。</li>
 * </ul>
 * 拿不到槽位时<b>快速失败</b>（503 SERVICE_BUSY），而不是排到读超时：排队会把 Tomcat
 * 线程和调用方一起拖死，而且调用方看不到真实原因。
 * <p>
 * 容量取值：约等于边车真正能并行的推理数（{@code OCR_WORKERS × 每进程推理并发}），
 * 不按 CPU 核数拍脑袋——单个推理内部已经用满了多线程。
 * <p>
 * 刻意用非公平锁：公平锁按到达顺序发槽位，一个 20 页的 PDF 会把后面所有小请求顶住；
 * 非公平锁允许后来的请求插队，小请求延迟更稳，整体吞吐也更高。
 */
@Component
public class InFlightGuard {

    private static final Logger log = LoggerFactory.getLogger(InFlightGuard.class);

    private final Semaphore permits;
    private final int maxConcurrent;
    private final long acquireTimeoutMs;
    /** 累计调用数 / 被拒数。压测和线上排障时靠它区分「没触发闸门」和「一直在被拒」。 */
    private final AtomicLong calls = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();
    private final AtomicLong waited = new AtomicLong();

    public InFlightGuard(OcrProperties properties) {
        int configured = properties.getEngine().getMaxInFlight();
        this.maxConcurrent = Math.max(1, configured);
        this.acquireTimeoutMs = Math.max(0, properties.getEngine().getAcquireTimeoutMs());
        this.permits = new Semaphore(this.maxConcurrent);
        log.info("识别并发闸门初始化: maxInFlight={}, acquireTimeout={}ms", maxConcurrent, acquireTimeoutMs);
    }

    /**
     * 在槽位内执行一次引擎调用。槽位满且等待超过 {@code acquire-timeout-ms} 时抛
     * {@link ErrorCode#SERVICE_BUSY}。
     */
    public <T> T call(Supplier<T> action) {
        calls.incrementAndGet();
        boolean acquired;
        if (permits.availablePermits() == 0) {
            waited.incrementAndGet();
        }
        try {
            acquired = permits.tryAcquire(acquireTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new OcrException(ErrorCode.INTERNAL_ERROR, "等待识别槽位时线程被中断");
        }
        if (!acquired) {
            rejected.incrementAndGet();
            throw new OcrException(ErrorCode.SERVICE_BUSY,
                    "识别并发已达上限 " + maxConcurrent + "（等待 " + acquireTimeoutMs
                            + "ms 仍无空闲槽位），请稍后重试或降低提交速率");
        }
        try {
            return action.get();
        } finally {
            permits.release();
        }
    }

    /** 当前正在识别中的请求数。 */
    public int inFlight() {
        return maxConcurrent - permits.availablePermits();
    }

    public int maxConcurrent() {
        return maxConcurrent;
    }

    public int idle() {
        return permits.availablePermits();
    }

    /** 累计进入闸门的调用数。 */
    public long totalCalls() {
        return calls.get();
    }

    /** 累计因排队超时被拒（503）的次数。 */
    public long totalRejected() {
        return rejected.get();
    }

    /** 累计需要排队（进入时已无空闲槽位）的次数。 */
    public long totalWaited() {
        return waited.get();
    }
}
