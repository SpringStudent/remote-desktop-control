package io.github.springstudent.dekstop.client.squeeze;


import io.github.springstudent.dekstop.client.bean.Capture;
import io.github.springstudent.dekstop.client.bean.CaptureTile;
import io.github.springstudent.dekstop.common.bean.CompressionMethod;
import io.github.springstudent.dekstop.common.bean.Constants;
import io.github.springstudent.dekstop.common.bean.MemByteBuffer;
import io.github.springstudent.dekstop.common.log.Log;

import java.awt.*;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

public final class Compressor {
    /**
     * NONE. (testing only)
     */
    private static final Compressor NULL_COMPRESSOR = new Compressor(CompressionMethod.NONE, new NullRunLengthEncoder(), new NullZipper());

    /**
     * ZIP (with regular run-length-encoding).
     */
    private static final Compressor ZIP_COMPRESSOR = new Compressor(CompressionMethod.ZIP, new RegularRunLengthEncoder(), new ZipZipper());

    /**
     * XZ.
     */
    private static final Compressor XZ_COMPRESSOR = new Compressor(CompressionMethod.XZ, new NullRunLengthEncoder(), new XzZipper());

    /**
     * ZSTD (default level).
     */
    private static final Compressor ZSTD_COMPRESSOR = new Compressor(CompressionMethod.ZSTD, new NullRunLengthEncoder(), new ZstdZipper());

    /**
     * Cache ZSTD compressors by compression level so we don't recreate them per capture.
     */
    private static final ConcurrentMap<Integer, Compressor> ZSTD_BY_LEVEL = new ConcurrentHashMap<>();

    private final CompressionMethod method;

    private final RunLengthEncoder rle;

    private final Zipper zipper;

    private Compressor(CompressionMethod method, RunLengthEncoder rle, Zipper zipper) {
        this.method = method;
        this.rle = rle;
        this.zipper = zipper;
    }

    /**
     * @deprecated use {@link #get(CompressionMethod, int)} to control compression level for ZSTD
     */
    @Deprecated
    public static Compressor get(CompressionMethod method) {
        return get(method, Constants.DEFAULT_ZSTD_COMPRESSION_LEVEL);
    }

    /**
     * Get a compressor for the given method and ZSTD compression level.
     * The level parameter is ignored for non-ZSTD methods.
     *
     * @param method           compression algorithm
     * @param compressionLevel ZSTD compression level (1 = fastest, 22 = max). Only used when method == ZSTD.
     */
    public static Compressor get(CompressionMethod method, int compressionLevel) {
        switch (method) {
            case ZIP:
                return ZIP_COMPRESSOR;
            case XZ:
                return XZ_COMPRESSOR;
            case ZSTD:
                if (compressionLevel == Constants.DEFAULT_ZSTD_COMPRESSION_LEVEL) {
                    return ZSTD_COMPRESSOR;
                }
                return ZSTD_BY_LEVEL.computeIfAbsent(compressionLevel,
                        level -> new Compressor(CompressionMethod.ZSTD, new NullRunLengthEncoder(), new ZstdZipper(level)));
            case NONE:
                return NULL_COMPRESSOR;
            default:
                throw new IllegalArgumentException("Unsupported compressor configuration [" + method + "]!");
        }
    }

    public CompressionMethod getMethod() {
        return method;
    }

    public MemByteBuffer compress(TileCache cache, Capture capture) throws IOException {
        if (capture.isReset()) {
            Log.debug("Clear compressor cache [tile:" + capture.getId() + "]");
            cache.clear(); // here for symmetry with the de-compressor (!)
        }
        final MemByteBuffer encoded = new MemByteBuffer(estimateEncodedSize(cache, capture));
        encoded.writeInt(capture.getId());
        // 帧头 reset 字节复用(不增加字节数): bit0 = reset, bit1 = color, bit2 = 本帧带模式标志。
        // 每帧都携带修复后的帧模式,而不是只在 reset 帧携带:
        // 队列满时较旧的 reset 帧可能被合并进较新的帧,如果模式只挂在 reset 帧上,
        // 合并后解码端会沿用旧模式、旧缓存(再切换彩色/灰阶时就会把 1 字节瓦片按 4 字节渲染而越界)。
        // 旧版解码端只认 `== 1` 为 reset,遇到 4/5/6/7 只当非 reset 处理,也不会错位。
        final int flags = 4 | (capture.isColor() ? 2 : 0) | (capture.isReset() ? 1 : 0);
        encoded.write(flags);
        encoded.write(capture.getSkipped()); // as a byte (!)
        encoded.write(capture.getMerged()); // as a byte (!)
        encoded.writeShort(capture.getWidth());
        encoded.writeShort(capture.getHeight());
        encoded.writeShort(capture.getTWidth());
        encoded.writeShort(capture.getTHeight());
        final CaptureTile[] tiles = capture.getDirtyTiles();
        int idx = 0;
        while (idx < tiles.length) {
            final int markerCount = computeMarkerCount(tiles, idx);
            if (markerCount > 0) {
                encoded.write(markerCount); // non-null tile(s) count
                for (int tidx = idx; tidx < idx + markerCount; tidx++) {
                    encodeTile(cache, rle, encoded, tiles[tidx]);
                }
                idx += markerCount;
            } else {
                encoded.write(markerCount); // null tile(s) count
                idx += (-markerCount + 1);
            }
        }
        return zipper.zip(encoded);
    }

