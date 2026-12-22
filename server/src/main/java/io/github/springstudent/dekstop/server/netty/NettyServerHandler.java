package io.github.springstudent.dekstop.server.netty;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.RandomUtil;
import cn.hutool.core.util.StrUtil;
import io.github.springstudent.dekstop.common.bean.Constants;
import io.github.springstudent.dekstop.common.command.*;
import io.github.springstudent.dekstop.common.utils.EmptyUtils;
import io.github.springstudent.dekstop.common.utils.NettyUtils;
import io.netty.channel.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;

/**
 * @author ZhouNing
 * @date 2024/12/10 20:43
 **/
@ChannelHandler.Sharable
public class NettyServerHandler extends SimpleChannelInboundHandler<Cmd> {

    /**
     * logger
     */
    private static final Logger log = LoggerFactory.getLogger(NettyServerHandler.class);

    @SuppressWarnings("unchecked")
    @Override
    protected void channelRead0(ChannelHandlerContext ctx, Cmd cmd) throws Exception {
        if (cmd == null) {
            return;
        }
        // 每帧画面、每次鼠标移动都会走到这里,用 info 级别打日志等于在 Netty 事件循环上
        // 逐帧同步写终端 + 写磁盘,会引入明显抖动;且 toString 含密码,只记录类型。
        if (log.isDebugEnabled()) {
            log.debug("server received cmd ={}", cmd.getType());
        }
        NettyUtils.updateReaderTime(ctx.channel(), System.currentTimeMillis());
        switch (cmd.getType()) {
            case ChangePwd: {
                CmdChangePwd cmdChangePwd = (CmdChangePwd) cmd;
                Map<String, Object> map = new HashMap();
                map.put("password", cmdChangePwd.getPassword());
                NettyUtils.updateCliInfo(ctx.channel(), map);
                break;
            }
            case ReqCliInfo: {
                // 注册设备:采纳客户端上报的持久化 deviceCode/password(新客户端),
                // 否则回退为服务端随机生成(兼容未携带持久化身份的老客户端)。
                CmdReqCliInfo cmdReqCliInfo = (CmdReqCliInfo) cmd;
                String deviceCode = cmdReqCliInfo.getDeviceCode();
                String password = cmdReqCliInfo.getPassword();
                if (!StrUtil.isNotEmpty(deviceCode)) {
                    deviceCode = RandomUtil.randomString(8);
                    while (NettyChannelManager.getChannel(deviceCode) != null) {
                        deviceCode = RandomUtil.randomString(8);
                    }
                    password = RandomUtil.randomString(6);
                } else if (!StrUtil.isNotEmpty(password)) {
                    password = RandomUtil.randomString(6);
                }
                NettyUtils.updateDeviceCode(ctx.channel(), deviceCode);
                Map<String, Object> cliInfo = new HashMap<>(BeanUtil.beanToMap(cmdReqCliInfo));
                cliInfo.put("password", password);
                cliInfo.put("deviceCode", deviceCode);
                NettyUtils.updateCliInfo(ctx.channel(), cliInfo);
                Channel displaced = NettyChannelManager.registerChannel(deviceCode, ctx.channel());
                if (displaced != null && displaced != ctx.channel() && displaced.isActive()) {
                    // 同码设备重连:顶替旧连接(触发其 channelInactive 清理,含中控关系)
                    log.warn("deviceCode {} already online,displace old channel {}", deviceCode, displaced.remoteAddress());
                    displaced.close();
                }
                ctx.channel().writeAndFlush(new CmdResCliInfo(deviceCode, password));
                break;
            }
            case ReqPing:
                ctx.writeAndFlush(new CmdResPong()).addListeners((ChannelFutureListener) future -> {
                    if (!future.isSuccess()) {
                        log.error("send pong error,close Channel");
                        future.channel().close();
                    }
                });
                break;
            case ReqOpen: {
                CmdReqOpen cmdReqOpen = (CmdReqOpen) cmd;
                Channel controlledChannel = NettyChannelManager.getChannel(cmdReqOpen.getDeviceCode());
                if (controlledChannel == null) {
                    ctx.channel().writeAndFlush(new CmdResOpen(CmdResOpen.OFFLINE));
                } else if (StrUtil.isEmpty(NettyUtils.getControllFlag(ctx.channel())) && StrUtil.isEmpty(NettyUtils.getControllFlag(controlledChannel))) {
                    ctx.channel().writeAndFlush(new CmdResOpen(CmdResOpen.OK));
                } else {
                    ctx.channel().writeAndFlush(new CmdResOpen(CmdResOpen.CONTROL));
                }
                break;
            }
            case ReqCapture: {
                CmdReqCapture cmdReqCapture = (CmdReqCapture) cmd;
                Channel controlledChannel = NettyChannelManager.getChannel(cmdReqCapture.getDeviceCode());
                if (cmdReqCapture.getCaputureOp() == CmdReqCapture.START_CAPTURE) {
                    //被控制端没有与服务端建立连接，提示"被控制端不在线"
                    if (controlledChannel == null) {
                        ctx.channel().writeAndFlush(new CmdResCapture(CmdResCapture.OFFLINE));
                    } else if (StrUtil.isEmpty(NettyUtils.getControllFlag(ctx.channel())) && StrUtil.isEmpty(NettyUtils.getControllFlag(controlledChannel))) {
                        if (EmptyUtils.isEmpty(cmdReqCapture.getPassword()) || !cmdReqCapture.getPassword().equals(NettyUtils.getCliInfo(controlledChannel).get("password").toString())) {
                            ctx.channel().writeAndFlush(new CmdResCapture(CmdResCapture.PWDERROR));
                        } else if (!NettyChannelManager.tryBindChannelBrother(ctx.channel(), controlledChannel)) {
                            // 检查与绑定之间可能被并发会话抢占,以管理器内原子结果为准
                            ctx.channel().writeAndFlush(new CmdResCapture(CmdResCapture.CONTROL));
                        }
                    } else {
                        //控制端正在被控制发起其他远程控制，提示“请先断开其他远程控制中的连接”
                        ctx.channel().writeAndFlush(new CmdResCapture(CmdResCapture.CONTROL));
                    }
                } else if (controlledChannel != null) {
                    if (cmdReqCapture.getCaputureOp() == CmdReqCapture.STOP_CAPTURE) {
                        NettyChannelManager.unbindChannelBrother(CmdReqCapture.STOP_CAPTURE, controlledChannel);
                    } else if (cmdReqCapture.getCaputureOp() == CmdReqCapture.STOP_CAPTURE_BY_CONTROLLED) {
                        NettyChannelManager.unbindChannelBrother(CmdReqCapture.STOP_CAPTURE_BY_CONTROLLED, controlledChannel);
                    }
                } else {
                    ctx.channel().writeAndFlush(new CmdResCapture(CmdResCapture.STOP));
                }
                break;
            }
            case Capture: {
                Channel controllerChannel = NettyChannelManager.getControllerChannel(ctx.channel());
                if (controllerChannel == null) {
                    ctx.channel().writeAndFlush(new CmdResCapture(CmdResCapture.STOP_));
                } else {
                    // 画面帧不能丢:每帧只携带"自上一帧以来变化的 tile",丢掉一帧,那些 tile
                    // 永远补不回来(被控端不会重复发送没有再次变化的 tile),表现为永久花屏。
                    // 所以这里不丢帧,而是施加背压:控制端写缓冲积压超过水位线时,停止读取被控端,
                    // TCP 接收窗口随之关闭 → 被控端 socket 写满 → 被控端暂停采集,把帧率降到
                    // 链路能承受的水平。控制端有积压、被控端还在以固定帧率采集的这段时间里,
                    // 服务器内存里堆积的旧帧正是"画面越来越滞后"的来源。
                    if (!controllerChannel.isWritable() && ctx.channel().config().isAutoRead()) {
                        log.info("controller channel congested, pause reading from {}", ctx.channel().remoteAddress());
                        ctx.channel().config().setAutoRead(false);
                        // 暂停与恢复分属两个 EventLoop:若控制端恰在暂停前恢复可写,恢复回调会因 autoRead
                        // 仍为 true 而跳过,必须在这里复查一次,否则被控端通道将永久停在 autoRead=false。
                        if (controllerChannel.isWritable()) {
                            log.info("controller channel already drained after pause, resume reading from {}", ctx.channel().remoteAddress());
                            ctx.channel().config().setAutoRead(true);
                        }
                    }
                    controllerChannel.writeAndFlush(cmd);
                }
                break;
            }
            case ResRemoteClipboard:
            case P2POffer: {
                Channel controllerChannel = NettyChannelManager.getControllerChannel(ctx.channel());
                if (controllerChannel != null) {
                    controllerChannel.writeAndFlush(cmd);
                } else {
                    ctx.channel().writeAndFlush(new CmdResCapture(CmdResCapture.STOP_));
                }
                break;
            }
            case CaptureConfig:
            case CompressorConfig:
            case KeyControl:
            case MouseControl:
            case ReqRemoteClipboard:
            case SelectScreen:
            case P2PAnswer: {
                if (StrUtil.isNotEmpty(NettyUtils.getControllFlag(ctx.channel()))) {
                    Channel controlledChannel = NettyChannelManager.getControlledChannel(ctx.channel());
                    if (controlledChannel != null) {
                        controlledChannel.writeAndFlush(cmd);
                    }
                }
                break;
            }
            case ClipboardText:
            case ClipboardTransfer: {
                String controllDeviceCode = NettyUtils.getControllDeviceCode(ctx.channel());
                if (StrUtil.isNotEmpty(controllDeviceCode)) {
                    Channel destChannel = NettyChannelManager.getChannel(controllDeviceCode);
                    if (destChannel != null) {
                        destChannel.writeAndFlush(cmd);
                    }
                }
                break;
            }
            default:
                break;
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        NettyChannelManager.removeChannelAndBrother(ctx.channel());
        super.channelInactive(ctx);
    }

    /**
     * 控制端通道重新可写(积压已消化)时恢复读取被控端,解除 {@link #channelRead0} 中施加的背压。
     */
    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) throws Exception {
        // 只处理控制端通道:被控端通道的 controllDeviceCode 为 null,
        // 直接查 NettyChannelManager 会因 ConcurrentHashMap 不接受 null key 抛 NPE。
        if (ctx.channel().isWritable() && Constants.CONTROLLER.equals(NettyUtils.getControllFlag(ctx.channel()))) {
            Channel controlledChannel = NettyChannelManager.getControlledChannel(ctx.channel());
            if (controlledChannel != null && !controlledChannel.config().isAutoRead()) {
                log.info("controller channel drained, resume reading from {}", controlledChannel.remoteAddress());
                controlledChannel.config().setAutoRead(true);
            }
        }
        super.channelWritabilityChanged(ctx);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) throws Exception {
        log.info(cause.getMessage());
        ctx.close();
    }

}

