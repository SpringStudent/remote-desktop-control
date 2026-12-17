package io.github.springstudent.dekstop.client.bean;


import io.github.springstudent.dekstop.common.bean.MemByteBuffer;
import io.github.springstudent.dekstop.common.log.Log;
import java.awt.*;
import java.awt.color.ColorSpace;
import java.awt.image.*;
import java.util.AbstractMap;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.Arrays.stream;

public class Capture {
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

	private final Dimension captureDimension;

	private final Dimension tileDimension;

	/**
	 * 本帧是彩色(4 字节/像素)还是灰阶(1 字节/像素)。由被控端随帧头一起下发,
	 * 控制端不再根据瓦片字节数猜测 —— 单级瓦片(整块同色)在编解码两端都不携带像素大小,
	 * 过去按"瓦片长度 == 宽*高"猜测会把灰阶帧里的全单级瓦片帧误判成彩色帧。
	 */
	private final boolean color;

	private final CaptureTile[] dirty;

	public Capture(int captureId, boolean reset, int skipped, int merged, Dimension captureDimension, Dimension tileDimension, CaptureTile[] dirty, boolean color) {
		this.id = captureId;
		this.reset = reset;
		this.skipped = new AtomicInteger(skipped);
		this.merged = new AtomicInteger(merged);
		this.captureDimension = new Dimension(captureDimension);
		this.tileDimension = new Dimension(tileDimension);
		this.color = color;
		this.dirty = dirty.clone();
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

	/**
	 * Based on the gray level data (not the RGB capture).
	 * <p/>
	 * That's the actual payload size of a capture to paint it on the screen -
	 * that's the only amount of data I would need to send to the assistant over
	 * the network. But I've to send some extra-info for the location, size,
	 * etc... as well as some un-marshalling extra-stuff (e.g., len). Then, I'm
	 * going to encode and compress all that data and I want to compute on the
	 * assistant side the actual compression ratio compared to that initial
	 * amount of byte.
	 * <p/>
	 * Note that the actual number of gray levels does not change that original
	 * amount as I want to see the impact on the compression of using a smaller
	 * number of gray levels.
	 */
	private int computeInitialByteCount() {
		return stream(dirty).filter(Objects::nonNull).mapToInt(tile -> tile.getCapture().size()).sum();
	}

	public int getWidth() {
		return captureDimension.width;
	}

	public int getHeight() {
		return captureDimension.height;
	}

	public int getTWidth() {
		return tileDimension.width;
	}

	public int getTHeight() {
		return tileDimension.height;
	}

	public int getDirtyTileCount() {
		return (int) stream(dirty).filter(Objects::nonNull).count();
	}

	/**
	 * 瓦片总数(含未变化的 null 槽位)。
	 */
	public int getTileCount() {
		return dirty.length;
	}

	public CaptureTile[] getDirtyTiles() {
		return dirty.clone();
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

	/**
	 * Tile-rectangle buffer to screen-rectangle buffer. (monochromatic, 1 byte per pixel)
	 */
	private AbstractMap.SimpleEntry<BufferedImage, byte[]> createBufferedMonochromeImage(byte[] prevBuffer, int prevWidth, int prevHeight) {
		final int capWidth = captureDimension.width;
		final int capHeight = captureDimension.height;
		final byte[] buffer = (prevBuffer != null && capWidth == prevWidth && capHeight == prevHeight && prevBuffer.length == capWidth * capHeight) ? prevBuffer : new byte[capWidth * capHeight];
		stream(dirty)
				.parallel()
				.filter(Objects::nonNull)
				.forEach(tile -> {
					final MemByteBuffer src = tile.getCapture();
					// 每个瓦片只取一次底层数组;原来放在行循环里,每行都会 Arrays.copyOf 整个瓦片
					final byte[] srcBytes = src.rawBuffer();
					final int tileWidth = tile.getWidth();
					final int tileHeight = tile.getHeight();
					final int srcSize = tileWidth * tileHeight;
					int destPos = tile.getY() * capWidth + tile.getX();
					if (src.size() == srcSize) {
						for (int srcPos = 0; srcPos + tileWidth <= srcSize; srcPos += tileWidth) {
							System.arraycopy(srcBytes, srcPos, buffer, destPos, tileWidth);
							destPos += capWidth;
						}
					} else if (src.size() >= srcSize * 4) {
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
				});

		final DataBufferByte dbuffer = new DataBufferByte(buffer, buffer.length);
		final WritableRaster raster = Raster.createInterleavedRaster(dbuffer, capWidth, capHeight, capWidth, 1, new int[] { 0 }, null);
		final ColorModel cm = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_GRAY), new int[] { 8 }, false, false, Transparency.OPAQUE, DataBuffer.TYPE_BYTE);
		return new AbstractMap.SimpleEntry<>(new BufferedImage(cm, raster, false, null), buffer);
	}

	/**
	 * Tile-rectangle buffer to screen-rectangle buffer. (color, 4 bytes per pixel)
	 */
	private AbstractMap.SimpleEntry<BufferedImage, byte[]> createBufferedColorImage(byte[] prevBuffer, int prevWidth, int prevHeight) {
		final int capWidth = captureDimension.width;
		final int capHeight = captureDimension.height;
		final byte[] buffer = (prevBuffer != null && capWidth == prevWidth && capHeight == prevHeight && prevBuffer.length == capWidth * capHeight * 4) ? prevBuffer : new byte[capWidth * capHeight * 4];
		final int capWidthByteSize = capWidth * 4;
		stream(dirty)
				.parallel()
				.filter(Objects::nonNull)
				.forEach(tile -> {
					final MemByteBuffer src = tile.getCapture();
					// 每个瓦片只取一次底层数组;原来放在行循环里,每行都会 Arrays.copyOf 整个瓦片
					final byte[] srcBytes = src.rawBuffer();
					final int tileWidth = tile.getWidth();
					final int tileHeight = tile.getHeight();
					final int tileWidthByteSize = tileWidth * 4;
					final int srcSize = tileWidthByteSize * tileHeight;
					int destPos = tile.getY() * capWidthByteSize + tile.getX() * 4;
					if (src.size() >= srcSize) {
						for (int srcPos = 0; srcPos + tileWidthByteSize <= srcSize; srcPos += tileWidthByteSize) {
							System.arraycopy(srcBytes, srcPos, buffer, destPos, tileWidthByteSize);
							destPos += capWidthByteSize;
						}
					} else if (src.size() == tileWidth * tileHeight) {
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
				});

		final DataBufferByte dbuffer = new DataBufferByte(buffer, buffer.length);
		final WritableRaster raster = Raster.createInterleavedRaster(dbuffer, capWidth, capHeight, capWidthByteSize , 4, new int[] { 1, 2, 3 }, null);
		final ColorModel cm = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_sRGB), false, false, Transparency.OPAQUE, DataBuffer.TYPE_BYTE);
		return new AbstractMap.SimpleEntry<>(new BufferedImage(cm, raster, false, null), buffer);
	}
}