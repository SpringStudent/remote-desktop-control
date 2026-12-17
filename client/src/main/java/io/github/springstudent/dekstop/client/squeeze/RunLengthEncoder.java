package io.github.springstudent.dekstop.client.squeeze;

import io.github.springstudent.dekstop.common.bean.MemByteBuffer;

interface RunLengthEncoder {
	void runLengthEncode(MemByteBuffer out, byte[] capture, int captureSize);

	void runLengthDecode(MemByteBuffer out, byte[] encoded, int encodedSize);

}
