package eu.aston.gitops.event;

import eu.aston.gitops.task.ITask;
import eu.aston.gitops.utils.CronPattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class EventCtx {

    private static final Logger LOGGER = LoggerFactory.getLogger(EventCtx.class);

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Map<String, TaskDef> tasks = new ConcurrentHashMap<>();
    private final List<CronEvent> cronEvents = new CopyOnWriteArrayList<>();

    /** guards every field of EventState and the queued/running transitions */
    private final Object lock = new Object();
    private final Map<String, EventState> states = new HashMap<>();

    record TaskDef(ITask task, boolean async) {
    }

    /**
     * Run state of one async event.
     * <p>
     * While a run is queued or in progress, further exec calls do not start a second run in
     * parallel - they only raise the pending flag, and that pending run is started as soon as
     * the current one finishes. The newest payload wins, so the pending run always sees the
     * most recent event data instead of a stale one.
     */
    private static final class EventState {
        boolean queued;
        boolean running;
        boolean pending;
        Map<String, Object> pendingData;
        long periodMs;
        long lastFinishedMs = System.currentTimeMillis();

        boolean busy() {
            return queued || running;
        }
    }

    public List<String> eventNames() {
        return new ArrayList<>(tasks.keySet());
    }

    public ITask task(String path) {
        TaskDef taskDef = tasks.get(path);
        return taskDef != null ? taskDef.task() : null;
    }

    public ExecResult exec(String name) {
        return exec(name, Map.of());
    }

    public ExecResult exec(String name, Map<String, Object> data) {
        TaskDef taskDef = tasks.get(name);
        if (taskDef == null) {
            return ExecResult.UNKNOWN;
        }
        if (!taskDef.async()) {
            localExec(name, taskDef.task(), data);
            return ExecResult.STARTED;
        }
        synchronized (lock) {
            EventState st = states.computeIfAbsent(name, k -> new EventState());
            if (st.busy()) {
                // do not drop the event: remember it and run again once the current run ends
                st.pending = true;
                st.pendingData = data;
                LOGGER.info("event {} is running, queued for the next run", name);
                return ExecResult.PENDING;
            }
            st.queued = true;
            if (!submit(name, data)) {
                st.queued = false;
                return ExecResult.UNKNOWN;
            }
            return ExecResult.STARTED;
        }
    }

    private boolean submit(String name, Map<String, Object> data) {
        try {
            executor.execute(() -> runAndReschedule(name, data));
            return true;
        } catch (RuntimeException e) {
            LOGGER.warn("reject event {} - {}", name, e.getMessage());
            return false;
        }
    }

    private void runAndReschedule(String name, Map<String, Object> data) {
        synchronized (lock) {
            EventState st = states.computeIfAbsent(name, k -> new EventState());
            st.queued = false;
            st.running = true;
        }
        try {
            // read the task now, it may have been replaced or removed since the event was queued
            TaskDef taskDef = tasks.get(name);
            if (taskDef != null) {
                localExec(name, taskDef.task(), data);
            } else {
                LOGGER.info("skip removed event {}", name);
            }
        } finally {
            Map<String, Object> nextData = null;
            synchronized (lock) {
                EventState st = states.computeIfAbsent(name, k -> new EventState());
                st.running = false;
                st.lastFinishedMs = System.currentTimeMillis();
                if (st.pending && tasks.containsKey(name)) {
                    st.pending = false;
                    nextData = st.pendingData != null ? st.pendingData : Map.of();
                    st.pendingData = null;
                    st.queued = true;
                } else {
                    st.pending = false;
                    st.pendingData = null;
                }
            }
            if (nextData != null) {
                LOGGER.info("rerun event {} for events received while it was running", name);
                if (!submit(name, nextData)) {
                    synchronized (lock) {
                        states.computeIfAbsent(name, k -> new EventState()).queued = false;
                    }
                }
            }
        }
    }

    public void addAsync(String name, ITask task) {
        tasks.put(name, new TaskDef(task, true));
        synchronized (lock) {
            states.computeIfAbsent(name, k -> new EventState());
        }
    }

    public void addBlocked(String name, ITask task) {
        tasks.put(name, new TaskDef(task, false));
    }

    public void remove(String name) {
        tasks.remove(name);
        cronEvents.removeIf((e -> e.event().equals(name)));
        synchronized (lock) {
            EventState st = states.get(name);
            if (st != null) {
                st.pending = false;
                st.pendingData = null;
                if (!st.busy()) {
                    states.remove(name);
                }
            }
        }
    }

    private void localExec(String name, ITask task, Map<String, Object> data) {
        LOGGER.info("start event {}", name);
        try {
            task.exec(data);
        } catch (Exception e) {
            LOGGER.warn("event error {} - {}", name, e.getMessage());
            LOGGER.debug("event trace {}", name, e);
        }
    }

    /**
     * Period between runs of an event, measured from the end of the previous run.
     * Null or zero turns the periodic run off.
     */
    public void setPeriod(String name, Duration period) {
        long ms = period != null ? period.toMillis() : 0L;
        synchronized (lock) {
            EventState st = states.computeIfAbsent(name, k -> new EventState());
            if (st.periodMs != ms) {
                LOGGER.info("set period {} - {}", name, ms > 0 ? period : "off");
            }
            st.periodMs = ms;
        }
    }

    /**
     * Starts every event whose period has elapsed since its last run finished.
     * Events that are running or already queued are skipped - they are up to date by definition.
     */
    public void checkPeriodNow() {
        long now = System.currentTimeMillis();
        List<String> due = new ArrayList<>();
        synchronized (lock) {
            for (Map.Entry<String, EventState> e : states.entrySet()) {
                EventState st = e.getValue();
                if (st.periodMs > 0 && !st.busy() && now - st.lastFinishedMs >= st.periodMs) {
                    due.add(e.getKey());
                }
            }
        }
        for (String name : due) {
            LOGGER.info("period elapsed, run event {}", name);
            exec(name);
        }
    }

    public void addCronExpression(String pattern, String eventName) {
        cronEvents.add(new CronEvent(new CronPattern(pattern), eventName));
    }

    public void replaceCronExpression(String pattern, String eventName) {
        cronEvents.removeIf((e -> e.event().equals(eventName)));
        if (pattern != null) {
            addCronExpression(pattern, eventName);
        }
    }

    public void checkCronNow() {
        CronPattern.matchAll(cronEvents, CronEvent::pattern).map(CronEvent::event).forEach(this::exec);
    }

    private record CronEvent(CronPattern pattern, String event) {
    }
}