    /**
     * 预估未压缩帧大小(帧头 + 标记字节 + 单级/缓存命中/未缓存瓦片),
     * 用于一次性预分配输出缓冲区,避免写入过程中反复 Arrays.copyOf 扩容。
     */
    private static int estimateEncodedSize(TileCache cache, Capture capture) {
        // int id(4) + flags(1) + skipped(1) + merged(1) + 4 个 short 尺寸(8)
        int size = 15;
        final CaptureTile[] tiles = capture.getDirtyTiles();
        size += (tiles.length >> 6) + 2; // marker 字节上界
        for (int idx = 0; idx < tiles.length; idx++) {
            final CaptureTile tile = tiles[idx];
            if (tile == null) {
                continue;
            }
            if (tile.getSingleLevel() >= 0) {
                size += 2; // single-level short
            } else if (cache.contains(cache.getCacheId(tile))) {
                size += 6; // short marker + int cacheId
            } else {
                // short marker + RLE 数据(通常不超过原始大小,保留少量膨胀余量)
                final int captureSize = tile.getCaptureSize();
                size += 2 + captureSize + (captureSize >> 7) + 8;
            }
        }
        return Math.max(64, size);
    }

    /**
     * <pre>
     * [    1 .. 127 ] : N non null tiles
     * [ -128 .. 0   ] : (-N+1) null tiles
     * </pre>
     */
    private static int computeMarkerCount(CaptureTile[] tiles, int from) {
        final CaptureTile tile = tiles[from++];
        if (tile == null) {
            int count = 0;
            while (count < 128 && from < tiles.length && tiles[from++] == null) {
                ++count;
            }
            return -count;
        }
        int count = 1;
        while (count < 127 && from < tiles.length && tiles[from++] != null) {
            ++count;
        }
        return count;
    }

    private static void encodeTile(TileCache cache, RunLengthEncoder encoder, MemByteBuffer encoded, CaptureTile tile) {
        // single-level tile : [ 0 .. 256 [
        if (tile.getSingleLevel() >= 0) {
            encoded.writeShort(tile.getSingleLevel());
            return;
        }
        // multi-level tile : cached [256]
        final int cacheId = cache.getCacheId(tile);
        if (cache.get(cacheId) != CaptureTile.MISSING) // LRU usage (!)
        {
            encoded.writeShort(256);
            encoded.writeInt(cacheId);
            return;
        }
        // multi-level tile (not-cached) [ -32768 .. 0 [
        final int mark = encoded.mark();
        encoded.writeShort(42); // dunno yet (!)
        encoder.runLengthEncode(encoded, tile.getCaptureBytes(), tile.getCaptureSize());
        encoded.writeLenAsShort(mark);
        cache.add(tile);
    }

    /**
     * 上一帧判定的帧模式(彩色/灰阶),按线程保存:解压线程长驻且每帧串行处理。
     * 用于"整帧脏瓦片全是单级瓦片"时沿用上一帧模式,避免灰阶/彩色来回切换。
     */
    private static final ThreadLocal<Boolean> LAST_FRAME_COLOR = new ThreadLocal<>();

    /**
     * 新版编码端在 reset 帧给出的权威帧模式(会话内固定,直到下一次 reset)。
     * 与 {@link #LAST_FRAME_COLOR} 的区别:后者是逐帧推断结果,前者直接来自被控端采集配置,不受单帧内容影响。
     */
    private static final ThreadLocal<Boolean> EXPLICIT_FRAME_COLOR = new ThreadLocal<>();

