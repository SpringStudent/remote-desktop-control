package io.github.springstudent.dekstop.server.netty;

import io.netty.channel.Channel;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 定时采样各在线连接的 Netty 实时流量速率。
 */
@Component
public class NettyTrafficSampler {

    @Scheduled(fixedRate = 1000L)
    public void sample() {
        long now = System.currentTimeMillis();
        for (Channel channel : NettyChannelManager.getDeviceCodeChannelMap().values()) {
            NettyTrafficHandler.sample(channel, now);
        }
    }
}
