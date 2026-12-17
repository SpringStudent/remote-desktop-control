package io.github.springstudent.dekstop.common.bean;

import java.io.OutputStream;
import java.util.Arrays;

/**
 * A mixed between a byte buffer and a byte stream ...
 */
public class MemByteBuffer extends OutputStream {
	private static final int DEFAULT_INITIAL_CAPACITY = 32;

	private byte[] buffer;
	private int count;

	public MemByteBuffer() {
		this(DEFAULT_INITIAL_CAPACITY);
	}

	/**
	 * 按预估大小预分配缓冲区,避免写入过程中反复 Arrays.copyOf 扩容。
	 */
	public MemByteBuffer(int initialCapacity) {
		buffer = new byte[Math.max(0, initialCapacity)];
	}

	/**
	 * @param data
	 *            the newly created buffer is adopting that byte array (!)
	 */
	public MemByteBuffer(byte[] data) {
		buffer = data;
		count = data.length;
	}

	/**
	 * 采用指定的底层数组并限定有效长度(不拷贝)。
	 */
	public MemByteBuffer(byte[] data, int size) {
		if (size < 0 || size > data.length) {
			throw new IllegalArgumentException("invalid size=" + size + ", arrayLength=" + data.length);
		}
		buffer = data;
		count = size;
	}

	public int size() {
		return count;
	}

	/**
	 * 返回内部数组本身,不拷贝。
	 * <p>
	 * 注意:返回数组的 length 可能大于 {@link #size()},只有前 size() 个字节是有效数据,
	 * 调用方必须结合 size() 使用。
	 */
	public byte[] rawBuffer() {
		return buffer;
	}

	public int mark() {
		return count;
	}

	private void resetToMark(int mark) {
		count = mark;
	}

	/**
	 * Writes the specified byte to this output stream. The general contract for
	 * <code>write</code> is that it writes one byte. The 24 high-order bits are ignored.
	 */
	@Override
	public void write(int val) {
		ensureCapacity(count + 1);
		buffer[count++] = (byte) val;
	}

	@Override
	public void write(byte[] buffer) {
		write(buffer, 0, buffer.length);
	}

	@Override
	public void write(byte[] buffer, int off, int len) {
		if (len == 0) {
			return;
		}
		ensureCapacity(count + len);
		System.arraycopy(buffer, off, this.buffer, count, len);
		count += len;
	}

	/**
	 * Equivalent to the DataOutputStream version (!)
	 */
	public final void writeInt(int val) {
		ensureCapacity(count + 4);
		buffer[count++] = (byte) (val >>> 24);
		buffer[count++] = (byte) (val >>> 16);
		buffer[count++] = (byte) (val >>> 8);
		buffer[count++] = (byte) val;
	}

	/**
	 * Equivalent to the DataOutputStream version (!)
	 */
	public final void writeShort(int val) {
		ensureCapacity(count + 2);
		buffer[count++] = (byte) (val >>> 8);
		buffer[count++] = (byte) val;
	}

	public void writeLenAsShort(int mark) {
		final int end = mark();
		final int len = end - mark - 2; // -2: the len (as short) itself (!)
		resetToMark(mark);
		writeShort(-len);
		resetToMark(end);
	}

	public void fill(int len, int val) {
		ensureCapacity(count + len);
		final byte b = (byte) val;
		for (int i = count; i < count + len; i++) {
			buffer[i] = b;
		}
		count += len;
	}

	public void arraycopy(byte[] in, int start, int len) {
		ensureCapacity(count + len);
		System.arraycopy(in, start, buffer, count, len);
		count += len;
	}

	/**
	 * 确保底层数组至少能容纳 minCapacity 个字节(扩容策略为翻倍)。
	 */
	public void ensureCapacity(int minCapacity) {
		if (minCapacity > buffer.length) {
			int newCapacity = Math.max(buffer.length << 1, minCapacity);
			if (newCapacity < 0) {
				newCapacity = minCapacity;
			}
			buffer = Arrays.copyOf(buffer, newCapacity);
		}
	}
}
