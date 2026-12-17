package io.github.springstudent.dekstop.client.capture;

import io.github.springstudent.dekstop.client.bean.Capture;
import io.github.springstudent.dekstop.client.bean.CaptureTile;
import io.github.springstudent.dekstop.client.bean.Listeners;
import io.github.springstudent.dekstop.client.concurrent.RunnableEx;
import io.github.springstudent.dekstop.common.bean.Gray8Bits;
import io.github.springstudent.dekstop.common.configuration.CaptureEngineConfiguration;
import io.github.springstudent.dekstop.common.configuration.ReConfigurable;
import io.github.springstudent.dekstop.common.log.Log;
import io.github.springstudent.dekstop.common.utils.UnitUtilities;

import java.awt.*;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.zip.Adler32;

import static java.lang.Math.min;
import static java.lang.String.format;

public class CaptureEngine implements ReConfigurable<CaptureEngineConfiguration> {

    private static final Dimension TILE_DIMENSION = new Dimension(32, 32);

    private final Dimension captureDimension;

    private final CaptureFactory captureFactory;

    private final Listeners<CaptureEngineListener> listeners = new Listeners<>();

    /**
     * 采集线程与运行状态。start/stop 必须在 lifecycleLock 下串行,
     * 防止重复 start 产生多个采集线程同时向同一个压缩器发帧(模式/帧序号来回跳变)。
     */
    private final Object lifecycleLock = new Object();

    private Thread thread;

    private volatile boolean running;

    /**
     * 运行代次:每次 stop/start 都会递增,采集线程只认自己启动时的代次,
     * 即使旧线程因抓屏阻塞还没退出,也不会在新会话启动后继续采集。
     */
    private volatile long runGeneration;

    private boolean isActive(long generation) {
        return running && runGeneration == generation;
    }

    /**
     * 仅由采集线程使用,避免每个瓦片 new 一个 Adler32(每帧 2040 次分配)。
     */
    private final Adler32 adler32 = new Adler32();

    /**
     * 请求下一次采集发送全量复位帧(配置变更或压缩失败后由外部线程触发)。
     */
    public void requestReset() {
        synchronized (reconfigurationLOCK) {
            if (configuration != null) {
                this.reconfigured = true;
            }
        }
    }

    /**
     * 画面数据能不能发得出去(写缓冲未积压)。默认永远可发,由发送方(被控端)注入实际判断。
     */
    private volatile BooleanSupplier networkAvailableCheck = () -> true;

    /**
     * 仅由采集线程读写,用于只在状态切换时打日志。
     */
    private boolean networkPaused;

    /**
     * I keep only the checksum as I do not want to keep the referenceS to the
     * byte[] of the previous captureS.
     */
    private long[] previousCapture;

    private final Object reconfigurationLOCK = new Object();

    private CaptureEngineConfiguration configuration;

    private boolean reconfigured;

    public CaptureEngine(CaptureFactory captureFactory) {
        this.captureFactory = captureFactory;
        this.captureDimension = captureFactory.getDimension();
        final int x = (captureDimension.width + TILE_DIMENSION.width - 1) / TILE_DIMENSION.width;
        final int y = (captureDimension.height + TILE_DIMENSION.height - 1) / TILE_DIMENSION.height;
        this.previousCapture = new long[x * y];
        resetPreviousCapture();

    }

    @Override
    public void configure(CaptureEngineConfiguration configuration) {
        synchronized (reconfigurationLOCK) {
            this.configuration = configuration;
            this.reconfigured = true;
        }
    }

    @Override
    public void reconfigure(CaptureEngineConfiguration configuration) {
        configure(configuration);
    }

    /**
     * 注入"下游是否还跟得上"的判断,用于在下游拥塞时跳过采集。
     *
     * @param check 返回 false 表示画面数据已发不出去(发送通道写缓冲积压)
     */
    public void setNetworkAvailableCheck(BooleanSupplier check) {
        this.networkAvailableCheck = check;
    }

    public void addListener(CaptureEngineListener listener) {
        listeners.add(listener);
        // We're keeping locally a previous state, so we must be sure to send at
        // least once the previous capture state to the new listener.
        synchronized (reconfigurationLOCK) {
            this.reconfigured = true;
        }
    }

