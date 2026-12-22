package io.github.springstudent.dekstop.server.netty;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.Attribute;
import io.netty.util.AttributeKey;

import java.util.concurrent.atomic.LongAdder;

/**
 * 统计每个客户端连接在 Netty 管线上的原始字节收发量。
 * 放在管线最前端(解码器之前):入站统计从 socket 读到、解码前的原始字节;
 * 出站统计编码后的 ByteBuf(编码器之后、写回 socket 之前)。
 * 不统计文件上传下载等 HTTP 通道流量。
 *
 * @author ZhouNing
 * @date 2026/12/22 16:31
 */
public class NettyTrafficHandler extends ChannelDuplexHandler {

    private static final AttributeKey<TrafficCounter> ATTR_TRAFFIC_COUNTER = AttributeKey.valueOf("trafficCounter");

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        if (msg instanceof ByteBuf) {
            getOrCreateCounter(ctx.channel()).addInbound(((ByteBuf) msg).readableBytes());
        }
        super.channelRead(ctx, msg);
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
        if (msg instanceof ByteBuf) {
            getOrCreateCounter(ctx.channel()).addOutbound(((ByteBuf) msg).readableBytes());
        }
        super.write(ctx, msg, promise);
    }

    /**
     * 通道累计接收字节数(客户端 -> 服务端)。
     */
    public static long getInboundBytes(Channel channel) {
        return channel == null ? 0L : getOrCreateCounter(channel).inbound();
    }

    /**
     * 通道累计发送字节数(服务端 -> 客户端)。
     */
    public static long getOutboundBytes(Channel channel) {
        return channel == null ? 0L : getOrCreateCounter(channel).outbound();
    }

    /**
     * 采样通道当前实时速率(字节/秒),由定时任务每秒调用一次。
     */
    public static void sample(Channel channel, long now) {
        if (channel != null && channel.isActive()) {
            getOrCreateCounter(channel).sample(now);
        }
    }

    /**
     * 通道当前实时接收速率(字节/秒,客户端 -> 服务端)。
     */
    public static long getInboundRate(Channel channel) {
        return channel == null ? 0L : getOrCreateCounter(channel).inboundRate();
    }

    /**
     * 通道当前实时发送速率(字节/秒,服务端 -> 客户端)。
     */
    public static long getOutboundRate(Channel channel) {
        return channel == null ? 0L : getOrCreateCounter(channel).outboundRate();
    }

    private static TrafficCounter getOrCreateCounter(Channel channel) {
        Attribute<TrafficCounter> attribute = channel.attr(ATTR_TRAFFIC_COUNTER);
        TrafficCounter counter = attribute.get();
        if (counter == null) {
            TrafficCounter created = new TrafficCounter();
            counter = attribute.setIfAbsent(created);
            if (counter == null) {
                counter = created;
            }
        }
        return counter;
    }

    private static final class TrafficCounter {

        private static final long MIN_SAMPLE_INTERVAL_MILLS = 250L;

        private final LongAdder inbound = new LongAdder();

        private final LongAdder outbound = new LongAdder();

        private long lastSampleTime;

        private long lastInboundTotal;

        private long lastOutboundTotal;

        private volatile long inboundRate;

        private volatile long outboundRate;

        private void addInbound(long bytes) {
            if (bytes > 0) {
                inbound.add(bytes);
            }
        }

        private void addOutbound(long bytes) {
            if (bytes > 0) {
                outbound.add(bytes);
            }
        }

        private long inbound() {
            return inbound.sum();
        }

        private long outbound() {
            return outbound.sum();
        }

        private long inboundRate() {
            return inboundRate;
        }

        private long outboundRate() {
            return outboundRate;
        }

        /**
         * 按距上次采样的时间差计算平均速率(字节/秒),采样间隔过短时跳过。
         */
        private synchronized void sample(long now) {
            long inboundTotal = inbound.sum();
            long outboundTotal = outbound.sum();
            if (lastSampleTime == 0L) {
                lastSampleTime = now;
                lastInboundTotal = inboundTotal;
                lastOutboundTotal = outboundTotal;
                return;
            }
            long elapsed = now - lastSampleTime;
            if (elapsed < MIN_SAMPLE_INTERVAL_MILLS) {
                return;
            }
            long inboundDelta = inboundTotal - lastInboundTotal;
            long outboundDelta = outboundTotal - lastOutboundTotal;
            inboundRate = inboundDelta > 0 ? inboundDelta * 1000L / elapsed : 0L;
            outboundRate = outboundDelta > 0 ? outboundDelta * 1000L / elapsed : 0L;
            lastSampleTime = now;
            lastInboundTotal = inboundTotal;
            lastOutboundTotal = outboundTotal;
        }
    }
}
