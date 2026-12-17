package io.github.springstudent.dekstop.client.netty;

import io.github.springstudent.dekstop.client.RemoteClient;
import io.github.springstudent.dekstop.client.utils.ScreenUtilities;
import io.github.springstudent.dekstop.common.command.Cmd;
import io.github.springstudent.dekstop.common.command.CmdReqCliInfo;
import io.github.springstudent.dekstop.common.log.Log;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;

/**
 * @author ZhouNing
 * @date 2024/12/11 13:17
 **/
public class RemoteChannelHandler extends SimpleChannelInboundHandler<Cmd> {

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, Cmd cmd) throws Exception {
        try {
            RemoteClient.getRemoteClient().handleCmd(ctx, cmd);
        } catch (Exception e) {
            Log.error("client channelRead0 error", e);
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        RemoteClient.getRemoteClient().stopClient();
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) throws Exception {
        RemoteClient.getRemoteClient().setChannel(ctx.channel());
        // 带上本机持久化的 deviceCode/password,由服务端注册为该连接身份(重连/重启后保持稳定)
        RemoteClient remoteClient = RemoteClient.getRemoteClient();
        ctx.channel().writeAndFlush(new CmdReqCliInfo(ScreenUtilities.getNumberOfScreens(), System.getProperty("os.name"),
                remoteClient.getDeviceCode(), remoteClient.getPassword()));
    }


    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) throws Exception {
        // 解码/协议异常后缓冲区已不可信,必须关闭通道并交给重连逻辑恢复,否则连接永久失步。
        Log.error("client exceptionCaught error", cause);
        ctx.close();
    }

}
