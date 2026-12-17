package io.github.springstudent.dekstop.common.command;

import io.netty.buffer.ByteBuf;

import java.io.IOException;

/**
 * @author ZhouNing
 * @date 2024/12/12 9:03
 **/
public class CmdReqCapture extends Cmd {

    public static final byte START_CAPTURE = 0x00;

    public static final byte STOP_CAPTURE = 0x01;

    public static final byte STOP_CAPTURE_BY_CONTROLLED = 0x02;

    public static final byte STOP_CAPTURE_CHANNEL_INACTIVE = 0x03;

    private String deviceCode;

    private byte caputureOp;

    private String password;

    public CmdReqCapture(String deviceCode, byte caputureOp) {
        this.deviceCode = deviceCode;
        this.caputureOp = caputureOp;
    }

    public CmdReqCapture(String deviceCode, byte caputureOp, String pasword) {
        this.deviceCode = deviceCode;
        this.caputureOp = caputureOp;
        this.password = pasword;
    }

    public String getDeviceCode() {
        return deviceCode;
    }

    public byte getCaputureOp() {
        return caputureOp;
    }

    public String getPassword() {
        return password;
    }

    @Override
    public CmdType getType() {
        return CmdType.ReqCapture;
    }

    @Override
    public int getWireSize() {
        return utf8Length(deviceCode) + 1 + utf8Length(password);
    }

    @Override
    public String toString() {
        return String.format("CmdReqCapture={deviceCode:%s,captureOp:%s,password:%s}", deviceCode, caputureOp,
                password == null ? "" : "******");
    }

    @Override
    public void encode(ByteBuf out) throws IOException {
        writeUtf8(out, deviceCode);
        out.writeByte(caputureOp);
        writeUtf8(out, password);
    }

    public static CmdReqCapture decode(ByteBuf in) throws IOException {
        String deviceCode = readUtf8(in);
        byte caputureOp = in.readByte();
        String password = readUtf8(in);
        return new CmdReqCapture(deviceCode, caputureOp, password.isEmpty() ? null : password);
    }
}
