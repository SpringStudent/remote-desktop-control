package io.github.springstudent.dekstop.common.command;

import io.netty.buffer.ByteBuf;

import java.io.IOException;

public class CmdReqOpen extends Cmd {
    private String deviceCode;

    public CmdReqOpen(String deviceCode) {
        this.deviceCode = deviceCode;
    }

    public String getDeviceCode() {
        return deviceCode;
    }

    @Override
    public CmdType getType() {
        return CmdType.ReqOpen;
    }

    @Override
    public int getWireSize() {
        return utf8Length(deviceCode);
    }

    @Override
    public String toString() {
        return String.format("CmdReqOpen={deviceCode:%s}", deviceCode);
    }

    @Override
    public void encode(ByteBuf out) throws IOException {
        writeUtf8(out, deviceCode);
    }

    public static CmdReqOpen decode(ByteBuf in) throws IOException {
        return new CmdReqOpen(readUtf8(in));
    }
}
