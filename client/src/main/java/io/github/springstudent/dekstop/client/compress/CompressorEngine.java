package io.github.springstudent.dekstop.client.compress;

import io.github.springstudent.dekstop.client.bean.Capture;
import io.github.springstudent.dekstop.client.bean.Listeners;
import io.github.springstudent.dekstop.client.capture.CaptureEngineListener;
import io.github.springstudent.dekstop.client.concurrent.DefaultThreadFactoryEx;
import io.github.springstudent.dekstop.client.concurrent.Executable;
import io.github.springstudent.dekstop.client.squeeze.Compressor;
import io.github.springstudent.dekstop.client.squeeze.NullTileCache;
import io.github.springstudent.dekstop.client.squeeze.RegularTileCache;
import io.github.springstudent.dekstop.client.squeeze.TileCache;
import io.github.springstudent.dekstop.common.bean.CompressionMethod;
import io.github.springstudent.dekstop.common.bean.MemByteBuffer;
import io.github.springstudent.dekstop.common.configuration.CompressorEngineConfiguration;
import io.github.springstudent.dekstop.common.configuration.ReConfigurable;
import io.github.springstudent.dekstop.common.log.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class CompressorEngine implements ReConfigurable<CompressorEngineConfiguration>, CaptureEngineListener {
    private final Listeners<CompressorEngineListener> listeners = new Listeners<>();

    private volatile ThreadPoolExecutor executor;

    /**
     * 会话运行标记:stop 后排队中的旧任务即使执行完也不再往外发送上一会话的帧。
     */
    private volatile boolean running;

    /**
     * 压缩失败时请求被控端重新采集全量复位帧,避免丢帧后永久花屏。
     */
    private volatile Runnable resyncCallback;

    private TileCache cache;

    private final Object reconfigurationLOCK = new Object();

    private CompressorEngineConfiguration configuration;

    private boolean reconfigured;

    @Override
    public void configure(CompressorEngineConfiguration configuration) {
        synchronized (reconfigurationLOCK) {
            this.configuration = configuration;
            this.reconfigured = true;
        }
    }

    @Override
    public void reconfigure(CompressorEngineConfiguration configuration) {
        configure(configuration);
    }

    public void setResyncCallback(Runnable resyncCallback) {
        this.resyncCallback = resyncCallback;
    }

    public void addListener(CompressorEngineListener listener) {
        listeners.add(listener);
    }

    public synchronized void start(int queueSize) {
        // THREAD = 1
        //
        // The parallel processing is within the compressor itself - here we
        // want
        // to ensure a certain order of processing - if need more than one
        // thread
        // then have a look how the compressed data are sent over the network
        // (!)

        // QUEUESIZE = 1
        //
        // Do we need more than one here ?
        //
        // - queue full because we could not compress the last capture when a
        // new
        // one is available => too many captures (!)
        //
        // - we could not send the last compressed capture over the network as
        // the
        // network queue is full => too many capture (!)
        if (executor != null && !executor.isShutdown()) {
            Log.warn("CompressorEngine already started, ignore duplicate start");
            return;
        }
        Log.debug("CompressorEngine start");
        running = true;
        executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(queueSize));

        executor.setThreadFactory(new DefaultThreadFactoryEx("CompressorEngine"));

        executor.setRejectedExecutionHandler((runnable, poolExecutor) -> {
            if (poolExecutor.isShutdown() || !running) {
                return;
            }
            final List<Runnable> pendings = new ArrayList<>();
            // pendings : oldest first (!)
            poolExecutor.getQueue().drainTo(pendings);
            final MyExecutable newer = (MyExecutable) runnable;
            if (!pendings.isEmpty()) {
                final Capture[] cpendings = new Capture[pendings.size()];
                for (int pos = 0, idx = pendings.size() - 1; idx > -1; pos++, idx--) {
                    cpendings[pos] = ((MyExecutable) pendings.get(idx)).getCapture();
                }
                newer.getCapture().mergeDirtyTiles(cpendings);
            }
            try {
                poolExecutor.execute(newer);
            } catch (RejectedExecutionException e) {
                // 与 stop() 并发时第二次 execute 仍可能被拒绝,不能让异常冒泡到采集线程触发进程退出。
                Log.debug("CompressorEngine rejected merged capture during shutdown");
            }
        });
    }

    /**
     * Must not block.
     * <p/>
     * Each capture is posted in the right order (according to its capture-id)
     * from a SINGLE thread. Have a look to the rejection execution handler =>
     * between the poll() and re-execute() another thread must not execute
     * during the rejection processing to keep the right order of the captures
     * in the queue.
     * <p/>
     * Note that the current implementation should never block and never throw
     * any rejected exception.
     */
    @Override
    public void onCaptured(Capture capture) {
        final ThreadPoolExecutor current = executor;
        if (current == null || current.isShutdown()) {
            Log.debug("CompressorEngine not started, drop capture [tile:" + capture.getId() + "]");
            return;
        }
        try {
            current.execute(new MyExecutable(current, capture));
        } catch (RejectedExecutionException e) {
            // stop() 与 onCaptured 并发时不能把异常抛回采集线程。
            Log.debug("CompressorEngine rejected capture during shutdown");
        }
    }

    @Override
    public void onRawCaptured(int id, byte[] grays) {
        // debugging purpose (!)
    }

    public synchronized void stop() {
        Log.debug("CompressorEngine stop");
        running = false;
        final ThreadPoolExecutor current = executor;
        executor = null;
        if (current == null) {
            return;
        }
        current.shutdown();
        try {
            if (!current.awaitTermination(2, TimeUnit.SECONDS)) {
                current.shutdownNow();
            }
        } catch (InterruptedException e) {
            current.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private TileCache createCache(CompressorEngineConfiguration configuration) {
        return configuration.useCache()
                ? new RegularTileCache(configuration.getCacheMaxSize(), configuration.getCachePurgeSize())
                : new NullTileCache();
    }

    private void requestResync(String reason, Throwable error) {
        Log.error("CompressorEngine compress failed, request full refresh (" + reason + ")", error);
        synchronized (reconfigurationLOCK) {
            reconfigured = true;
        }
        final Runnable callback = resyncCallback;
        if (callback != null) {
            try {
                callback.run();
            } catch (Exception ex) {
                Log.error("CompressorEngine resync callback failed", ex);
            }
        }
    }

    private class MyExecutable extends Executable {
        private final Capture capture;

        MyExecutable(ThreadPoolExecutor ownerExecutor, Capture capture) {
            super(ownerExecutor);
            this.capture = capture;
        }

        @Override
        protected void execute() throws IOException {
            if (!running) {
                return;
            }
            final CompressorEngineConfiguration xconfiguration;
            final boolean xreconfigured;
            synchronized (reconfigurationLOCK) {
                xconfiguration = configuration;
                xreconfigured = reconfigured && xconfiguration != null;
                if (xreconfigured) {
                    cache = createCache(xconfiguration);
                    reconfigured = false;
                    Log.info("Compressor engine has been reconfigured [tile:" + capture.getId() + "] " + xconfiguration);
                }
            }
            if (xconfiguration == null) {
                requestResync("compression configuration is null", null);
                return;
            }
            if (cache == null) {
                cache = createCache(xconfiguration);
            }
            try {
                final Compressor compressor = Compressor.get(xconfiguration.getMethod(), xconfiguration.getCompressionLevel());
                final MemByteBuffer compressed = compressor.compress(cache, capture);
                if (!running) {
                    Log.debug("CompressorEngine stopped, discard compressed capture [tile:" + capture.getId() + "]");
                    return;
                }
                // Possibly blocking - no problem as we'll replace (and merge) in our queue
                // the oldest capture (if any) until we can compress it and send it to the next
                // stage of processing.
                if (!xreconfigured) {
                    fireOnCompressed(capture.getId(), compressor.getMethod(), null, compressed);
                } else {
                    // we have to send the whole configuration => de-compressor synchronization (!)
                    fireOnCompressed(capture.getId(), compressor.getMethod(), xconfiguration, compressed);
                }
                cache.onCaptureProcessed();
            } catch (Exception e) {
                // 单帧压缩失败不能抛给 RunnableEx(那会触发 FatalErrorHandler 退出进程),
                // 而是请求下一帧全量复位,让接收端重新同步。
                if (running) {
                    requestResync("tile:" + capture.getId(), e);
                }
            }
        }

        private void fireOnCompressed(int captureId, CompressionMethod compressionMethod, CompressorEngineConfiguration compressionConfiguration,
                                      MemByteBuffer compressed) {
            listeners.getListeners().forEach(listener -> listener.onCompressed(captureId, compressionMethod, compressionConfiguration, compressed));
        }

        Capture getCapture() {
            return capture;
        }
    }

}
