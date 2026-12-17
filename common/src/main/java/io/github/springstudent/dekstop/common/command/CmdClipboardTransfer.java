package io.github.springstudent.dekstop.common.command;

import io.netty.buffer.ByteBuf;

import java.io.IOException;

public class CmdClipboardTransfer extends Cmd {

    private String deviceCode;

    private String controlType;

    public CmdClipboardTransfer(String deviceCode, String controlType) {
        this.deviceCode = deviceCode;
        this.controlType = controlType;
    }

    public String getDeviceCode() {
        return deviceCode;
    }

    public String getControlType() {
        return controlType;
    }

    @Override
    public CmdType getType() {
        return CmdType.ClipboardTransfer;
    }

    @Override
    public int getWireSize() {
        return utf8Length(deviceCode) + utf8Length(controlType);
    }

    @Override
    public String toString() {
        return CmdClipboardTransfer.class.getSimpleName();
    }

    @Override
    public void encode(ByteBuf out) throws IOException {
        writeUtf8(out, deviceCode);
        writeUtf8(out, controlType);
    }

    public static CmdClipboardTransfer decode(ByteBuf in) throws IOException {
        String deviceCode = readUtf8(in);
        String controlType = readUtf8(in);
        return new CmdClipboardTransfer(deviceCode, controlType);
    }
}
