package io.github.springstudent.dekstop.client.bean;


import io.github.springstudent.dekstop.common.bean.MemByteBuffer;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.zip.Adler32;

public class CaptureTile {
	public static final CaptureTile MISSING = new CaptureTile();

	private final long checksum;

	private final int x;

	private final int y;

	private final int width;

	private final int height;

	/**
	 * 瓦片像素数据(不可变快照:构造后不再修改)。直接用 byte[] + size 存储,
	 * 避免每个瓦片额外分配 Position / MemByteBuffer 包装对象。
	 */
	private final byte[] capture;

	private final int captureSize;

	private final int singleLevel;

	/**
	 * Created from a cache - testing purpose - I've to identify that kind of
	 * tile as the Adler32 is not perfect and from time to time I've a few
	 * erroneous pixels when comparing initial capture (coming from the
	 * assisted) to the decompressed captures in the assistant.
	 */
	private final boolean fromCache;

	private CaptureTile() {
		this.checksum = -1;
		this.x = -1;
		this.y = -1;
		this.width = -1;
		this.height = -1;
		this.capture = null;
		this.captureSize = 0;
		this.singleLevel = -1;
		this.fromCache = false;
	}

	public CaptureTile(long checksum, Position position, int width, int height, byte[] capture) {
		this(checksum, position.getX(), position.getY(), width, height, capture);
	}

	public CaptureTile(long checksum, int x, int y, int width, int height, byte[] capture) {
		this.checksum = checksum;
		this.x = x;
		this.y = y;
		this.width = width;
		this.height = height;
		this.capture = capture;
		this.captureSize = capture == null ? 0 : capture.length;
		this.singleLevel = computeSingleLevel(this.capture, this.captureSize);
		this.fromCache = false;
	}

	/**
	 * Assisted to assistant : result of network data decompression.
	 */
	public CaptureTile(XYWH xywh, MemByteBuffer capture) {
		final byte[] bytes = capture.rawBuffer();
		final int size = capture.size();
		this.checksum = computeChecksum(bytes, 0, size); // cache usage (!)
		this.x = xywh.x;
		this.y = xywh.y;
		this.width = xywh.w;
		this.height = xywh.h;
		this.capture = bytes;
		this.captureSize = size;
		this.singleLevel = -1;
		this.fromCache = false;
	}

	/**
	 * Assisted to assistant : result of network data decompression (single level tile).
	 * <p>
	 * 单级瓦片在线上只传 2 个字节,不携带像素大小,必须由调用方按帧的彩色/灰阶模式
	 * 传入 color,决定物化缓冲区是 4 字节还是 1 字节/像素。
	 */
	public CaptureTile(XYWH xywh, byte singleLevel, boolean color) {
		this.checksum = -1;
		this.x = xywh.x;
		this.y = xywh.y;
		this.width = xywh.w;
		this.height = xywh.h;
		final byte[] data = new byte[width * height * (color ? 4 : 1)];
		Arrays.fill(data, singleLevel);
		this.capture = data;
		this.captureSize = data.length;
		this.singleLevel = singleLevel & 0xFF;
		this.fromCache = false;
	}

	/**
	 * Assisted to assistant : result of network data decompression (from the cache).
	 */
	public CaptureTile(XYWH xywh, CaptureTile cached, boolean color) {
		this.checksum = -1;
		this.x = xywh.x;
		this.y = xywh.y;
		this.width = xywh.w;
		this.height = xywh.h;
		if (cached == MISSING || cached.capture == null) {
			this.capture = new byte[width * height * (color ? 4 : 1)]; // black image (!)
			this.captureSize = this.capture.length;
		} else {
			this.capture = cached.capture; // sharing immutable tile bytes
			this.captureSize = cached.captureSize;
		}
		this.singleLevel = -1;
		this.fromCache = true;
	}

	private static final ThreadLocal<Adler32> ADLER32 = ThreadLocal.withInitial(Adler32::new);

	public static long computeChecksum(byte[] data, int offset, int len) {
		// 复用线程内的 Adler32,避免每个瓦片都 new 一个(解压端每帧最多 2040 次)
		final Adler32 checksum = ADLER32.get();
		checksum.reset();
		checksum.update(data, offset, len);
		return checksum.getValue();
	}

	public long getChecksum() {
		return checksum;
	}

	public int getX() {
		return x;
	}

	public int getY() {
		return y;
	}

	public int getWidth() {
		return width;
	}

	public int getHeight() {
		return height;
	}

