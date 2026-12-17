package io.github.springstudent.dekstop.common.command;

import io.github.springstudent.dekstop.common.bean.CompressionMethod;
import io.github.springstudent.dekstop.common.configuration.CompressorEngineConfiguration;
import io.netty.buffer.ByteBuf;

import java.io.IOException;

/**
 * @author ZhouNing
 * @date 2024/12/12 18:05
 **/
public class CmdCompressorConf extends Cmd {

    public static final int WIRE_SIZE = 11;

    private final CompressorEngineConfiguration configuration;

    public CmdCompressorConf(CompressorEngineConfiguration configuration) {
        this.configuration = configuration;
    }

    @Override
    public CmdType getType() {
        return CmdType.CompressorConfig;
    }

    public CompressorEngineConfiguration getConfiguration() {
        return configuration;
    }

    @Override
    public int getWireSize() {
        return WIRE_SIZE;
    }

    @Override
    public void encode(ByteBuf out) throws IOException {
        encodeEnum(out, configuration.getMethod());
        out.writeByte(configuration.useCache() ? 1 : 0);
        out.writeInt(configuration.getCacheMaxSize());
        out.writeInt(configuration.getCachePurgeSize());
        out.writeByte(configuration.getCompressionLevel());
    }

    public static CmdCompressorConf decode(ByteBuf in) throws IOException {
        final CompressionMethod method = decodeEnum(in, CompressionMethod.class);
        final boolean useCase = in.readByte() == 1;
        final int maxSize = in.readInt();
        final int purgeSize = in.readInt();
        // 用当前帧内剩余字节判断旧版(10 字节,无 compressionLevel)而不是用整个缓冲区 isReadable()
        final int compressionLevel = in.readableBytes() >= 1 ? in.readByte() & 0xFF : 1;
        if (useCase && (maxSize <= 0 || purgeSize < 0 || purgeSize > maxSize)) {
            throw new IOException("invalid cache config: maxSize=" + maxSize + ", purgeSize=" + purgeSize);
        }
        if (compressionLevel < 1 || compressionLevel > 22) {
            throw new IOException("invalid compressionLevel=" + compressionLevel);
        }
        return new CmdCompressorConf(new CompressorEngineConfiguration(method, useCase, maxSize, purgeSize, compressionLevel));
    }


    public String toString() {
        return String.format("CmdCompressorConf={configuration:%s}", configuration.getMethod());
    }
}
