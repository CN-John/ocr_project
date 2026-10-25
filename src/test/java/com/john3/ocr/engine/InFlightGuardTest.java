package com.john3.ocr.engine;

import com.john3.ocr.common.ErrorCode;
import com.john3.ocr.common.OcrException;
import com.john3.ocr.config.OcrProperties;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 并发闸门：槽位满了要立刻 503，而不是一直排队；正常路径不能泄漏槽位。
 */
class InFlightGuardTest {

    @Test
    void rejectsWhenAllSlotsBusy() throws Exception {
        InFlightGuard guard = guardWith(1, 50);
        CountDownLatch occupied = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        Thread holder = new Thread(() -> guard.call(() -> {
            occupied.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return null;
        }));
        holder.start();
        assertTrue(occupied.await(5, TimeUnit.SECONDS));

        OcrException ex = assertThrows(OcrException.class, () -> guard.call(() -> "x"));
        assertEquals(ErrorCode.SERVICE_BUSY, ex.getErrorCode());
        assertEquals(1, guard.inFlight());

        release.countDown();
        holder.join(5000);
        // 槽位必须归还，否则跑几次就再也拿不到了
        assertEquals(0, guard.inFlight());
        assertEquals("ok", guard.call(() -> "ok"));
    }

    @Test
    void releasesSlotWhenActionThrows() {
        InFlightGuard guard = guardWith(2, 50);

        assertThrows(IllegalStateException.class, () -> guard.call(() -> {
            throw new IllegalStateException("boom");
        }));

        assertEquals(0, guard.inFlight());
        assertEquals(2, guard.idle());
    }

    private InFlightGuard guardWith(int maxInFlight, long acquireTimeoutMs) {
        OcrProperties properties = new OcrProperties();
        properties.getEngine().setMaxInFlight(maxInFlight);
        properties.getEngine().setAcquireTimeoutMs(acquireTimeoutMs);
        return new InFlightGuard(properties);
    }
}
