package eu.aston.gitops;

import eu.aston.gitops.event.EventCtx;
import eu.aston.gitops.event.ExecResult;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class TestEvent {

    /**
     * While an async task is running, further exec calls are coalesced into a single pending run,
     * so 20 calls result in exactly 2 executions: the running one and one started right after it.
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
            await(release);
            finished.countDown();
        });

        Assertions.assertEquals(ExecResult.STARTED, eventCtx.exec("/n1"), "first exec started");
        Assertions.assertTrue(firstStarted.await(5, TimeUnit.SECONDS), "first run started");

        for (int i = 0; i < 19; i++) {
            Assertions.assertEquals(ExecResult.PENDING, eventCtx.exec("/n1"), "queued for the next run");
        }

        release.countDown();
        Assertions.assertTrue(finished.await(5, TimeUnit.SECONDS), "both runs finished");
        Assertions.assertEquals(2, counter.get(), "counter");
    }

    /**
     * An event arriving during a run must not be lost: the next run starts as soon as the
     * current one finishes, without waiting for a timer or another webhook.
     */
    @Test
    public void testEventDuringRunRerunsImmediately() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(2);
        AtomicInteger runs = new AtomicInteger();

        EventCtx eventCtx = new EventCtx();
        eventCtx.addAsync("/n1", (d) -> {
            if (runs.incrementAndGet() == 1) {
                firstStarted.countDown();
                await(release);
            }
            secondStarted.countDown();
        });

        eventCtx.exec("/n1");
        Assertions.assertTrue(firstStarted.await(5, TimeUnit.SECONDS), "first run started");
        Assertions.assertEquals(ExecResult.PENDING, eventCtx.exec("/n1"), "event accepted while running");

        release.countDown();
        Assertions.assertTrue(secondStarted.await(5, TimeUnit.SECONDS), "second run started on its own");
        Assertions.assertEquals(2, runs.get(), "runs");
    }

    /** The pending run must see the newest payload, not the one that started the current run. */
    @Test
    public void testPendingRunUsesNewestData() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(2);
        ConcurrentLinkedQueue<Object> seen = new ConcurrentLinkedQueue<>();

        EventCtx eventCtx = new EventCtx();
        eventCtx.addAsync("/n1", (d) -> {
            seen.add(d.get("commit"));
            if (firstStarted.getCount() > 0) {
                firstStarted.countDown();
                await(release);
            }
            finished.countDown();
        });

        eventCtx.exec("/n1", Map.of("commit", "c1"));
        Assertions.assertTrue(firstStarted.await(5, TimeUnit.SECONDS), "first run started");
        eventCtx.exec("/n1", Map.of("commit", "c2"));
        eventCtx.exec("/n1", Map.of("commit", "c3"));

        release.countDown();
        Assertions.assertTrue(finished.await(5, TimeUnit.SECONDS), "both runs finished");
        Assertions.assertEquals(List.of("c1", "c3"), new ArrayList<>(seen), "newest payload wins");
    }

    /** The period is measured from the end of the previous run, not from its start. */
    @Test
    public void testPeriodRunsAfterLastFinish() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        EventCtx eventCtx = new EventCtx();
        eventCtx.addAsync("/n1", (d) -> runs.incrementAndGet());
        eventCtx.setPeriod("/n1", Duration.ofMillis(200));

        eventCtx.checkPeriodNow();
        Assertions.assertEquals(0, runs.get(), "period has not elapsed yet");

        Thread.sleep(250);
        eventCtx.checkPeriodNow();
        waitFor(() -> runs.get() == 1, "first periodic run");

        eventCtx.checkPeriodNow();
        Assertions.assertEquals(1, runs.get(), "period restarts from the last finish");

        Thread.sleep(250);
        eventCtx.checkPeriodNow();
        waitFor(() -> runs.get() == 2, "second periodic run");
    }

    @Test
    public void testPeriodOffByDefault() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        EventCtx eventCtx = new EventCtx();
        eventCtx.addAsync("/n1", (d) -> runs.incrementAndGet());

        Thread.sleep(50);
        eventCtx.checkPeriodNow();
        Thread.sleep(100);
        Assertions.assertEquals(0, runs.get(), "no period configured, no periodic run");
    }

    /**
     * The same coalescing must hold when exec is called concurrently: while one run is in progress,
     * only a single further run may be queued, no matter how many threads race on it.
     */
    @Test
    public void testConcurrentExecQueuesOnlyOne() throws Exception {
        int threads = 20;
        AtomicInteger counter = new AtomicInteger();
        AtomicInteger started = new AtomicInteger();
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(2);
        CyclicBarrier barrier = new CyclicBarrier(threads);

        EventCtx eventCtx = new EventCtx();
        eventCtx.addAsync("/n1", (d) -> {
            counter.incrementAndGet();
            firstStarted.countDown();
            await(release);
            finished.countDown();
        });

        Assertions.assertEquals(ExecResult.STARTED, eventCtx.exec("/n1"), "first exec started");
        Assertions.assertTrue(firstStarted.await(5, TimeUnit.SECONDS), "first run started");

        List<Thread> workers = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Thread t = new Thread(() -> {
                try {
                    barrier.await(5, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
                if (eventCtx.exec("/n1") == ExecResult.STARTED) {
                    started.incrementAndGet();
                }
            });
            workers.add(t);
            t.start();
        }
        for (Thread t : workers) {
            t.join(5000);
        }

        Assertions.assertEquals(0, started.get(), "no second run starts in parallel");

        release.countDown();
        Assertions.assertTrue(finished.await(5, TimeUnit.SECONDS), "both runs finished");
        Assertions.assertEquals(2, counter.get(), "counter");
    }

    @Test
    public void testUnknownEvent() {
        EventCtx eventCtx = new EventCtx();
        Assertions.assertEquals(ExecResult.UNKNOWN, eventCtx.exec("/missing"), "unknown event");
    }

    /** A removed event must not be rerun by a pending request queued before the removal. */
    @Test
    public void testRemovedEventIsNotRerun() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger runs = new AtomicInteger();

        EventCtx eventCtx = new EventCtx();
        eventCtx.addAsync("/n1", (d) -> {
            runs.incrementAndGet();
            firstStarted.countDown();
            await(release);
        });

        eventCtx.exec("/n1");
        Assertions.assertTrue(firstStarted.await(5, TimeUnit.SECONDS), "first run started");
        eventCtx.exec("/n1");
        eventCtx.remove("/n1");
        release.countDown();

        Thread.sleep(300);
        Assertions.assertEquals(1, runs.get(), "removed event is not rerun");
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void waitFor(java.util.function.BooleanSupplier cond, String message) throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            if (cond.getAsBoolean()) return;
            Thread.sleep(10);
        }
        Assertions.fail(message);
    }
}
