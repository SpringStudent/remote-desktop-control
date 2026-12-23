package io.github.springstudent.dekstop.server.web.pojo;

/**
 * 一条远程控制会话关系:控制端 -> 被控端。
 */
public class ControlRelationView {

    private String controllerCode;

    private String controllerIp;

    private String controllerOsName;

    private Integer controllerScreenNum;

    private String controlledCode;

    private String controlledIp;

    private String controlledOsName;

    private Integer controlledScreenNum;

    /**
     * 本次控制会话建立时间(毫秒时间戳),前端据此实时计算控制时长。
     */
    private long startedAt;

    /**
     * 控制端当前实时上行速率(字节/秒,控制端 -> 服务端)。
     */
    private long controllerInboundRate;

    /**
     * 控制端当前实时下行速率(字节/秒,服务端 -> 控制端,主要为画面帧)。
     */
    private long controllerOutboundRate;

    /**
     * 被控端当前实时上行速率(字节/秒,被控端 -> 服务端,主要为画面帧)。
     */
    private long controlledInboundRate;

    /**
     * 被控端当前实时下行速率(字节/秒,服务端 -> 被控端,主要为控制指令)。
     */
    private long controlledOutboundRate;

    public String getControllerCode() {
        return controllerCode;
    }

    public void setControllerCode(String controllerCode) {
        this.controllerCode = controllerCode;
    }

    public String getControllerIp() {
        return controllerIp;
    }

    public void setControllerIp(String controllerIp) {
        this.controllerIp = controllerIp;
    }

    public String getControllerOsName() {
        return controllerOsName;
    }

    public void setControllerOsName(String controllerOsName) {
        this.controllerOsName = controllerOsName;
    }

    public Integer getControllerScreenNum() {
        return controllerScreenNum;
    }

    public void setControllerScreenNum(Integer controllerScreenNum) {
        this.controllerScreenNum = controllerScreenNum;
    }

    public String getControlledCode() {
        return controlledCode;
    }

    public void setControlledCode(String controlledCode) {
        this.controlledCode = controlledCode;
    }

    public String getControlledIp() {
        return controlledIp;
    }

    public void setControlledIp(String controlledIp) {
        this.controlledIp = controlledIp;
    }

    public String getControlledOsName() {
        return controlledOsName;
    }

    public void setControlledOsName(String controlledOsName) {
        this.controlledOsName = controlledOsName;
    }

    public Integer getControlledScreenNum() {
        return controlledScreenNum;
    }

    public void setControlledScreenNum(Integer controlledScreenNum) {
        this.controlledScreenNum = controlledScreenNum;
    }

    public long getStartedAt() {
        return startedAt;
    }

    public void setStartedAt(long startedAt) {
        this.startedAt = startedAt;
    }

    public long getControllerInboundRate() {
        return controllerInboundRate;
    }

    public void setControllerInboundRate(long controllerInboundRate) {
        this.controllerInboundRate = controllerInboundRate;
    }

    public long getControllerOutboundRate() {
        return controllerOutboundRate;
    }

    public void setControllerOutboundRate(long controllerOutboundRate) {
        this.controllerOutboundRate = controllerOutboundRate;
    }

    public long getControlledInboundRate() {
        return controlledInboundRate;
    }

    public void setControlledInboundRate(long controlledInboundRate) {
        this.controlledInboundRate = controlledInboundRate;
    }

    public long getControlledOutboundRate() {
        return controlledOutboundRate;
    }

    public void setControlledOutboundRate(long controlledOutboundRate) {
        this.controlledOutboundRate = controlledOutboundRate;
    }

}
