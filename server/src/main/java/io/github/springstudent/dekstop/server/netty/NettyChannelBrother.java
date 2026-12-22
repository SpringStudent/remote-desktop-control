package io.github.springstudent.dekstop.server.netty;

import cn.hutool.core.map.MapUtil;
import io.github.springstudent.dekstop.common.bean.Constants;
import io.github.springstudent.dekstop.common.command.CmdReqCapture;
import io.github.springstudent.dekstop.common.command.CmdResCapture;
import io.github.springstudent.dekstop.common.utils.NettyUtils;
import io.netty.channel.Channel;

/**
 * @author ZhouNing
 * @date 2024/12/10 14:15
 **/
public class NettyChannelBrother {
    /**
     * 控制端
     */
    private Channel controller;
    /**
     * 被控制端
     */
    private Channel controlled;
    /**
     * 本次控制会话开始时的流量基线,用于计算会话期间净增量
     */
    private final long controllerInboundBase;
    private final long controllerOutboundBase;
    private final long controlledInboundBase;
    private final long controlledOutboundBase;

    public NettyChannelBrother(Channel controller, Channel controlled) {
        this.controller = controller;
        this.controlled = controlled;
        this.controllerInboundBase = NettyTrafficHandler.getInboundBytes(controller);
        this.controllerOutboundBase = NettyTrafficHandler.getOutboundBytes(controller);
        this.controlledInboundBase = NettyTrafficHandler.getInboundBytes(controlled);
        this.controlledOutboundBase = NettyTrafficHandler.getOutboundBytes(controlled);
    }

    public void startControl() {
        // 先写 deviceCode 再写 flag,避免其它线程看到 CONTROLLER 标志时 deviceCode 仍为 null
        NettyUtils.updateControllDeviceCode(controller, NettyUtils.getDeviceCode(controlled));
        NettyUtils.updateControllFlag(controller, Constants.CONTROLLER);
        NettyUtils.updateControllDeviceCode(controlled, NettyUtils.getDeviceCode(controller));
        NettyUtils.updateControllFlag(controlled, Constants.CONTROLLED);
        controller.writeAndFlush(new CmdResCapture(CmdResCapture.START, MapUtil.getInt(NettyUtils.getCliInfo(controlled), "screenNum", 0)));
        controlled.writeAndFlush(new CmdResCapture(CmdResCapture.START_));
    }


    public void stopControl(byte stopType) {
        clearControlFlags();
        // 会话结束/解绑时恢复读取:背压期间服务器可能把被控端通道的 autoRead 置为 false,
        // 若此时控制端断开或主动停止,channelWritabilityChanged 不会再触发,
        // 不恢复的话被控端通道会永久读不到数据(心跳/新会话都无法处理)。
        if (!controller.config().isAutoRead()) {
            controller.config().setAutoRead(true);
        }
        if (!controlled.config().isAutoRead()) {
            controlled.config().setAutoRead(true);
        }
        if (controller.isActive()) {
            if (stopType == CmdReqCapture.STOP_CAPTURE_BY_CONTROLLED) {
                controller.writeAndFlush(new CmdResCapture(CmdResCapture.STOP_BYCONTROLLED));
            } else if (stopType == CmdReqCapture.STOP_CAPTURE_CHANNEL_INACTIVE) {
                controller.writeAndFlush(new CmdResCapture(CmdResCapture.STOP_CHANNELINACTIVE));
            } else {
                controller.writeAndFlush(new CmdResCapture(CmdResCapture.STOP));
            }
        }
        if (controlled.isActive()) {
            controlled.writeAndFlush(new CmdResCapture(CmdResCapture.STOP_));
        }
    }

    /**
     * 仅清理通道上的控制关系标记,不发送停止消息(用于绑定失败回滚)。
     */
    public void clearControlFlags() {
        NettyUtils.updateControllFlag(controller, null);
        NettyUtils.updateControllDeviceCode(controller, null);
        NettyUtils.updateControllFlag(controlled, null);
        NettyUtils.updateControllDeviceCode(controlled, null);
    }

    public Channel getController() {
        return controller;
    }

    public Channel getControlled() {
        return controlled;
    }

    /**
     * 本次会话期间控制端发往服务端的字节数。
     */
    public long getControllerInboundBytes() {
        return sessionDelta(NettyTrafficHandler.getInboundBytes(controller), controllerInboundBase);
    }

    /**
     * 本次会话期间服务端发往控制端的字节数(主要为画面帧)。
     */
    public long getControllerOutboundBytes() {
        return sessionDelta(NettyTrafficHandler.getOutboundBytes(controller), controllerOutboundBase);
    }

    /**
     * 本次会话期间被控端发往服务端的字节数(主要为画面帧)。
     */
    public long getControlledInboundBytes() {
        return sessionDelta(NettyTrafficHandler.getInboundBytes(controlled), controlledInboundBase);
    }

    /**
     * 本次会话期间服务端发往被控端的字节数(主要为键鼠/剪贴板指令)。
     */
    public long getControlledOutboundBytes() {
        return sessionDelta(NettyTrafficHandler.getOutboundBytes(controlled), controlledOutboundBase);
    }

    private static long sessionDelta(long current, long base) {
        long delta = current - base;
        return delta > 0 ? delta : 0L;
    }

}
