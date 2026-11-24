package com.study.agent;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CancelTokenTest {
    @Test
    void cancelIsIdempotentAndLateListenerRunsImmediately() {
        CancelToken token = new CancelToken();
        AtomicInteger calls = new AtomicInteger();

        token.onCancel(calls::incrementAndGet);
        token.cancel();
        token.cancel();
        token.onCancel(calls::incrementAndGet);

        assertEquals(2, calls.get());
    }

    @Test
    void closedRegistrationDoesNotRun() throws Exception {
        CancelToken token = new CancelToken();
        AtomicInteger calls = new AtomicInteger();
        AutoCloseable registration = token.onCancel(calls::incrementAndGet);

        registration.close();
        token.cancel();

        assertEquals(0, calls.get());
    }

    @Test
    void brokenListenerDoesNotPreventOtherListeners() {
        CancelToken token = new CancelToken();
        AtomicInteger calls = new AtomicInteger();
        token.onCancel(() -> {
            throw new IllegalStateException("boom");
        });
        token.onCancel(calls::incrementAndGet);

        token.cancel();

        assertEquals(1, calls.get());
    }

    @Test
    void concurrentRegistrationAndCancellationNeverLoseListener() throws Exception {
        for (int round = 0; round < 100; round++) {
            CancelToken token = new CancelToken();
            AtomicInteger calls = new AtomicInteger();
            CountDownLatch start = new CountDownLatch(1);
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var registered = executor.submit(() -> {
                    start.await();
                    token.onCancel(calls::incrementAndGet);
                    return null;
                });
                var cancelled = executor.submit(() -> {
                    start.await();
                    token.cancel();
                    return null;
                });
                start.countDown();
                registered.get(2, TimeUnit.SECONDS);
                cancelled.get(2, TimeUnit.SECONDS);
            }
            assertEquals(1, calls.get(), "round " + round);
        }
    }

    @Test
    void timeoutChildCancelsWithinBound() throws Exception {
        CancelToken child = new CancelToken().withTimeout(java.time.Duration.ofMillis(25));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!child.isCancelled() && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertTrue(child.isCancelled());
    }
}
