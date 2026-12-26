package io.github.springstudent.dekstop.server.netty;

import cn.hutool.core.map.MapUtil;
import io.github.springstudent.dekstop.common.bean.Constants;
import io.github.springstudent.dekstop.common.command.CmdReqCapture;
import io.github.springstudent.dekstop.common.command.CmdResCapture;
import io.github.springstudent.dekstop.common.utils.NettyUtils;
import io.netty.channel.Channel;

import java.util.Map;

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
     * 本次控制会话绑定建立的时间(毫秒时间戳)
     */
    private final long startedAt;

    public NettyChannelBrother(Channel controller, Channel controlled) {
        this.controller = controller;
        this.controlled = controlled;
        this.startedAt = System.currentTimeMillis();
    }

    public void startControl() {
        // 先写 deviceCode 再写 flag,避免其它线程看到 CONTROLLER 标志时 deviceCode 仍为 null
        NettyUtils.updateControllDeviceCode(controller, NettyUtils.getDeviceCode(controlled));
        NettyUtils.updateControllFlag(controller, Constants.CONTROLLER);
        NettyUtils.updateControllDeviceCode(controlled, NettyUtils.getDeviceCode(controller));
        NettyUtils.updateControllFlag(controlled, Constants.CONTROLLED);
        Map<String, Object> cliInfo = NettyUtils.getCliInfo(controlled);
        int screenNum = cliInfo == null ? 0 : MapUtil.getInt(cliInfo, "screenNum", 0);
        String osName = cliInfo == null ? "" : MapUtil.getStr(cliInfo, "osName", "");
        boolean controlledWindows = osName != null && osName.toLowerCase(java.util.Locale.ROOT).contains("win");
        controller.writeAndFlush(new CmdResCapture(CmdResCapture.START, screenNum, controlledWindows));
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

    public long getStartedAt() {
        return startedAt;
    }

    /**
     * 控制端当前实时上行速率(字节/秒,控制端 -> 服务端)。
     */
    public long getControllerInboundRate() {
        return NettyTrafficHandler.getInboundRate(controller);
    }

    /**
     * 控制端当前实时下行速率(字节/秒,服务端 -> 控制端,主要为画面帧)。
     */
    public long getControllerOutboundRate() {
        return NettyTrafficHandler.getOutboundRate(controller);
    }

    /**
     * 被控端当前实时上行速率(字节/秒,被控端 -> 服务端,主要为画面帧)。
     */
    public long getControlledInboundRate() {
        return NettyTrafficHandler.getInboundRate(controlled);
    }

    /**
     * 被控端当前实时下行速率(字节/秒,服务端 -> 被控端,主要为键鼠/剪贴板指令)。
     */
    public long getControlledOutboundRate() {
        return NettyTrafficHandler.getOutboundRate(controlled);
    }

}
