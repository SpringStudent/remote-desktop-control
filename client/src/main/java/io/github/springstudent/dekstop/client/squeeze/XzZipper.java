package io.github.springstudent.dekstop.client.squeeze;


import io.github.springstudent.dekstop.common.bean.MemByteBuffer;
import org.tukaani.xz.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;

public class XzZipper implements Zipper {

	private final FilterOptions options;

    XzZipper() {
        try {
            options = new LZMA2Options(3);
        } catch (UnsupportedOptionsException e) {
            throw new IllegalArgumentException(e);
        }
    }

    @Override
    public MemByteBuffer zip(MemByteBuffer unCompressed) throws IOException {
		// 按未压缩输入大小预估 XZ 输出,预留块头/索引开销,减少扩容拷贝
		final int estimated = unCompressed.size() + (unCompressed.size() >> 2) + 512;
		try (MemByteBuffer compressed = new MemByteBuffer(Math.max(64, estimated))) {
			try (XZOutputStream xzOutputStream = new XZOutputStream(compressed, options)) {
				xzOutputStream.write(unCompressed.rawBuffer(), 0, unCompressed.size());
				xzOutputStream.flush();
			}
			return compressed;
		}
	}

	@Override
    public MemByteBuffer unzip(MemByteBuffer compressed) throws IOException {
		try (MemByteBuffer unCompressed = new MemByteBuffer()) {
			try (XZInputStream xzInputStream = new XZInputStream(new ByteArrayInputStream(compressed.rawBuffer(), 0, compressed.size()))) {
				final byte[] buffer = new byte[4096];
				int count;
				while ((count = xzInputStream.read(buffer)) > 0) {
					unCompressed.write(buffer, 0, count);
				}
			}
			// the flush and close methods of OutputStream do nothing
			return unCompressed;
		}
	}
}
