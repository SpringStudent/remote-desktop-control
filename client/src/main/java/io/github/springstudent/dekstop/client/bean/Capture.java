package io.github.springstudent.dekstop.client.bean;


import io.github.springstudent.dekstop.common.log.Log;
import java.awt.*;
import java.awt.color.ColorSpace;
import java.awt.image.*;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

public class Capture {
	/**
	 * 脏瓦片数超过该阈值才使用固定工作线程池并行拷贝;少量瓦片直接串行,
	 * 避免并行任务拆分/唤醒开销大于拷贝本身。
	 */
	private static final int PARALLEL_TILE_THRESHOLD = 64;

	private static final int RENDER_THREADS = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 1));

	private static final AtomicInteger RENDER_THREAD_ID = new AtomicInteger();

	/**
	 * 渲染拷贝专用固定线程池(daemon),不再使用 ForkJoinPool.commonPool,
	 * 避免并行流调度开销以及与解压/剪贴板等公共池任务竞争。
	 */
	private static final ExecutorService RENDER_EXECUTOR = RENDER_THREADS > 1
			? Executors.newFixedThreadPool(RENDER_THREADS, r -> {
				final Thread t = new Thread(r, "CaptureRender-" + RENDER_THREAD_ID.incrementAndGet());
				t.setDaemon(true);
				return t;
			})
			: null;

	private final int id;

	/**
	 * 复位帧标记:编码端会清空瓦片缓存、解码端重建整屏会话并重新确认彩色/灰阶模式。
	 * 合并(队列满时较旧帧并入较新帧)时不能被丢弃,否则切换彩色/灰阶后缓存和模式都不会刷新。
	 */
	private volatile boolean reset;

	/**
	 * @see #mergeDirtyTiles(Capture[])
	 */
	private final AtomicInteger skipped;

	/**
	 * @see #mergeDirtyTiles(Capture[])
	 */
	private final AtomicInteger merged;

	private final int captureWidth;

	private final int captureHeight;

	private final int tileWidth;

	private final int tileHeight;

	/**
	 * 本帧是彩色(4 字节/像素)还是灰阶(1 字节/像素)。由被控端随帧头一起下发,
	 * 控制端不再根据瓦片字节数猜测 —— 单级瓦片(整块同色)在编解码两端都不携带像素大小,
	 * 按"瓦片长度 == 宽*高"猜测会把灰阶帧里的全单级瓦片帧误判成彩色帧。
	 */
	private final boolean color;

	/**
	 * 所有权归本 Capture:构造后数组本身不再被外部复用或修改,合并时也只在本类内部修改。
	 * 这样构造帧时无需 clone,读取方也无需每次 getDirtyTiles() 再 clone。
	 */
	private final CaptureTile[] dirty;

	public Capture(int captureId, boolean reset, int skipped, int merged, Dimension captureDimension, Dimension tileDimension, CaptureTile[] dirty, boolean color) {
		this.id = captureId;
		this.reset = reset;
		this.skipped = new AtomicInteger(skipped);
		this.merged = new AtomicInteger(merged);
		this.captureWidth = captureDimension.width;
		this.captureHeight = captureDimension.height;
		this.tileWidth = tileDimension.width;
		this.tileHeight = tileDimension.height;
		this.color = color;
		this.dirty = dirty;
	}

	public boolean isColor() {
		return color;
	}

	public int getId() {
		return id;
	}

	public boolean isReset() {
		return reset;
	}

	public int getSkipped() {
		return skipped.get();
	}

	public int getMerged() {
		return merged.get();
	}

	private CaptureTile[] getDirty() {
		return dirty;
	}

	/**
	 * @see #computeInitialByteCount()
	 */
	public double computeCompressionRatio(int compressed) {
		return computeInitialByteCount() / (double) compressed;
	}

	private int computeInitialByteCount() {
		int bytes = 0;
		for (int idx = 0; idx < dirty.length; idx++) {
			final CaptureTile tile = dirty[idx];
			if (tile != null) {
				bytes += tile.getCaptureSize();
			}
		}
		return bytes;
	}

	public int getWidth() {
		return captureWidth;
	}

	public int getHeight() {
		return captureHeight;
	}

	public int getTWidth() {
		return tileWidth;
	}

	public int getTHeight() {
		return tileHeight;
	}

	public int getDirtyTileCount() {
		int count = 0;
		for (int idx = 0; idx < dirty.length; idx++) {
			if (dirty[idx] != null) {
				++count;
			}
		}
		return count;
	}

	/**
	 * 返回内部只读数组(不拷贝)。调用方不得修改数组内容或长度;
	 * 需要合并/修改只能通过 {@link #mergeDirtyTiles(Capture[])}。
	 */
	public CaptureTile[] getDirtyTiles() {
		return dirty;
	}

	public void mergeDirtyTiles(Capture[] olders) {
		int xskipped = 0;
		int xmerged = 0;
		for (Capture older : olders) {
			// 复位帧被队列合并时不能丢掉 reset:
			// 否则编码端不会清空瓦片缓存、解码端也不会重置缓存和会话模式,
			// 切换彩色/灰阶后旧模式的瓦片会混进新会话(渲染时 arraycopy 越界/花屏)。
			if (older.isReset()) {
				this.reset = true;
			}
			// 不同像素模式(1/4 字节每像素)的瓦片不能混用,只合并同模式的脏瓦片
			if (older.isColor() == this.color) {
				doMergeDirtyTiles(older);
			}
			xskipped += older.getSkipped();
			xmerged += older.getMerged();
		}
		skipped.addAndGet(xskipped);
		merged.set(1 + xmerged);
		Log.warn(String.format("Merged [id:%d][count:%d][skipped:%d][merged:%d]", id, olders.length, skipped.get(), merged.get()));
	}

	/**
	 * <pre>
	 * [ this ] [+] [ older ]
	 *    x            -       :  this.tile  =  this.tile
	 *    x            x       :  this.tile  =  this.tile
	 *    -            x       :  this.tile  =  older.tile
	 * </pre>
	 */
	private void doMergeDirtyTiles(Capture older) {
		// The only way the tile 'length' may change is when the capture engine
		// has been re-configured.
		// In that case (for the sake of simplicity) a FULL capture will be
		// sent.
		if (dirty.length != older.getDirty().length) {
			return; // we're keeping the newest (FULL capture anyway)
		}

		CaptureTile[] olderDirty = older.getDirty();
		for (int idx = 0; idx < dirty.length; idx++) {
			if (olderDirty[idx] != null && dirty[idx] == null) {
				dirty[idx] = olderDirty[idx];
			}
		}
	}

	/**
	 * Tile-rectangle buffer to screen-rectangle buffer.
	 */
	public AbstractMap.SimpleEntry<BufferedImage, byte[]> createBufferedImage(byte[] prevBuffer, int prevWidth, int prevHeight) {
		// 模式由帧头显式携带,不能根据瓦片大小推断:灰阶帧如果只脏了几个"单级瓦片"(整块同色),
		// 这些瓦片会被物化成 4 字节/像素,按大小猜测就会把灰阶帧误判为彩色帧,
		// 导致缓冲区在 2MB/8MB 之间来回切换、整屏清空重画,表现为灰阶/彩色画面剧烈闪烁。
		return color
				? createBufferedColorImage(prevBuffer, prevWidth, prevHeight)
				: createBufferedMonochromeImage(prevBuffer, prevWidth, prevHeight);
	}

	private interface TileRangeTask {
		void copy(int from, int to);
	}

	/**
	 * 按脏瓦片数量自适应选择串行或固定线程池分片并行。
	 */
	private void runTileRanges(final TileRangeTask task) {
		final int len = dirty.length;
		final int dirtyCount = getDirtyTileCount();
		if (RENDER_EXECUTOR == null || dirtyCount <= PARALLEL_TILE_THRESHOLD) {
			task.copy(0, len);
			return;
		}
		final int parts = Math.min(RENDER_THREADS, dirtyCount);
		final int step = (len + parts - 1) / parts;
		final List<Future<?>> futures = new ArrayList<>(parts - 1);
		for (int part = 0; part < parts - 1; part++) {
			final int from = part * step;
			final int to = Math.min(len, from + step);
			if (from < to) {
				futures.add(RENDER_EXECUTOR.submit(() -> task.copy(from, to)));
			}
		}
		final int lastFrom = (parts - 1) * step;
		if (lastFrom < len) {
			task.copy(lastFrom, len);
		}
		boolean interrupted = false;
		Throwable failure = null;
		for (Future<?> future : futures) {
			try {
				future.get();
			} catch (InterruptedException e) {
				interrupted = true;
			} catch (ExecutionException e) {
				if (failure == null) {
					failure = e.getCause();
				}
			}
		}
		if (interrupted) {
			Thread.currentThread().interrupt();
		}
		if (failure != null) {
			if (failure instanceof RuntimeException) {
				throw (RuntimeException) failure;
			}
			if (failure instanceof Error) {
				throw (Error) failure;
			}
			throw new RuntimeException(failure);
		}
	}

	private void copyMonochromeRange(int from, int to, byte[] buffer, int capWidth) {
		for (int idx = from; idx < to; idx++) {
			final CaptureTile tile = dirty[idx];
			if (tile == null) {
				continue;
			}
			final byte[] srcBytes = tile.getCaptureBytes();
			final int srcLen = tile.getCaptureSize();
			final int tileWidth = tile.getWidth();
			final int tileHeight = tile.getHeight();
			final int srcSize = tileWidth * tileHeight;
			int destPos = tile.getY() * capWidth + tile.getX();
			if (srcLen == srcSize) {
				for (int srcPos = 0; srcPos + tileWidth <= srcSize; srcPos += tileWidth) {
					System.arraycopy(srcBytes, srcPos, buffer, destPos, tileWidth);
					destPos += capWidth;
				}
			} else if (srcLen >= srcSize * 4) {
				// 防御:彩色瓦片(4 字节/像素,A R G B)落进灰阶渲染,
				// 按亮度取 1 字节/像素,避免混入不同模式瓦片时 arraycopy 越界
				for (int y = 0; y < tileHeight; y++) {
					int sp = y * tileWidth * 4;
					int dp = destPos;
					for (int x = 0; x < tileWidth; x++) {
						final int r = srcBytes[sp + 1] & 0xFF;
						final int g = srcBytes[sp + 2] & 0xFF;
						final int b = srcBytes[sp + 3] & 0xFF;
						buffer[dp++] = (byte) ((r * 299 + g * 587 + b * 114) / 1000);
						sp += 4;
					}
					destPos += capWidth;
				}
			}
		}
	}

	private void copyColorRange(int from, int to, byte[] buffer, int capWidthByteSize) {
		for (int idx = from; idx < to; idx++) {
			final CaptureTile tile = dirty[idx];
			if (tile == null) {
				continue;
			}
			final byte[] srcBytes = tile.getCaptureBytes();
			final int srcLen = tile.getCaptureSize();
			final int tileWidth = tile.getWidth();
			final int tileHeight = tile.getHeight();
			final int tileWidthByteSize = tileWidth * 4;
			final int srcSize = tileWidthByteSize * tileHeight;
			int destPos = tile.getY() * capWidthByteSize + tile.getX() * 4;
			if (srcLen >= srcSize) {
				for (int srcPos = 0; srcPos + tileWidthByteSize <= srcSize; srcPos += tileWidthByteSize) {
					System.arraycopy(srcBytes, srcPos, buffer, destPos, tileWidthByteSize);
					destPos += capWidthByteSize;
				}
			} else if (srcLen == tileWidth * tileHeight) {
				// 防御:灰阶瓦片(1 字节/像素)落进彩色渲染,按 4 字节/像素铺开,
				// 避免混入不同模式瓦片时 arraycopy 越界并把整条解压线程打死
				for (int y = 0; y < tileHeight; y++) {
					int sp = y * tileWidth;
					int dp = destPos;
					for (int x = 0; x < tileWidth; x++) {
						final byte g = srcBytes[sp++];
						buffer[dp] = g;
						buffer[dp + 1] = g;
						buffer[dp + 2] = g;
						buffer[dp + 3] = g;
						dp += 4;
					}
					destPos += capWidthByteSize;
				}
			}
		}
	}

	/**
	 * Tile-rectangle buffer to screen-rectangle buffer. (monochromatic, 1 byte per pixel)
	 */
	private AbstractMap.SimpleEntry<BufferedImage, byte[]> createBufferedMonochromeImage(byte[] prevBuffer, int prevWidth, int prevHeight) {
		final int capWidth = captureWidth;
		final int capHeight = captureHeight;
		final byte[] buffer = (prevBuffer != null && capWidth == prevWidth && capHeight == prevHeight && prevBuffer.length == capWidth * capHeight) ? prevBuffer : new byte[capWidth * capHeight];
		runTileRanges((from, to) -> copyMonochromeRange(from, to, buffer, capWidth));

		final DataBufferByte dbuffer = new DataBufferByte(buffer, buffer.length);
		final WritableRaster raster = Raster.createInterleavedRaster(dbuffer, capWidth, capHeight, capWidth, 1, new int[] { 0 }, null);
		final ColorModel cm = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_GRAY), new int[] { 8 }, false, false, Transparency.OPAQUE, DataBuffer.TYPE_BYTE);
		return new AbstractMap.SimpleEntry<>(new BufferedImage(cm, raster, false, null), buffer);
	}

	/**
	 * Tile-rectangle buffer to screen-rectangle buffer. (color, 4 bytes per pixel)
	 */
	private AbstractMap.SimpleEntry<BufferedImage, byte[]> createBufferedColorImage(byte[] prevBuffer, int prevWidth, int prevHeight) {
		final int capWidth = captureWidth;
		final int capHeight = captureHeight;
		final int capWidthByteSize = capWidth * 4;
		final byte[] buffer = (prevBuffer != null && capWidth == prevWidth && capHeight == prevHeight && prevBuffer.length == capWidth * capHeight * 4) ? prevBuffer : new byte[capWidth * capHeight * 4];
		runTileRanges((from, to) -> copyColorRange(from, to, buffer, capWidthByteSize));

		final DataBufferByte dbuffer = new DataBufferByte(buffer, buffer.length);
		final WritableRaster raster = Raster.createInterleavedRaster(dbuffer, capWidth, capHeight, capWidthByteSize, 4, new int[] { 1, 2, 3 }, null);
		final ColorModel cm = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_sRGB), false, false, Transparency.OPAQUE, DataBuffer.TYPE_BYTE);
		return new AbstractMap.SimpleEntry<>(new BufferedImage(cm, raster, false, null), buffer);
	}
}
