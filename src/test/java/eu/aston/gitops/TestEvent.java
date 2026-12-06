package eu.aston.gitops;

import eu.aston.gitops.event.EventCtx;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class TestEvent {

    /**
     * While an async task is running, further exec calls are coalesced into a single pending run,
     * so 20 calls result in exactly 2 executions: the running one and one queued.
     */
    @Test
    public void testSingleAsync() throws Exception {
        AtomicInteger counter = new AtomicInteger();
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(2);

        EventCtx eventCtx = new EventCtx();
        eventCtx.addAsync("/n1", (d) -> {
            counter.incrementAndGet();
            firstStarted.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            finished.countDown();
        });

        Assertions.assertTrue(eventCtx.exec("/n1"), "first exec accepted");
        Assertions.assertTrue(firstStarted.await(5, TimeUnit.SECONDS), "first run started");

        // the first run is blocked, so of these only one may be queued, the rest are ignored
        for (int i = 0; i < 19; i++) {
            eventCtx.exec("/n1");
        }

        release.countDown();
        Assertions.assertTrue(finished.await(5, TimeUnit.SECONDS), "both runs finished");
        Assertions.assertEquals(2, counter.get(), "counter");
    }

    /**
     * The same coalescing must hold when exec is called concurrently: while one run is in progress,
     * only a single further run may be queued, no matter how many threads race on it.
     */
    @Test
    public void testConcurrentExecQueuesOnlyOne() throws Exception {
        int threads = 20;
        AtomicInteger counter = new AtomicInteger();
        AtomicInteger accepted = new AtomicInteger();
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(2);
        CyclicBarrier barrier = new CyclicBarrier(threads);

        EventCtx eventCtx = new EventCtx();
        eventCtx.addAsync("/n1", (d) -> {
            counter.incrementAndGet();
            firstStarted.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            finished.countDown();
        });

        Assertions.assertTrue(eventCtx.exec("/n1"), "first exec accepted");
        Assertions.assertTrue(firstStarted.await(5, TimeUnit.SECONDS), "first run started");

        List<Thread> workers = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Thread t = new Thread(() -> {
                try {
                    barrier.await(5, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
                if (eventCtx.exec("/n1")) {
                    accepted.incrementAndGet();
                }
            });
            workers.add(t);
            t.start();
        }
        for (Thread t : workers) {
            t.join(5000);
        }

        Assertions.assertEquals(1, accepted.get(), "exactly one run queued while another is running");

        release.countDown();
        Assertions.assertTrue(finished.await(5, TimeUnit.SECONDS), "both runs finished");
        Assertions.assertEquals(2, counter.get(), "counter");
    }

    @Test
    public void testUnknownEvent() {
        EventCtx eventCtx = new EventCtx();
        Assertions.assertFalse(eventCtx.exec("/missing"), "unknown event is not executed");
    }
}
