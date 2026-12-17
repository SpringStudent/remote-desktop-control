package io.github.springstudent.dekstop.common.command;

import io.netty.buffer.ByteBuf;

import java.io.IOException;

/**
 * @author ZhouNing
 * @date 2025/4/2 9:16
 **/
public class CmdReqCliInfo extends Cmd {

    private int screenNum;

    private String osName;

    /**
     * 客户端持久化的本机 deviceCode(可为空:服务端将回退为随机生成)
     */
    private String deviceCode;

    /**
     * 客户端持久化的本机访问密码(可为空:服务端将回退为随机生成)
     */
    private String password;

    public CmdReqCliInfo(int screenNum, String osName, String deviceCode, String password) {
        this.screenNum = screenNum;
        this.osName = osName;
        this.deviceCode = deviceCode;
        this.password = password;
    }

    @Override
    public CmdType getType() {
        return CmdType.ReqCliInfo;
    }

    @Override
    public int getWireSize() {
        // screenNum(4) + 3 个 [int 长度(4) + UTF-8 字节内容]
        return 4 + utf8Length(osName) + utf8Length(deviceCode) + utf8Length(password);
    }

    public int getScreenNum() {
        return screenNum;
    }

    public String getOsName() {
        return osName;
    }

    public String getDeviceCode() {
        return deviceCode;
    }

    public String getPassword() {
        return password;
    }

    @Override
    public String toString() {
        return String.format("CmdClientInfo={screenNum:%d,osName:%s,deviceCode:%s,password:%s}", screenNum, osName, deviceCode, password);
    }

    @Override
    public void encode(ByteBuf out) throws IOException {
        out.writeInt(screenNum);
        writeUtf8(out, osName);
        writeUtf8(out, deviceCode);
        writeUtf8(out, password);
    }

    public static CmdReqCliInfo decode(ByteBuf in) throws IOException {
        int screenNum = in.readInt();
        String osName = readUtf8(in);
        String deviceCode = readUtf8(in);
        String password = readUtf8(in);
        return new CmdReqCliInfo(screenNum, osName, deviceCode, password);
    }
}
