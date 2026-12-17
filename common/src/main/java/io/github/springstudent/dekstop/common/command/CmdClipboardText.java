package io.github.springstudent.dekstop.common.command;

import io.netty.buffer.ByteBuf;

import java.io.IOException;

public class CmdClipboardText extends Cmd {
    private String payload;

    private String controlType;

    public CmdClipboardText(String payload, String controlType) {
        this.payload = payload;
        this.controlType = controlType;
    }

    @Override
    public CmdType getType() {
        return CmdType.ClipboardText;
    }

    @Override
    public int getWireSize() {
        return utf8Length(payload) + utf8Length(controlType);
    }

    @Override
    public String toString() {
        return CmdClipboardText.class.getSimpleName();
    }

    public String getPayload() {
        return payload;
    }

    public String getControlType() {
        return controlType;
    }

    @Override
    public void encode(ByteBuf out) throws IOException {
        writeUtf8(out, payload);
        writeUtf8(out, controlType);
    }

    public static CmdClipboardText decode(ByteBuf in) throws IOException {
        String payload = readUtf8(in);
        String controlType = readUtf8(in);
        return new CmdClipboardText(payload, controlType);
    }
}
