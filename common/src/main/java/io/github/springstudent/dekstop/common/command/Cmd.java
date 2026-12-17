package io.github.springstudent.dekstop.common.command;

import io.netty.buffer.ByteBuf;

import java.io.IOException;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * @author ZhouNing
 * @date 2024/12/11 8:57
 **/
public abstract class Cmd implements Serializable {
    /**
     * 魔数
     */
    private static final byte MAGIC_NUMBER = (byte) 100;

    public abstract CmdType getType();

    public abstract int getWireSize();

    @Override
    public abstract String toString();

    public abstract void encode(ByteBuf out) throws IOException;

    public static void encodeMagicNumber(ByteBuf out) throws IOException {
        out.writeByte(MAGIC_NUMBER);
    }

    public static void encodeWireSize(ByteBuf out,int wireSize)throws IOException{
        out.writeInt(wireSize);
    }

    public static void decodeMagicNumber(ByteBuf in) throws IOException {
        if (Cmd.MAGIC_NUMBER != in.readByte()) {
            throw new IOException("Protocol error!");
        }
    }

    public static <T extends Enum<T>> void encodeEnum(ByteBuf out, Enum<T> value) throws IOException {
        out.writeByte(value.ordinal());
    }

    public static int decodeWireSize(ByteBuf in)throws IOException{
        return in.readInt();
    }

    /**
     * 字符串按 UTF-8 字节序列编码为 [int 字节长度][字节内容],长度前缀始终为字节数。
     */
    public static void writeUtf8(ByteBuf out, String value) {
        byte[] bytes = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.writeBytes(bytes);
    }

    /**
     * 字符串在线路上的字节数(4 字节长度前缀 + UTF-8 字节内容),用于 wireSize 计算。
     */
    public static int utf8Length(String value) {
        return 4 + (value == null ? 0 : value.getBytes(StandardCharsets.UTF_8).length);
    }

    /**
     * 读取 [int 字节长度][UTF-8 字节内容],并校验长度不超过当前帧剩余可读字节。
     */
    public static String readUtf8(ByteBuf in) throws IOException {
        int length = readLength(in);
        byte[] bytes = new byte[length];
        in.readBytes(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * 读取长度字段并校验非负且不超过当前帧剩余可读字节。
     */
    public static int readLength(ByteBuf in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > in.readableBytes()) {
            throw new IOException(String.format("invalid length %d, readableBytes=%d", length, in.readableBytes()));
        }
        return length;
    }

    /**
     * 读取长度字段并校验处于 [0, max] 范围内,且不超过当前帧剩余可读字节。
     */
    public static int readLength(ByteBuf in, int max) throws IOException {
        int length = readLength(in);
        if (length > max) {
            throw new IOException(String.format("length %d exceeds limit %d", length, max));
        }
        return length;
    }

    public static <T extends Enum<T>> T decodeEnum(ByteBuf in, Class<T> enumClass) throws IOException {
        final byte ordinal = in.readByte();
        final T[] xenums = enumClass.getEnumConstants();
        return Arrays.stream(xenums)
                .filter(xenum -> xenum.ordinal() == ordinal)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown " + enumClass.getSimpleName() + " [" + ordinal + "] enum!"));
    }
}
