package io.github.springstudent.dekstop.server.web.controller;

import cn.hutool.core.util.StrUtil;
import io.github.springstudent.dekstop.common.bean.Constants;
import io.github.springstudent.dekstop.common.command.CmdReqCapture;
import io.github.springstudent.dekstop.common.utils.NettyUtils;
import io.github.springstudent.dekstop.server.netty.NettyChannelBrother;
import io.github.springstudent.dekstop.server.netty.NettyChannelManager;
import io.github.springstudent.dekstop.server.netty.NettyTrafficHandler;
import io.github.springstudent.dekstop.server.web.pojo.ControlRelationView;
import io.github.springstudent.dekstop.server.web.pojo.DeviceView;
import io.github.springstudent.dekstop.server.web.pojo.OverviewView;
import io.netty.channel.Channel;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * @author tanpenggood
 * @date 2025/05/25 8:46
 **/
@RestController
@RequestMapping("/web")
public class WebController {

    /**
     * 在线设备与控制关系快照。返回纯数据对象,避免直接序列化 Netty Channel。
     */
    @GetMapping("/info")
    public ResponseEntity<OverviewView> info() {
        OverviewView overview = new OverviewView();
        // 与 NettyChannelManager 的绑定/解绑/断线清理共用同一把锁,保证设备角色与关系快照一致
        synchronized (NettyChannelManager.class) {
            Map<String, String> controlledToController = new HashMap<>();
            Map<String, String> controllerToControlled = new HashMap<>();
            for (NettyChannelBrother channelBrother : NettyChannelManager.getChannelBrotherMap().values()) {
                if (channelBrother == null) {
                    continue;
                }
                Channel controller = channelBrother.getController();
                Channel controlled = channelBrother.getControlled();
                if (!isActive(controller) || !isActive(controlled)) {
                    continue;
                }
                String controllerCode = NettyUtils.getDeviceCode(controller);
                String controlledCode = NettyUtils.getDeviceCode(controlled);
                if (StrUtil.isEmpty(controllerCode) || StrUtil.isEmpty(controlledCode)) {
                    continue;
                }
                ControlRelationView relation = new ControlRelationView();
                relation.setControllerCode(controllerCode);
                relation.setControllerIp(resolveIp(controller));
                relation.setControllerOsName(cliString(controller, "osName"));
                relation.setControllerScreenNum(cliScreenNum(controller));
                relation.setControlledCode(controlledCode);
                relation.setControlledIp(resolveIp(controlled));
                relation.setControlledOsName(cliString(controlled, "osName"));
                relation.setControlledScreenNum(cliScreenNum(controlled));
                relation.setStartedAt(channelBrother.getStartedAt());
                relation.setControllerInboundRate(channelBrother.getControllerInboundRate());
                relation.setControllerOutboundRate(channelBrother.getControllerOutboundRate());
                relation.setControlledInboundRate(channelBrother.getControlledInboundRate());
                relation.setControlledOutboundRate(channelBrother.getControlledOutboundRate());
                overview.getRelations().add(relation);
                controlledToController.put(controlledCode, controllerCode);
                controllerToControlled.put(controllerCode, controlledCode);
            }
            for (Map.Entry<String, Channel> entry : NettyChannelManager.getDeviceCodeChannelMap().entrySet()) {
                String deviceCode = entry.getKey();
                Channel channel = entry.getValue();
                if (StrUtil.isEmpty(deviceCode) || !isActive(channel)) {
                    continue;
                }
                String flag = NettyUtils.getControllFlag(channel);
                String role;
                String peerDeviceCode;
                if (Constants.CONTROLLER.equals(flag)) {
                    role = "controller";
                    peerDeviceCode = controllerToControlled.get(deviceCode);
                } else if (Constants.CONTROLLED.equals(flag)) {
                    role = "controlled";
                    peerDeviceCode = controlledToController.get(deviceCode);
                } else {
                    role = "idle";
                    peerDeviceCode = null;
                }
                DeviceView device = new DeviceView();
                device.setDeviceCode(deviceCode);
                device.setIp(resolveIp(channel));
                device.setOsName(cliString(channel, "osName"));
                device.setScreenNum(cliScreenNum(channel));
                device.setRole(role);
                device.setPeerDeviceCode(peerDeviceCode);
                device.setLastActiveTime(NettyUtils.getReaderTime(channel));
                device.setWritable(channel.isWritable());
                device.setInboundRate(NettyTrafficHandler.getInboundRate(channel));
                device.setOutboundRate(NettyTrafficHandler.getOutboundRate(channel));
                overview.getDevices().add(device);
            }
            overview.setServerTime(System.currentTimeMillis());
        }
        return ResponseEntity.ok(overview);
    }

    @GetMapping("/unbindChannelBrother/{controlledDeviceCode}")
    public ResponseEntity<Map<String, Object>> unbindChannelBrother(@PathVariable String controlledDeviceCode) {
        boolean unbound = NettyChannelManager.unbindChannelBrother(CmdReqCapture.STOP_CAPTURE, controlledDeviceCode);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("controlledCode", controlledDeviceCode);
        result.put("unbound", unbound);
        return ResponseEntity.ok(result);
    }

    private static boolean isActive(Channel channel) {
        return channel != null && channel.isActive();
    }

    private static String resolveIp(Channel channel) {
        SocketAddress remoteAddress = channel.remoteAddress();
        if (remoteAddress instanceof InetSocketAddress) {
            InetSocketAddress inetSocketAddress = (InetSocketAddress) remoteAddress;
            if (inetSocketAddress.getAddress() != null) {
                return inetSocketAddress.getAddress().getHostAddress();
            }
            return inetSocketAddress.getHostString();
        }
        return remoteAddress == null ? null : String.valueOf(remoteAddress);
    }

    private static String cliString(Channel channel, String key) {
        Map<String, Object> cliInfo = NettyUtils.getCliInfo(channel);
        if (cliInfo == null) {
            return null;
        }
        Object value = cliInfo.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static Integer cliScreenNum(Channel channel) {
        Map<String, Object> cliInfo = NettyUtils.getCliInfo(channel);
        if (cliInfo == null) {
            return null;
        }
        Object value = cliInfo.get("screenNum");
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        if (value instanceof String) {
            String text = ((String) value).trim();
            if (!text.isEmpty()) {
                try {
                    return Integer.valueOf(text);
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

}
