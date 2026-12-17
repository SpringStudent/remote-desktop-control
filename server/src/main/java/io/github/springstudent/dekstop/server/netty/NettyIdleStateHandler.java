package io.github.springstudent.dekstop.server.netty;

import io.github.springstudent.dekstop.common.bean.Constants;
import io.github.springstudent.dekstop.common.utils.NettyUtils;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.handler.timeout.IdleStateHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * @author ZhouNing
 * @date 2024/12/11 16:49
 **/
public class NettyIdleStateHandler extends IdleStateHandler {

    private static final Logger log = LoggerFactory.getLogger(NettyIdleStateHandler.class);

    public NettyIdleStateHandler() {
        super(Constants.HEARTBEAT_DURATION_SECONDS + 1, 0, 0);
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) throws Exception {
        // 连接建立即写入读时间锚点:之后 readerTime 永不为 null,空连接同样能被超时回收。
        // 否则"连上后从未发过消息"的连接会永久驻留(SO_KEEPALIVE 2 小时级才生效),
        // 慢滴攻击(声明大帧后慢慢喂字节)也不会触发 channelRead0,一样打不到时间戳。
        NettyUtils.updateReaderTime(ctx.channel(), System.currentTimeMillis());
        super.channelActive(ctx);
    }

    @Override
    protected void channelIdle(ChannelHandlerContext ctx, IdleStateEvent evt) throws Exception {
        if (!ctx.channel().config().isAutoRead()) {
            // 施加背压期间(见 NettyServerHandler)我们主动停止读取该通道,心跳和画面都到不了,
            // 此时读空闲是预期的,不能据此判定客户端掉线。
            return;
        }
        Long lastReadTime = NettyUtils.getReaderTime(ctx.channel());
        if (lastReadTime != null && System.currentTimeMillis() - lastReadTime > Constants.CLIENT_SESSION_TIMEOUT_MILLS) {
            log.warn("server close channel,client heartbeat timeout");
            ctx.channel().close();
        }
        super.userEventTriggered(ctx, evt);
    }

}

