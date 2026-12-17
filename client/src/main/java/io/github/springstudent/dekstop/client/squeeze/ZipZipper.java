package io.github.springstudent.dekstop.client.squeeze;


import io.github.springstudent.dekstop.common.bean.MemByteBuffer;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public class ZipZipper implements Zipper {

	@Override
    public MemByteBuffer zip(MemByteBuffer unzipped) throws IOException {
		// 按未压缩输入大小预估 ZIP 输出(条目头/尾 + deflate 轻微膨胀余量)
		final int estimated = unzipped.size() + (unzipped.size() >> 4) + 128;
		final MemByteBuffer zipped = new MemByteBuffer(Math.max(64, estimated));
		try (OutputStream zip = createZipOutputStream(zipped)) {
			zip.write(unzipped.rawBuffer(), 0, unzipped.size());
			zip.flush();
		}
		return zipped;
	}

	private static OutputStream createZipOutputStream(MemByteBuffer zipped) throws IOException {
		final ZipOutputStream zip = new ZipOutputStream(zipped);
		zip.putNextEntry(new ZipEntry("dirty-tiles"));
		return zip;
	}

	@Override
    public MemByteBuffer unzip(MemByteBuffer zipped) throws IOException {
		try (final MemByteBuffer unzipped = new MemByteBuffer()) {
			try (InputStream unzip = createZipInputStream(zipped)) {
				final byte[] buffer = new byte[4096];
				int count;
				while ((count = unzip.read(buffer)) > 0) {
					unzipped.write(buffer, 0, count);
				}
			}
			return unzipped;
		}
	}

	private static InputStream createZipInputStream(MemByteBuffer zipped) throws IOException {
		final ZipInputStream unzip = new ZipInputStream(new ByteArrayInputStream(zipped.rawBuffer(), 0, zipped.size()));
		unzip.getNextEntry();
		return unzip;
	}
}
