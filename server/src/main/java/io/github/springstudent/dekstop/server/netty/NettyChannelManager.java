package io.github.springstudent.dekstop.server.netty;


import cn.hutool.core.util.StrUtil;
import io.github.springstudent.dekstop.common.bean.Constants;
import io.github.springstudent.dekstop.common.command.CmdReqCapture;
import io.github.springstudent.dekstop.common.utils.NettyUtils;
import io.netty.channel.Channel;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * @author ZhouNing
 * @date 2024/12/12 9:18
 **/
public class NettyChannelManager {

    private static Map<String, Channel> deviceCodeChannelMap = new ConcurrentHashMap<>(32);

    private static Map<String, NettyChannelBrother> channelBrotherMap = new ConcurrentHashMap<>(32);

    public static void addChannel(String deviceCode, Channel channel) {
        deviceCodeChannelMap.put(deviceCode, channel);
    }

    /**
     * 按客户端上报的持久化 deviceCode 注册连接。
     *
     * @return 同码下先前已存在的 channel(可能为 null),由调用方决定是否顶替/关闭
     */
    public static synchronized Channel registerChannel(String deviceCode, Channel channel) {
        return deviceCodeChannelMap.put(deviceCode, channel);
    }

    public static Channel getChannel(String deviceCode) {
        return deviceCodeChannelMap.get(deviceCode);
    }

    public static synchronized void removeChannelAndBrother(Channel channel) {
        if (channel == null) {
            return;
        }
        String deviceCode = NettyUtils.getDeviceCode(channel);
        // 只有映射仍指向本 channel 时才移除:同码设备重连后可能已把映射换到新 channel,
        // 若无条件按 code 删除会把新连接误删。
        if (deviceCode != null) {
            deviceCodeChannelMap.remove(deviceCode, channel);
        }
        String controllFlag = NettyUtils.getControllFlag(channel);
        if (StrUtil.isNotEmpty(controllFlag)) {
            NettyChannelBrother channelBrother = null;
            if (Constants.CONTROLLED.equals(controllFlag)) {
                if (deviceCode != null) {
                    channelBrother = channelBrotherMap.get(deviceCode);
                    if (channelBrother != null && channelBrother.getControlled() == channel) {
                        channelBrotherMap.remove(deviceCode, channelBrother);
                    } else {
                        channelBrother = null;
                    }
                }
            } else if (Constants.CONTROLLER.equals(controllFlag)) {
                String controlledCode = NettyUtils.getControllDeviceCode(channel);
                if (controlledCode != null) {
                    channelBrother = channelBrotherMap.get(controlledCode);
                    if (channelBrother != null && channelBrother.getController() == channel) {
                        channelBrotherMap.remove(controlledCode, channelBrother);
                    } else {
                        channelBrother = null;
                    }
                }
            }
            if (channelBrother != null) {
                channelBrother.stopControl(CmdReqCapture.STOP_CAPTURE_CHANNEL_INACTIVE);
            }
        }
    }

    /**
     * 原子检查并绑定控制关系:先占位 Map 再发送 START/START_,避免客户端响应先于 Map 写入到达;
     * 任一通道已有控制关系、设备码缺失或同被控端已存在会话时返回 false。
     */
    public static synchronized boolean tryBindChannelBrother(Channel controller, Channel controlled) {
        if (controller == null || controlled == null || !controller.isActive() || !controlled.isActive()) {
            return false;
        }
        String controllerCode = NettyUtils.getDeviceCode(controller);
        String controlledCode = NettyUtils.getDeviceCode(controlled);
        if (StrUtil.isEmpty(controllerCode) || StrUtil.isEmpty(controlledCode)) {
            return false;
        }
        if (StrUtil.isNotEmpty(NettyUtils.getControllFlag(controller)) || StrUtil.isNotEmpty(NettyUtils.getControllFlag(controlled))) {
            return false;
        }
        if (channelBrotherMap.containsKey(controlledCode)) {
            return false;
        }
        NettyChannelBrother channelBrother = new NettyChannelBrother(controller, controlled);
        channelBrotherMap.put(controlledCode, channelBrother);
        try {
            channelBrother.startControl();
        } catch (RuntimeException e) {
            channelBrotherMap.remove(controlledCode, channelBrother);
            channelBrother.clearControlFlags();
            throw e;
        }
        return true;
    }

    public static synchronized NettyChannelBrother unbindChannelBrother(byte stopType, Channel controlled) {
        if (controlled == null) {
            return null;
        }
        String deviceCode = NettyUtils.getDeviceCode(controlled);
        if (StrUtil.isEmpty(deviceCode)) {
            return null;
        }
        NettyChannelBrother channelBrother = channelBrotherMap.get(deviceCode);
        if (channelBrother == null || channelBrother.getControlled() != controlled) {
            return null;
        }
        channelBrotherMap.remove(deviceCode, channelBrother);
        channelBrother.stopControl(stopType);
        return channelBrother;
    }

    /**
     * 按被控端设备码原子解绑控制关系并通知双方停止会话。
     *
     * @return 实际解绑并发送了停止消息时返回 true
     */
    public static synchronized boolean unbindChannelBrother(byte stopType, String controlledCode) {
        if (StrUtil.isEmpty(controlledCode)) {
            return false;
        }
        NettyChannelBrother channelBrother = channelBrotherMap.get(controlledCode);
        if (channelBrother == null) {
            return false;
        }
        if (!channelBrotherMap.remove(controlledCode, channelBrother)) {
            return false;
        }
        channelBrother.stopControl(stopType);
        return true;
    }

    public static Channel getControllerChannel(Channel controlled) {
        String deviceCode = NettyUtils.getDeviceCode(controlled);
        if (StrUtil.isEmpty(deviceCode)) {
            return null;
        }
        NettyChannelBrother channelBrother = channelBrotherMap.get(deviceCode);
        if (channelBrother != null) {
            return channelBrother.getController();
        }
        return null;
    }

    public static Channel getControlledChannel(Channel controller) {
        String controlledCode = NettyUtils.getControllDeviceCode(controller);
        if (controlledCode == null) {
            return null;
        }
        NettyChannelBrother channelBrother = channelBrotherMap.get(controlledCode);
        if (channelBrother != null) {
            return channelBrother.getControlled();
        }
        return null;
    }

    public static Map<String, Channel> getDeviceCodeChannelMap() {
        return deviceCodeChannelMap;
    }

    public static Map<String, NettyChannelBrother> getChannelBrotherMap() {
        return channelBrotherMap;
    }

}
