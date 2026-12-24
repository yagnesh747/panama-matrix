package com.panamamatrix.gc;

import com.sun.management.GarbageCollectionNotificationInfo;
import com.sun.management.GcInfo;

import javax.management.ListenerNotFoundException;
import javax.management.NotificationEmitter;
import javax.management.NotificationListener;
import javax.management.openmbean.CompositeData;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.RuntimeMXBean;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Monitors JVM garbage collection activity, pause durations, heap usage, and active collector
 * configuration using JMX {@link GarbageCollectorMXBean} and GC notifications.
 *
 * <p>Note: MXBean pause metrics measure actual observed GC pauses/cycles; ZGC uses separate
 * pause and cycle beans (e.g., {@code "ZGC Minor Pauses"}, {@code "ZGC Major Pauses"},
 * {@code "ZGC Minor Cycles"}, {@code "ZGC Major Cycles"}).
 */
public final class GcMonitor implements AutoCloseable {

    private final List<String> gcNames;
    private final List<Long> recordedPauseMillis = new ArrayList<>();
    private final List<NotificationListenerHandle> listeners = new ArrayList<>();
    private boolean closed;

    private record NotificationListenerHandle(NotificationEmitter emitter, NotificationListener listener) {
    }

    public record GcBeanSnapshot(String name, long count, long timeMillis) {
    }

    public record PoolSnapshot(String name, String type, long usedBytes, long committedBytes, long maxBytes) {
        public double usedMiB() { return usedBytes / (1024.0 * 1024.0); }
        public double committedMiB() { return committedBytes / (1024.0 * 1024.0); }
        public double maxMiB() { return maxBytes < 0 ? -1.0 : maxBytes / (1024.0 * 1024.0); }
    }

    public record GcSnapshot(
            String collectorFamily,
            boolean generationalZgcActive,
            List<String> jvmInputArgs,
            long heapUsedBytes,
            long heapCommittedBytes,
            long heapMaxBytes,
            long nonHeapUsedBytes,
            long totalGcPauseCount,
            long totalGcPauseMillis,
            long totalGcCycleCount,
            long totalGcCycleMillis,
            List<GcBeanSnapshot> beans,
            List<PoolSnapshot> pools
    ) {
        public double heapUsedMiB() { return heapUsedBytes / (1024.0 * 1024.0); }
        public double heapCommittedMiB() { return heapCommittedBytes / (1024.0 * 1024.0); }
        public double heapMaxMiB() { return heapMaxBytes < 0 ? -1.0 : heapMaxBytes / (1024.0 * 1024.0); }
        public double nonHeapUsedMiB() { return nonHeapUsedBytes / (1024.0 * 1024.0); }
    }

    public record DeltaStats(
            long pauseCount,
            long pauseTotalMillis,
            long cycleCount,
            long cycleTotalMillis,
            double maxObservedPauseMillis,
            double p99ObservedPauseMillis,
            Map<String, Long> perBeanCountDelta,
            Map<String, Long> perBeanTimeDeltaMillis
    ) {
    }

    public GcMonitor() {
        List<GarbageCollectorMXBean> gcBeans = ManagementFactory.getGarbageCollectorMXBeans();
        this.gcNames = new ArrayList<>(gcBeans.size());
        for (GarbageCollectorMXBean bean : gcBeans) {
            gcNames.add(bean.getName());
            if (bean instanceof NotificationEmitter emitter) {
                NotificationListener listener = (notification, handback) -> {
                    if (GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION
                            .equals(notification.getType())) {
                        CompositeData cd = (CompositeData) notification.getUserData();
                        GarbageCollectionNotificationInfo info = GarbageCollectionNotificationInfo.from(cd);
                        String gcName = info.getGcName();
                        String action = info.getGcAction();
                        String lowerName = gcName == null ? "" : gcName.toLowerCase(java.util.Locale.ROOT);
                        String lowerAction = action == null ? "" : action.toLowerCase(java.util.Locale.ROOT);
                        // Record STW pause events for all collectors; exclude ZGC concurrent cycle totals.
                        boolean isZgcCycle = lowerName.contains("zgc") && lowerName.contains("cycle");
                        boolean isRelevant = !isZgcCycle && (lowerAction.contains("pause")
                                || lowerAction.contains("minor gc")
                                || lowerAction.contains("major gc")
                                || !lowerName.contains("zgc"));
                        if (isRelevant) {
                            GcInfo gcInfo = info.getGcInfo();
                            synchronized (recordedPauseMillis) {
                                recordedPauseMillis.add(gcInfo.getDuration());
                            }
                        }
                    }
                };
                emitter.addNotificationListener(listener, null, null);
                listeners.add(new NotificationListenerHandle(emitter, listener));
            }
        }
    }

    public void resetObservedPauses() {
        synchronized (recordedPauseMillis) {
            recordedPauseMillis.clear();
        }
    }

