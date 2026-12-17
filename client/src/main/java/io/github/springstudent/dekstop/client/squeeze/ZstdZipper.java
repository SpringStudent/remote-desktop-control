package io.github.springstudent.dekstop.client.squeeze;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdCompressCtx;
import com.github.luben.zstd.ZstdDecompressCtx;
import com.github.luben.zstd.ZstdException;
import io.github.springstudent.dekstop.common.bean.Constants;
import io.github.springstudent.dekstop.common.bean.MemByteBuffer;

import java.io.IOException;
import java.util.Arrays;

/**
 * Zstd compressor with configurable compression level.
 * <p>
 * Level 1  = fastest, ~80% compression ratio  — ideal for real-time screen capture over LAN
 * Level 3  = default, good balance
 * Level 19 = maximum compression, very slow   — only useful for low-bandwidth WAN
 * Level -1..-5 = negative levels, faster than level 1 with a slightly lower ratio —
 *                used adaptively for high-dynamic frames (scrolling/video/game).
 * <p>
 * 实现要点:
 * <ul>
 *   <li>不再每帧 new ZstdOutputStream/ZstdInputStream,改用 zstd-jni 的 ctx API,
 *       ctx 按线程复用(ZstdCompressCtx/ZstdDecompressCtx 非线程安全,不能跨线程共享);</li>
 *   <li>压缩输出写入每线程复用的暂存数组,再把压缩结果拷成精确大小的数组返回,
 *       避免每帧按 compressBound(源大小) 分配 8MB 级大数组;</li>
 *   <li>解压按帧头携带的原始长度一次性精确分配,不再 4KB 循环读 + 翻倍扩容;</li>
 *   <li>全程使用 {@link MemByteBuffer#rawBuffer()} + size(),不再做整帧拷贝。</li>
 * </ul>
 *
 * @author ZhouNing
 * @date 2025/2/19 10:02
 **/
public class ZstdZipper implements Zipper {

    /**
     * 允许的帧大小上限(压缩与解压两侧都校验),防止损坏/恶意帧头触发超大数组分配。
     * 1080p 全屏彩色一帧编码后约 8.3MB,64MB 足够覆盖多屏/更高分辨率。
     */
    private static final long MAX_FRAME_SIZE = 64L * 1024 * 1024;

    /**
     * 每线程复用的压缩输出暂存区。压缩结果会再拷成精确大小的数组交给调用方,
     * 所以暂存区可以被下一帧安全覆盖。
     */
    private static final ThreadLocal<byte[]> COMPRESS_SCRATCH = ThreadLocal.withInitial(() -> new byte[64 * 1024]);

    private final int compressionLevel;

    /**
     * 压缩 ctx:每个压缩线程各持有一个,生命周期跟随线程(CompressorEngine 线程长驻)。
     */
    private final ThreadLocal<ZstdCompressCtx> compressCtx;

    /**
     * 解压 ctx:每个解压线程各持有一个。
     */
    private final ThreadLocal<ZstdDecompressCtx> decompressCtx;

    public ZstdZipper() {
        this(Constants.DEFAULT_ZSTD_COMPRESSION_LEVEL);
    }

    public ZstdZipper(int compressionLevel) {
        if (compressionLevel < Zstd.minCompressionLevel() || compressionLevel > Zstd.maxCompressionLevel()) {
            throw new IllegalArgumentException("Zstd compression level must be "
                    + Zstd.minCompressionLevel() + ".." + Zstd.maxCompressionLevel() + ", got: " + compressionLevel);
        }
        this.compressionLevel = compressionLevel;
        this.compressCtx = ThreadLocal.withInitial(() -> new ZstdCompressCtx().setLevel(compressionLevel));
        this.decompressCtx = ThreadLocal.withInitial(ZstdDecompressCtx::new);
    }

    public int getCompressionLevel() {
        return compressionLevel;
    }

    @Override
    public MemByteBuffer zip(MemByteBuffer unzipped) throws IOException {
        final int srcSize = unzipped.size();
        final byte[] src = unzipped.rawBuffer();
        final long bound = Zstd.compressBound(srcSize);
        if (bound > MAX_FRAME_SIZE) {
            throw new IOException("Zstd source too large: " + srcSize);
        }
        byte[] scratch = COMPRESS_SCRATCH.get();
        if (scratch.length < bound) {
            scratch = new byte[(int) bound];
            COMPRESS_SCRATCH.set(scratch);
        }
        final int compressedSize;
        try {
            compressedSize = compressCtx.get().compressByteArray(scratch, 0, scratch.length, src, 0, srcSize);
        } catch (ZstdException e) {
            throw new IOException("Zstd compress failed: " + e.getMessage(), e);
        }
        // 拷贝成精确大小:返回的 buffer 会随 CmdCapture 在管线中存活,不能引用会被下一帧覆盖的暂存区
        return new MemByteBuffer(Arrays.copyOf(scratch, compressedSize));
    }

    @Override
    public MemByteBuffer unzip(MemByteBuffer zipped) throws IOException {
        final byte[] src = zipped.rawBuffer();
        final int srcSize = zipped.size();
        if (srcSize == 0) {
            return new MemByteBuffer();
        }
        final ZstdDecompressCtx ctx = decompressCtx.get();
        final long frameSize = Zstd.getFrameContentSize(src, 0, srcSize);
        if (frameSize >= 0) {
            if (frameSize > MAX_FRAME_SIZE) {
                throw new IOException("Zstd frame too large: " + frameSize);
            }
            final byte[] dst = new byte[(int) frameSize];
            try {
                final int size = ctx.decompressByteArray(dst, 0, dst.length, src, 0, srcSize);
                return size == dst.length ? new MemByteBuffer(dst) : new MemByteBuffer(dst, size);
            } catch (ZstdException e) {
                throw new IOException("Zstd decompress failed: " + e.getMessage(), e);
            }
        }
        // 帧头未携带原始长度(例如第三方压缩或旧数据):按内容大小逐步扩容
        long capacity = Math.max(4096L, (long) srcSize * 4);
        while (capacity <= MAX_FRAME_SIZE) {
            final byte[] dst = new byte[(int) capacity];
            try {
                final int size = ctx.decompressByteArray(dst, 0, dst.length, src, 0, srcSize);
                return size == dst.length ? new MemByteBuffer(dst) : new MemByteBuffer(dst, size);
            } catch (ZstdException e) {
                if (e.getErrorCode() != Zstd.errDstSizeTooSmall()) {
                    throw new IOException("Zstd decompress failed: " + e.getMessage(), e);
                }
                capacity <<= 1;
            }
        }
        throw new IOException("Zstd decompress failed: frame too large");
    }
}
