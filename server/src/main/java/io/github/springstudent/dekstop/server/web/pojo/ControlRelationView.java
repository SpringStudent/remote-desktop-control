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
     * 本次会话期间控制端发往服务端的字节数(客户端 -> 服务端)。
     */
    private long controllerInboundBytes;

    /**
     * 本次会话期间服务端发往控制端的字节数(服务端 -> 客户端)。
     */
    private long controllerOutboundBytes;

    /**
     * 本次会话期间被控端发往服务端的字节数(客户端 -> 服务端)。
     */
    private long controlledInboundBytes;

    /**
     * 本次会话期间服务端发往被控端的字节数(服务端 -> 客户端)。
     */
    private long controlledOutboundBytes;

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

    public long getControllerInboundBytes() {
        return controllerInboundBytes;
    }

    public void setControllerInboundBytes(long controllerInboundBytes) {
        this.controllerInboundBytes = controllerInboundBytes;
    }

    public long getControllerOutboundBytes() {
        return controllerOutboundBytes;
    }

    public void setControllerOutboundBytes(long controllerOutboundBytes) {
        this.controllerOutboundBytes = controllerOutboundBytes;
    }

    public long getControlledInboundBytes() {
        return controlledInboundBytes;
    }

    public void setControlledInboundBytes(long controlledInboundBytes) {
        this.controlledInboundBytes = controlledInboundBytes;
    }

    public long getControlledOutboundBytes() {
        return controlledOutboundBytes;
    }

    public void setControlledOutboundBytes(long controlledOutboundBytes) {
        this.controlledOutboundBytes = controlledOutboundBytes;
    }

}