    public static GcSnapshot capture() {
        List<GarbageCollectorMXBean> gcBeans = ManagementFactory.getGarbageCollectorMXBeans();
        List<GcBeanSnapshot> beanSnapshots = new ArrayList<>(gcBeans.size());
        long pauseCount = 0L;
        long pauseMillis = 0L;
        long cycleCount = 0L;
        long cycleMillis = 0L;

        boolean hasZgc = false;
        boolean hasZgcGenerational = false;
        boolean hasG1 = false;
        boolean hasParallel = false;
        boolean hasSerial = false;

        for (GarbageCollectorMXBean bean : gcBeans) {
            String name = bean.getName();
            long cnt = Math.max(0L, bean.getCollectionCount());
            long tm = Math.max(0L, bean.getCollectionTime());
            beanSnapshots.add(new GcBeanSnapshot(name, cnt, tm));

            String lower = name.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("zgc")) {
                hasZgc = true;
                if (lower.contains("minor") || lower.contains("major")) {
                    hasZgcGenerational = true;
                }
                if (lower.contains("pause")) {
                    pauseCount += cnt;
                    pauseMillis += tm;
                } else {
                    cycleCount += cnt;
                    cycleMillis += tm;
                }
            } else {
                if (lower.contains("g1")) hasG1 = true;
                if (lower.contains("ps ")) hasParallel = true;
                if (lower.contains("copy") || lower.contains("marksweepcompact")) hasSerial = true;
                pauseCount += cnt;
                pauseMillis += tm;
                cycleCount += cnt;
                cycleMillis += tm;
            }
        }

        String family = hasZgc ? (hasZgcGenerational ? "Generational ZGC" : "ZGC")
                : hasG1 ? "G1GC"
                : hasParallel ? "ParallelGC"
                : hasSerial ? "SerialGC"
                : "Unknown (" + (gcBeans.isEmpty() ? "none" : gcBeans.getFirst().getName()) + ")";

        MemoryMXBean mem = ManagementFactory.getMemoryMXBean();
        MemoryUsage heap = mem.getHeapMemoryUsage();
        MemoryUsage nonHeap = mem.getNonHeapMemoryUsage();

        List<PoolSnapshot> poolSnapshots = new ArrayList<>();
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            MemoryUsage usage = pool.getUsage();
            if (usage != null) {
                poolSnapshots.add(new PoolSnapshot(
                        pool.getName(),
                        pool.getType().name(),
                        usage.getUsed(),
                        usage.getCommitted(),
                        usage.getMax()
                ));
            }
        }

        RuntimeMXBean rt = ManagementFactory.getRuntimeMXBean();
        return new GcSnapshot(
                family,
                hasZgc && hasZgcGenerational,
                List.copyOf(rt.getInputArguments()),
                heap.getUsed(),
                heap.getCommitted(),
                heap.getMax(),
                nonHeap.getUsed(),
                pauseCount,
                pauseMillis,
                cycleCount,
                cycleMillis,
                beanSnapshots,
                poolSnapshots
        );
    }

    public DeltaStats deltaSince(GcSnapshot before) {
        GcSnapshot after = capture();
        Map<String, GcBeanSnapshot> beforeMap = new LinkedHashMap<>();
        for (GcBeanSnapshot b : before.beans()) {
            beforeMap.put(b.name(), b);
        }
        Map<String, Long> countDelta = new LinkedHashMap<>();
        Map<String, Long> timeDelta = new LinkedHashMap<>();
        for (GcBeanSnapshot a : after.beans()) {
            GcBeanSnapshot b = beforeMap.get(a.name());
            long bc = b != null ? b.count() : 0L;
            long bt = b != null ? b.timeMillis() : 0L;
            countDelta.put(a.name(), a.count() - bc);
            timeDelta.put(a.name(), a.timeMillis() - bt);
        }

        long[] pauses;
        synchronized (recordedPauseMillis) {
            pauses = new long[recordedPauseMillis.size()];
            for (int i = 0; i < pauses.length; i++) {
                pauses[i] = recordedPauseMillis.get(i);
            }
        }
        double maxPause = 0.0;
        double p99Pause = 0.0;
        if (pauses.length > 0) {
            Arrays.sort(pauses);
            maxPause = pauses[pauses.length - 1];
            int idx = Math.max(0, Math.min(pauses.length - 1, (int) Math.ceil(0.99 * pauses.length) - 1));
            p99Pause = pauses[idx];
        }

        return new DeltaStats(
                after.totalGcPauseCount() - before.totalGcPauseCount(),
                after.totalGcPauseMillis() - before.totalGcPauseMillis(),
                after.totalGcCycleCount() - before.totalGcCycleCount(),
                after.totalGcCycleMillis() - before.totalGcCycleMillis(),
                maxPause,
                p99Pause,
                countDelta,
                timeDelta
        );
    }

    public List<String> collectorNames() {
        return List.copyOf(gcNames);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (NotificationListenerHandle handle : listeners) {
            try {
                handle.emitter().removeNotificationListener(handle.listener());
            } catch (ListenerNotFoundException ignored) {
                // Already detached
            }
        }
        listeners.clear();
    }
}
