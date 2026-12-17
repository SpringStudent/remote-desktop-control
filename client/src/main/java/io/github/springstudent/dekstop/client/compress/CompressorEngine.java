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
import io.github.springstudent.dekstop.common.bean.Constants;
import io.github.springstudent.dekstop.common.bean.MemByteBuffer;
import io.github.springstudent.dekstop.common.configuration.CompressorEngineConfiguration;
import io.github.springstudent.dekstop.common.configuration.ReConfigurable;
import io.github.springstudent.dekstop.common.log.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class CompressorEngine implements ReConfigurable<CompressorEngineConfiguration>, CaptureEngineListener {
    private final Listeners<CompressorEngineListener> listeners = new Listeners<>();

    private ThreadPoolExecutor executor;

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

    public void addListener(CompressorEngineListener listener) {
        listeners.add(listener);
    }

    public void start(int queueSize) {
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
        Log.debug("CompressorEngine start");

        executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(queueSize));

        executor.setThreadFactory(new DefaultThreadFactoryEx("CompressorEngine"));

        executor.setRejectedExecutionHandler((runnable, poolExecutor) -> {
            if (!poolExecutor.isShutdown()) {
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
                poolExecutor.execute(newer);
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
        executor.execute(new MyExecutable(capture));
    }

    @Override
    public void onRawCaptured(int id, byte[] grays) {
        // debugging purpose (!)
    }

    public void stop() {
        Log.debug("CompressorEngine stop");
        if (executor == null) {
            return;
        }
        executor.shutdown();
    }

    private class MyExecutable extends Executable {
        private final Capture capture;

        MyExecutable(Capture capture) {
            super(executor);
            this.capture = capture;
        }

        @Override
        protected void execute() throws IOException {
            final CompressorEngineConfiguration xconfiguration;
            final boolean xreconfigured;
            synchronized (reconfigurationLOCK) {
                xconfiguration = configuration;
                xreconfigured = reconfigured;
                if (reconfigured) {
                    cache = xconfiguration.useCache() ? new RegularTileCache(xconfiguration.getCacheMaxSize(), xconfiguration.getCachePurgeSize())
                            : new NullTileCache();
                    reconfigured = false;
                    Log.info("Compressor engine has been reconfigured [tile:" + capture.getId() + "] " + xconfiguration);
                }
            }
            final Compressor configuredCompressor = Compressor.get(xconfiguration.getMethod(), xconfiguration.getCompressionLevel());
            // 自适应压缩(仅 ZSTD):先编码出原始字节,再按"编码后大小/脏瓦片占比"决定是否压缩、用哪个级别。
            // 非 ZSTD 方法(RLE 方式可能不同)保持原样,避免编解码两端 RLE 不一致。
            final CompressionMethod method;
            final MemByteBuffer compressed;
            if (configuredCompressor.getMethod() == CompressionMethod.ZSTD) {
                final MemByteBuffer encoded = configuredCompressor.encode(cache, capture);
                if (encoded.size() <= Constants.ADAPTIVE_SKIP_COMPRESSION_BYTES) {
                    // 小帧:zstd 固定开销大于收益,直接以 NONE 发送(解码端按每帧携带的 method 选择解压器)
                    compressed = encoded;
                    method = CompressionMethod.NONE;
                } else {
                    final int level = chooseZstdLevel(capture, xconfiguration.getCompressionLevel());
                    compressed = Compressor.get(CompressionMethod.ZSTD, level).zip(encoded);
                    method = CompressionMethod.ZSTD;
                }
            } else {
                compressed = configuredCompressor.compress(cache, capture);
                method = configuredCompressor.getMethod();
            }

            // Possibly blocking - no problem as we'll replace (and merge) in our queue
            // the oldest capture (if any) until we can compress it and send it to the next
            // stage of processing.
            if (!xreconfigured) {
                fireOnCompressed(capture.getId(), method, null, compressed);
            } else {
                // we have to send the whole configuration => de-compressor synchronization (!)
                fireOnCompressed(capture.getId(), method, xconfiguration, compressed);
            }
            cache.onCaptureProcessed();
        }

        /**
         * 按脏瓦片占比选择 ZSTD 级别:大部分瓦片都在变化的帧(全屏滚动/视频/游戏)压缩收益有限、
         * 耗时却随级别线性上升,降级到负级别换取吞吐;其余帧保持用户配置级别。
         */
        private int chooseZstdLevel(Capture capture, int configuredLevel) {
            if (configuredLevel <= Constants.ADAPTIVE_HIGH_DYNAMIC_ZSTD_LEVEL) {
                // 用户本身已经配置了负级别,尊重用户配置
                return configuredLevel;
            }
            final int totalTiles = capture.getTileCount();
            if (totalTiles > 0) {
                final double dirtyRatio = (double) capture.getDirtyTileCount() / totalTiles;
                if (dirtyRatio >= Constants.ADAPTIVE_HIGH_DIRTY_RATIO) {
                    return Math.max(Constants.ADAPTIVE_HIGH_DYNAMIC_ZSTD_LEVEL,
                            configuredLevel - Constants.ADAPTIVE_HIGH_DYNAMIC_LEVEL_DROP);
                }
            }
            return configuredLevel;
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