    public void start() {
        synchronized (lifecycleLock) {
            if (running && thread != null && thread.isAlive()) {
                Log.warn("CaptureEngine already started, ignore duplicate start");
                return;
            }
            Log.debug("CaptureEngine start");
            running = true;
            final long generation = ++runGeneration;
            this.thread = new Thread(new RunnableEx() {
                @Override
                protected void doRun() {
                    try {
                        CaptureEngine.this.mainLoop(generation);
                    } catch (InterruptedException e) {
                        // 停止时由 stop() 中断;恢复中断标志后正常退出,不能去中断别的线程
                        Thread.currentThread().interrupt();
                    }
                }
            }, "CaptureEngine");
            thread.start();
        }
    }

    public void stop() {
        synchronized (lifecycleLock) {
            running = false;
            runGeneration++;
            if (thread == null) {
                return;
            }
            Log.debug("CaptureEngine stop");
            Thread toStop = thread;
            toStop.interrupt();
            // 等待旧采集线程真正退出,避免切换屏幕/重连后旧线程继续采集并和新建线程一起发帧
            if (toStop != Thread.currentThread()) {
                try {
                    toStop.join(5000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (toStop.isAlive()) {
                Log.warn("CaptureEngine thread did not stop in time");
            }
            if (thread == toStop) {
                thread = null;
            }
        }
    }

    private void mainLoop(long generation) throws InterruptedException {
        Gray8Bits quantization = null;
        boolean captureColors = false;
        int tick = -1;
        int captureId = 0;
        int skipped = 0;
        AtomicBoolean reset = new AtomicBoolean(false);

        while (isActive(generation)) {
            synchronized (reconfigurationLOCK) {
                if (reconfigured) {
                    // assuming everything has changed (!)
                    quantization = configuration.getCaptureQuantization();
                    captureColors = configuration.isCaptureColors();
                    tick = configuration.getCaptureTick();
                    skipped = 0;
                    resetPreviousCapture();
                    // I'm using a flag to tag the capture as a RESET - it is then easier
                    // to handle the reset message until the assistant without having to
                    // change anything (e.g., merging mechanism in the compressor engine).
                    reset.set(true);
                    Log.info(format("Capture engine has been reconfigured [tile: %d] %s", captureId, configuration));
                    reconfigured = false;
                }
            }

            final int effectiveTick = Math.max(1, tick);
            if (!networkAvailableCheck.getAsBoolean()) {
                // 下游拥塞:跳过本次采集,把帧率降到链路能承受的水平。
                //
                // 这样不会丢数据:跳过采集就不会执行下面的 updatePreviousCapture,
                // 于是这些变化会在下一次采集时一并算进 dirty tiles 发出去。
                // 反过来,如果把已经压缩好的帧丢掉,那些 tile 就永远补不回来了
                // (被控端不会重发没有再次变化的 tile),表现为永久花屏。
                if (!networkPaused) {
                    networkPaused = true;
                    Log.info(format("网络拥塞,暂停采集(帧率自适应链路)[tile: %d]", captureId));
                }
                Thread.sleep(effectiveTick);
                ++skipped;
                ++captureId;
                continue;
            }
            if (networkPaused) {
                networkPaused = false;
                Log.info("网络恢复,继续采集");
            }

            ++captureId;
            final long frameStart = System.currentTimeMillis();
            final byte[] pixels = captureColors ? captureFactory.captureScreen(null) : captureFactory.captureScreen(quantization);

            if (pixels == null) {
                // testing purpose (!)
                Log.info("CaptureFactory has finished!");
                break;
            }
            if (!isActive(generation)) {
                break;
            }
            fireOnRawCaptured(captureId, pixels); // debugging purpose (!)
            final CaptureTile[] dirty = computeDirtyTiles(pixels, captureColors);

            if (dirty != null && isActive(generation)) {
                final Capture capture = new Capture(captureId, reset.get(), skipped, 0, captureDimension, TILE_DIMENSION, dirty, captureColors);
                fireOnCaptured(capture); // might update the capture (i.e., merging with previous not sent yet)
                updatePreviousCapture(capture);
                reset.set(false);
            }

            // 自适应节拍:处理耗时超过 tick 时不再按 tick 网格对齐等待(原逻辑会因此成倍跳帧),
            // 而是按实际耗时决定下一帧起点,把帧率稳定在硬件能承受的上限。
            final long cost = System.currentTimeMillis() - frameStart;
            // 本帧处理超出一个 tick 时,统计本帧因耗时被跳过的 tick 数;不能覆盖网络暂停分支累计的 skipped。
            final int costSkipped = cost > effectiveTick ? (int) Math.min(Integer.MAX_VALUE, cost / effectiveTick - 1) : 0;
            skipped = costSkipped;
            final long wait = frameStart + Math.max(effectiveTick, cost) - System.currentTimeMillis();
            if (wait > 0) {
                Thread.sleep(wait);
            }
        }
        Log.info("The capture engine has been stopped!");
    }

    private void resetPreviousCapture() {
        Arrays.fill(previousCapture, Long.MIN_VALUE);
    }

    private void updatePreviousCapture(Capture capture) {
        final CaptureTile[] dirtyTiles = capture.getDirtyTiles();
        for (int idx = 0; idx < dirtyTiles.length; idx++) {
            final CaptureTile dirtyTile = dirtyTiles[idx];
            if (dirtyTile != null) {
                previousCapture[idx] = dirtyTile.getChecksum();
            }
        }
    }

    private CaptureTile[] computeDirtyTiles(byte[] capture, boolean captureColors) {
        final int x = (captureDimension.width + TILE_DIMENSION.width - 1) / TILE_DIMENSION.width;
        final int y = (captureDimension.height + TILE_DIMENSION.height - 1) / TILE_DIMENSION.height;
        final int length = x * y;
        // change in screen resolution?
        if (length != previousCapture.length) {
            previousCapture = new long[length];
            resetPreviousCapture();
        }
        CaptureTile[] dirty = null;
        final int pixelSize = captureColors ? 4 : 1;
        final int screenRowBytes = captureDimension.width * pixelSize;
        int tileId = 0;
        for (int ty = 0; ty < captureDimension.height; ty += TILE_DIMENSION.height) {
            final int th = min(captureDimension.height - ty, TILE_DIMENSION.height);
            for (int tx = 0; tx < captureDimension.width; tx += TILE_DIMENSION.width) {
                final int tw = Math.min(captureDimension.width - tx, TILE_DIMENSION.width);
                // 直接对源画面按行校验,未变化的瓦片不再分配/拷贝 tile 数组(绝大多数瓦片都走这条路)
                final long cs = tileChecksum(capture, screenRowBytes, tx, ty, tw, th, pixelSize);
                if (cs != previousCapture[tileId]) {
                    final byte[] tileData = createTile(capture, captureDimension.width, tw, th, tx, ty, pixelSize);
                    // 延迟到确实有脏瓦片时才分配 dirty 数组,静止画面零多余分配
                    if (dirty == null) {
                        dirty = new CaptureTile[length];
                    }
                    dirty[tileId] = new CaptureTile(cs, tx, ty, tw, th, tileData);
                }
                ++tileId;
            }
        }
        return dirty;
    }

    /**
     * 按瓦片对应的行序列直接计算校验和,字节顺序与 {@link #createTile} 生成的瓦片数组一致。
     */
    private long tileChecksum(byte[] capture, int screenRowBytes, int tx, int ty, int tw, int th, int pixelSize) {
        adler32.reset();
        final int rowBytes = tw * pixelSize;
        int srcPos = ty * screenRowBytes + tx * pixelSize;
        for (int row = 0; row < th; row++) {
            adler32.update(capture, srcPos, rowBytes);
            srcPos += screenRowBytes;
        }
        return adler32.getValue();
    }

    /**
     * Screen-rectangle buffer to tile-rectangle buffer. Use pixelSize 4 for colored and 1 for gray pixels.
     */
    private static byte[] createTile(
            byte[] capture, int width, int tw, int th, int tx, int ty, int pixelSize) {

        final int capacity = tw * th * pixelSize;
        final byte[] tile = new byte[capacity];
        final int maxSrcPos = capture.length;

        int srcPos = ty * width * pixelSize + tx * pixelSize;
        int destPos = 0;

        final int screenRowIncrement = width * pixelSize;
        final int tileRowIncrement = tw * pixelSize;
        while (destPos < capacity && srcPos < maxSrcPos) {
            int copyLen = Math.min(tileRowIncrement, maxSrcPos - srcPos);
            copyLen = Math.min(copyLen, capacity - destPos);
            if (copyLen <= 0) break;
            System.arraycopy(capture, srcPos, tile, destPos, copyLen);

            srcPos += screenRowIncrement;
            destPos += tileRowIncrement;
        }
        return tile;
    }


    private void fireOnCaptured(Capture capture) {
        listeners.getListeners().forEach(listener -> listener.onCaptured(capture));
    }

    private void fireOnRawCaptured(int id, byte[] grays) {
        listeners.getListeners().forEach(listener -> listener.onRawCaptured(id, grays));
    }

}