	/**
	 * 兼容旧调用:返回共享底层数组的只读视图包装,不拷贝数据。
	 */
	public MemByteBuffer getCapture() {
		return capture == null ? null : new MemByteBuffer(capture, captureSize);
	}

	/**
	 * 底层像素数组(只读,有效长度见 {@link #getCaptureSize()})。
	 */
	public byte[] getCaptureBytes() {
		return capture;
	}

	/**
	 * 像素数组有效字节数。
	 */
	public int getCaptureSize() {
		return captureSize;
	}

	/**
	 * @return -1 if not applicable.
	 */
	public int getSingleLevel() {
		return singleLevel;
	}

	public boolean isFromCache() {
		return fromCache;
	}

	private static int computeSingleLevel(byte[] capture, int size) {
		if (capture == null || size <= 0) {
			return -1;
		}
		final byte level = capture[0];
		for (int idx = 1; idx < size; idx++) {
			if (capture[idx] != level) {
				return -1; // multi-level
			}
		}
		// 返回 0..255 的无符号值,避免 0xFF 变成 -1 与"非单级"哨兵冲突。
		return level & 0xFF;
	}

	// =================================================================================================================
	//
	// A bit of caching to compute the conversion : t-id => tx, ty, tw, th
	//
	// =================================================================================================================

	public static class XYWH {
		final int x;
		final int y;
		final int w;
		final int h;

		XYWH(int x, int y, int w, int h) {
			this.x = x;
			this.y = y;
			this.w = w;
			this.h = h;
		}

		public int getX() {
			return x;
		}

		public int getY() {
			return y;
		}

		public int getWidth() {
			return w;
		}

		public int getHeight() {
			return h;
		}

		public boolean equals(int x, int y, int w, int h) {
			return x == this.x && y == this.y && w == this.w && h == this.h;
		}
	}

	private static final class XYWHKey {
		final int captureWidth;
		final int captureHeight;
		final int tileWidth;
		final int tileHeight;

		XYWHKey(int captureWidth, int captureHeight, int tileWidth, int tileHeight) {
			this.captureWidth = captureWidth;
			this.captureHeight = captureHeight;
			this.tileWidth = tileWidth;
			this.tileHeight = tileHeight;
		}

		@Override
		public boolean equals(Object o) {
			if (this == o) {
				return true;
			}
			if (!(o instanceof XYWHKey)) {
				return false;
			}
			final XYWHKey other = (XYWHKey) o;
			return captureWidth == other.captureWidth && captureHeight == other.captureHeight
					&& tileWidth == other.tileWidth && tileHeight == other.tileHeight;
		}

		@Override
		public int hashCode() {
			int result = captureWidth;
			result = 31 * result + captureHeight;
			result = 31 * result + tileWidth;
			result = 31 * result + tileHeight;
			return result;
		}
	}

	/**
	 * 按 (captureWidth, captureHeight, tileWidth, tileHeight) 分别缓存不可变的瓦片坐标表。
	 * 编码端与解码端可能同时使用不同分辨率,原单一静态缓存会互相覆盖并每帧重建/复制整个数组;
	 * 这里返回共享数组,调用方只读不得修改。
	 */
	private static final ConcurrentMap<XYWHKey, XYWH[]> XYWH_CACHE = new ConcurrentHashMap<>();

	public static XYWH[] getXYWH(int captureWidth, int captureHeight, int tileWidth, int tileHeight) {
		final XYWHKey key = new XYWHKey(captureWidth, captureHeight, tileWidth, tileHeight);
		XYWH[] xywh = XYWH_CACHE.get(key);
		if (xywh == null) {
			final XYWH[] computed = computeXYWH(captureWidth, captureHeight, tileWidth, tileHeight);
			final XYWH[] existing = XYWH_CACHE.putIfAbsent(key, computed);
			xywh = existing != null ? existing : computed;
		}
		return xywh;
	}

	private static XYWH[] computeXYWH(int captureWidth, int captureHeight, int tileWidth, int tileHeight) {
		final int x = (captureWidth + tileWidth - 1) / tileWidth;
		final int y = (captureHeight + tileHeight - 1) / tileHeight;
		final XYWH[] xywh = new XYWH[x * y];
		int tileId = 0;
		for (int ty = 0; ty < captureHeight; ty += tileHeight) {
			final int th = Math.min(captureHeight - ty, tileHeight);
			for (int tx = 0; tx < captureWidth; tx += tileWidth) {
				final int tw = Math.min(captureWidth - tx, tileWidth);
				xywh[tileId++] = new XYWH(tx, ty, tw, th);
			}
		}
		return xywh;
	}
}
