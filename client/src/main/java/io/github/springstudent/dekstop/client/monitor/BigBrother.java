package io.github.springstudent.dekstop.client.monitor;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;


public final class BigBrother {

    private BigBrother() {
    }

    private static final BigBrother INSTANCE = new BigBrother();

    public static BigBrother get() {
        return INSTANCE;
    }

    /**
     * 单例监控调度器。daemon 线程:进程退出时不阻塞 JVM,
     * 正常关闭路径由 shutdown() 显式回收(见 RemoteClient 的 shutdown hook)。
     */
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "BigBrother-Monitor");
        t.setDaemon(true);
        return t;
    });

    /**
     * @param instantRatePeriod millis
     */
    public void registerCounter(final Counter<?> counter, final long instantRatePeriod) {
        scheduler.scheduleAtFixedRate(counter::computeAndResetInstantValue, 0, instantRatePeriod, TimeUnit.MILLISECONDS);
    }

    public void registerRamInfo(Runnable callback) {
        scheduler.scheduleAtFixedRate(callback, 0, 1, TimeUnit.SECONDS);
    }

    public void shutdown() {
        scheduler.shutdown();
    }
}