    public Capture decompress(TileCache cache, MemByteBuffer zipped) throws IOException {
        final MemByteBuffer unzipped = zipper.unzip(zipped);
        final DataInputStream in = new DataInputStream(new ByteArrayInputStream(unzipped.rawBuffer(), 0, unzipped.size()));
        final int cId = in.readInt();
        final int headerFlags = in.read();
        final boolean cReset = (headerFlags & 1) == 1;
        final boolean hasExplicitColor = (headerFlags & 4) != 0;
        final boolean explicitColor = (headerFlags & 2) != 0;
        if (cReset) {
            Log.debug("Clear de-compressor cache [tile:" + cId + "]");
            cache.clear();
            // 重新配置可能切换了彩色/灰阶,旧模式不再可信
            LAST_FRAME_COLOR.remove();
            EXPLICIT_FRAME_COLOR.remove();
        }
        if (hasExplicitColor) {
            EXPLICIT_FRAME_COLOR.set(explicitColor);
        }
        final int cSkipped = in.readUnsignedByte();
        final int cMerged = in.readUnsignedByte();
        final int captureWidth = in.readShort();
        final int captureHeight = in.readShort();
        final int tileWidth = in.readShort();
        final int tileHeight = in.readShort();
        final Dimension captureDimension = new Dimension(captureWidth, captureHeight);
        final Dimension tileDimension = new Dimension(tileWidth, tileHeight);
        final CaptureTile.XYWH[] xywh = CaptureTile.getXYWH(captureDimension.width, captureDimension.height, tileDimension.width, tileDimension.height);
        final CaptureTile[] dirty = new CaptureTile[xywh.length];
        // 本帧已在帧头声明的模式(新版编码端每帧都带);用于校验缓存瓦片的像素大小
        final Boolean frameExplicitColor = EXPLICIT_FRAME_COLOR.get();

        // 单级瓦片(整块同色)和缓存缺失瓦片在线上不携带像素大小,要等整帧的彩色/灰阶判定出来之后再物化,
        // 否则灰阶帧如果只脏了几个单级瓦片,会被物化成 4 字节/像素而误判成彩色帧。
        // 用两个可复用增长的原生 int 数组替代每瓦片 new int[2]/ArrayList,减少每帧小对象分配。
        int[] singleLevels = null; // pairs [tidx, value]
        int singleCount = 0;
        int[] missingCachedTiles = null;
        int missingCount = 0;
        boolean grayEvidence = false;
        boolean colorEvidence = false;

        int idx = 0;
        while (idx < dirty.length) {
            final int markerCount = in.readByte();
            if (markerCount > 0) // non-null tile(s)
            {
                if (markerCount > dirty.length - idx) {
                    throw new IOException("invalid markerCount " + markerCount + ", remaining tiles=" + (dirty.length - idx));
                }
                for (int tidx = idx; tidx < idx + markerCount; tidx++) {
                    final int value = in.readShort();
                    if (value >= 0 && value < 256) // single-level: 长度取决于模式,延迟物化
                    {
                        if (singleLevels == null) {
                            singleLevels = new int[16];
                        } else if (singleCount + 2 > singleLevels.length) {
                            singleLevels = Arrays.copyOf(singleLevels, singleLevels.length * 2);
                        }
                        singleLevels[singleCount++] = tidx;
                        singleLevels[singleCount++] = value;
                    } else if (value == 256) // multi-level (cached)
                    {
                        final CaptureTile cached = cache.get(in.readInt());
                        if (cached == CaptureTile.MISSING || !cacheTileMatchesMode(cached, frameExplicitColor)) {
                            // 缓存缺失,或缓存里的瓦片像素大小与本帧模式不一致(旧模式残留),按缺失处理
                            if (missingCachedTiles == null) {
                                missingCachedTiles = new int[8];
                            } else if (missingCount >= missingCachedTiles.length) {
                                missingCachedTiles = Arrays.copyOf(missingCachedTiles, missingCachedTiles.length * 2);
                            }
                            missingCachedTiles[missingCount++] = tidx;
                        } else {
                            dirty[tidx] = new CaptureTile(xywh[tidx], cached, false);
                            if (isGraySized(dirty[tidx])) {
                                grayEvidence = true;
                            } else {
                                colorEvidence = true;
                            }
                        }
                    } else // multi-level (not cached): 线上为负数长度,正值或绝对值越界均为损坏帧
                    {
                        if (value >= 0 || -value > 32768) {
                            throw new IOException("invalid uncached tile marker: " + value);
                        }
                        processUncached(cache, in, xywh[tidx], dirty, tidx, value, frameExplicitColor);
                        if (isGraySized(dirty[tidx])) {
                            grayEvidence = true;
                        } else {
                            colorEvidence = true;
                        }
                    }
                }
                idx += markerCount;
            } else // null tile(s)
            {
                final int skip = -markerCount + 1;
                if (skip > dirty.length - idx) {
                    throw new IOException("invalid null markerCount " + markerCount + ", remaining tiles=" + (dirty.length - idx));
                }
                idx += skip;
            }
        }

        // 帧模式判定:
        // 1) 新版编码端在帧头带权威标志(EXPLICIT_FRAME_COLOR),直接以它为准;
        // 2) 旧版编码端没有标志:普通多级瓦片/缓存瓦片的字节数给出证据(灰阶 = 宽*高,彩色 = 宽*高*4);
        // 3) 整帧都是单级瓦片(没有证据)时沿用上一帧模式。
        final Boolean explicit = EXPLICIT_FRAME_COLOR.get();
        final boolean cColor;
        if (explicit != null) {
            cColor = explicit;
        } else if (colorEvidence && !grayEvidence) {
            cColor = true;
        } else if (grayEvidence && !colorEvidence) {
            cColor = false;
        } else if (colorEvidence) {
            // 同一帧里不应混有两种像素大小,防御性按彩色处理
            cColor = true;
        } else {
            final Boolean lastColor = LAST_FRAME_COLOR.get();
            cColor = lastColor != null && lastColor;
        }
        final Boolean previousColor = LAST_FRAME_COLOR.get();
        if (previousColor != null && previousColor != cColor) {
            Log.info("画面模式切换: " + (previousColor ? "彩色" : "灰阶") + " -> " + (cColor ? "彩色" : "灰阶")
                    + " [tile:" + cId + "][reset:" + cReset + "][explicit:" + explicit + "]");
        }
        LAST_FRAME_COLOR.set(cColor);

        for (int idxSingle = 0; idxSingle < singleCount; idxSingle += 2) {
            final int tidx = singleLevels[idxSingle];
            dirty[tidx] = new CaptureTile(xywh[tidx], (byte) singleLevels[idxSingle + 1], cColor);
        }
        for (int idxMissing = 0; idxMissing < missingCount; idxMissing++) {
            final int tidx = missingCachedTiles[idxMissing];
            dirty[tidx] = new CaptureTile(xywh[tidx], CaptureTile.MISSING, cColor);
        }
        return new Capture(cId, cReset, cSkipped, cMerged, captureDimension, tileDimension, dirty, cColor);
    }

