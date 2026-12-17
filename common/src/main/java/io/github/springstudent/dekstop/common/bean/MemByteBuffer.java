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

	private MemByteBuffer(int capacity) {
		buffer = new byte[capacity];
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
	 * 接管一个已有数组并指定有效长度。{@code data.length} 可以大于 {@code count}
	 * (例如复用了容量更大的暂存数组),此时只有前 {@code count} 个字节有效。
	 */
	public MemByteBuffer(byte[] data, int count) {
		if (count < 0 || count > data.length) {
			throw new IllegalArgumentException("count out of range: " + count + " (capacity " + data.length + ")");
		}
		this.buffer = data;
		this.count = count;
	}

	public int size() {
		return count;
	}

	/**
	 * 返回内部数组本身,不拷贝。
	 * <p>
	 * 注意:返回数组的 {@code length} 可能大于 {@link #size()},只有前 {@code size()} 个字节是有效数据,
	 * 调用方必须结合 {@link #size()} 使用(例如 {@code System.arraycopy(raw, 0, dst, pos, size())})。
	 * <p>
	 * 压缩、协议编码、瓦片回填等热路径都应使用本方法,避免 {@link #getInternal()} 的整帧拷贝。
	 */
	public byte[] rawBuffer() {
		return buffer;
	}

	/**
	 * 返回有效数据的拷贝(长度为 {@link #size()})。热路径请改用 {@link #rawBuffer()}。
	 */
	public byte[] getInternal() {
		return Arrays.copyOf(buffer, count);
	}

	public int mark() {
		return count;
	}

	private void resetToMark(int mark) {
		count = mark;
	}

	/**
	 * Writes the specified byte to this output stream. The general contract for
	 * <code>write</code> is that one byte is written to the output stream. The
	 * byte to be written is the eight low-order bits of the argument
	 * <code>b</code>. The 24 high-order bits of <code>b</code> are ignored.
	 */
	@Override
	public void write(int val) {
		ensureCapacity(count + 1);
		buffer[count++] = (byte) val;
	}

	/**
	 * @see #write(int)
	 */
	private void write(int val1, int val2) {
		ensureCapacity(count + 2);
		buffer[count++] = (byte) val1;
		buffer[count++] = (byte) val2;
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
		write((val >>> 24) & 0xFF, (val >>> 16) & 0xFF);
		write((val >>> 8) & 0xFF, val & 0xFF);
	}

	/**
	 * Equivalent to the DataOutputStream version (!)
	 */
	public final void writeShort(int val) {
		write((val >>> 8) & 0xFF, val & 0xFF);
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
		for (int i = count; i < count + len; i++) {
			buffer[i] = (byte) val;
		}
		count += len;
	}

	public void arraycopy(byte[] in, int start, int len) {
		ensureCapacity(count + len);
		System.arraycopy(in, start, buffer, count, len);
		count += len;
	}

	private void ensureCapacity(int newCount) {
		if (newCount > buffer.length) {
			int newCapacity = Math.max(buffer.length << 1, newCount);
			if (newCapacity < buffer.length * 3 / 2) {
				newCapacity = buffer.length * 3 / 2;
			}
			buffer = Arrays.copyOf(buffer, newCapacity);
		}
	}
}