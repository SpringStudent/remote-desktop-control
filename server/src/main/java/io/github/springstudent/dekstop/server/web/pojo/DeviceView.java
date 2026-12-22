package io.github.springstudent.dekstop.server.web.pojo;

/**
 * 监控页面展示的在线设备信息(不含密码等敏感字段)。
 */
public class DeviceView {

    private String deviceCode;

    private String ip;

    private String osName;

    private Integer screenNum;

    /**
     * controller / controlled / idle
     */
    private String role;

    /**
     * 当前控制关系对端的设备码,无控制关系时为 null。
     */
    private String peerDeviceCode;

    /**
     * 服务端最近一次收到该连接消息的时间(毫秒时间戳)。
     */
    private Long lastActiveTime;

    private boolean writable;

    /**
     * 当前连接累计接收字节数(设备 -> 服务端)。
     */
    private long inboundBytes;

    /**
     * 当前连接累计发送字节数(服务端 -> 设备)。
     */
    private long outboundBytes;

    public String getDeviceCode() {
        return deviceCode;
    }

    public void setDeviceCode(String deviceCode) {
        this.deviceCode = deviceCode;
    }

    public String getIp() {
        return ip;
    }

    public void setIp(String ip) {
        this.ip = ip;
    }

    public String getOsName() {
        return osName;
    }

    public void setOsName(String osName) {
        this.osName = osName;
    }

    public Integer getScreenNum() {
        return screenNum;
    }

    public void setScreenNum(Integer screenNum) {
        this.screenNum = screenNum;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public String getPeerDeviceCode() {
        return peerDeviceCode;
    }

    public void setPeerDeviceCode(String peerDeviceCode) {
        this.peerDeviceCode = peerDeviceCode;
    }

    public Long getLastActiveTime() {
        return lastActiveTime;
    }

    public void setLastActiveTime(Long lastActiveTime) {
        this.lastActiveTime = lastActiveTime;
    }

    public boolean isWritable() {
        return writable;
    }

    public void setWritable(boolean writable) {
        this.writable = writable;
    }

    public long getInboundBytes() {
        return inboundBytes;
    }

    public void setInboundBytes(long inboundBytes) {
        this.inboundBytes = inboundBytes;
    }

    public long getOutboundBytes() {
        return outboundBytes;
    }

    public void setOutboundBytes(long outboundBytes) {
        this.outboundBytes = outboundBytes;
    }

}