    /**
     * 解码出的瓦片是否为"1 字节/像素"的灰阶瓦片(字节数 == 宽*高)。
     */
    private static boolean isGraySized(CaptureTile tile) {
        return tile.getCaptureSize() == tile.getWidth() * tile.getHeight();
    }

    /**
     * 帧头已声明模式时,检查缓存瓦片的像素大小是否与该模式一致;
     * 未声明(旧版编码端)时不做检查,保持原有推断逻辑。
     */
    private static boolean cacheTileMatchesMode(CaptureTile cached, Boolean explicitColor) {
        if (explicitColor == null) {
            return true;
        }
        final int pixels = cached.getWidth() * cached.getHeight();
        final int expected = explicitColor ? pixels * 4 : pixels;
        return cached.getCaptureBytes() != null && cached.getCaptureSize() == expected;
    }

    private void processUncached(TileCache cache, DataInputStream in, CaptureTile.XYWH xywh, CaptureTile[] dirty, int tidx, int value, Boolean frameExplicitColor) throws IOException {
        final int expectedBytes = -value;
        final byte[] tdata = new byte[expectedBytes];
        int toffset = 0;
        while (toffset < expectedBytes) {
            final int tcount = in.read(tdata, toffset, expectedBytes - toffset);
            if (tcount < 0) {
                throw new IOException("unexpected EOF while reading tile data: expected=" + expectedBytes + ", got=" + toffset);
            }
            toffset += tcount;
        }
        final int pixels = xywh.getWidth() * xywh.getHeight();
        // 帧头已声明灰阶时按 1 字节/像素预分配,其余情况按 4 字节/像素预分配解码输出
        final MemByteBuffer out = new MemByteBuffer(pixels * (Boolean.FALSE.equals(frameExplicitColor) ? 1 : 4));
        rle.runLengthDecode(out, tdata, tdata.length);
        if (out.size() != pixels && out.size() != pixels * 4) {
            throw new IOException("invalid decoded tile size " + out.size() + ", pixels=" + pixels);
        }
        dirty[tidx] = new CaptureTile(xywh, out);
        cache.add(dirty[tidx]);
    }
}