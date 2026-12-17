package io.github.springstudent.dekstop.client.squeeze;


import io.github.springstudent.dekstop.common.bean.MemByteBuffer;

public class NullRunLengthEncoder implements RunLengthEncoder {
	@Override
    public void runLengthEncode(MemByteBuffer out, byte[] capture, int captureSize) {
		out.write(capture, 0, captureSize);
	}

	@Override
    public void runLengthDecode(MemByteBuffer out, byte[] encoded, int encodedSize) {
		out.write(encoded, 0, encodedSize);
	}
}
