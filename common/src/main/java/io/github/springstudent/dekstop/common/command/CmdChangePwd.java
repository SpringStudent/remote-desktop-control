package io.github.springstudent.dekstop.common.command;

import io.netty.buffer.ByteBuf;

import java.io.IOException;


/**
 * @author ZhouNing
 * @date 2025/7/8 9:47
 **/
public class CmdChangePwd extends Cmd {

    private String password;

    public CmdChangePwd(String password) {
        this.password = password;
    }


    public String getPassword() {
        return password;
    }

    @Override
    public CmdType getType() {
        return CmdType.ChangePwd;
    }

    @Override
    public int getWireSize() {
        return utf8Length(password);
    }

    @Override
    public String toString() {
        return String.format("CmdChangePwd={password:%s}", password);
    }

    @Override
    public void encode(ByteBuf out) throws IOException {
        writeUtf8(out, password);
    }

    public static CmdChangePwd decode(ByteBuf in) throws IOException {
        return new CmdChangePwd(readUtf8(in));
    }
}
