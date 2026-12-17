package io.github.springstudent.dekstop.common.command;

import io.netty.buffer.ByteBuf;

import java.io.IOException;

public class CmdResCliInfo extends Cmd {

    private String deviceCode;

    private String password;

    public CmdResCliInfo(String deviceCode, String password) {
        this.deviceCode = deviceCode;
        this.password = password;
    }

    @Override
    public CmdType getType() {
        return CmdType.ResCliInfo;
    }

    @Override
    public int getWireSize() {
        return utf8Length(deviceCode) + utf8Length(password);
    }

    public String getDeviceCode() {
        return deviceCode;
    }

    public String getPassword() {
        return password;
    }

    @Override
    public void encode(ByteBuf out) throws IOException {
        writeUtf8(out, deviceCode);
        writeUtf8(out, password);
    }

    public static CmdResCliInfo decode(ByteBuf in) throws IOException {
        String deviceCode = readUtf8(in);
        String password = readUtf8(in);
        return new CmdResCliInfo(deviceCode, password);
    }

    @Override
    public String toString() {
        return String.format("CmdResponseClientInfo={deviceCode:%s,password:%s}", deviceCode, password);
    }
}
