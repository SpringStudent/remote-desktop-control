package io.github.springstudent.dekstop.common.command;

import io.netty.buffer.ByteBuf;

import java.io.IOException;

/**
 * @author ZhouNing
 * @date 2024/12/13 23:08
 **/
public class CmdKeyControl extends Cmd {
    public enum KeyState {
        PRESSED, RELEASED,
    }

    private static final int PRESSED = 1;

    private static final int RELEASED = 1 << 1;

    /**
     * 控制端菜单发送 SAS(Ctrl+Alt+Del) 使用的专用伪按键码，不会与 AWT KeyEvent 键码冲突。
     * 被控端收到后转交给本机 SYSTEM 辅助进程调用 SendSAS，而不是模拟普通键盘输入。
     */
    public static final int SAS_KEY_CODE = 0x7FFF5A53;

    /**
     * 控制端菜单发送 Win+E（打开资源管理器）使用的专用伪按键码，仅在被控端非锁屏时由 Robot 模拟。
     */
    public static final int WIN_E_KEY_CODE = 0x7FFF5745;

    private final int info;

    private final int keyCode;

    private final char keyChar;

    public CmdKeyControl(KeyState buttonState, int keyCode, char keyChar) {
        this(buttonState == KeyState.PRESSED ? PRESSED : RELEASED, keyCode, keyChar);
    }

    private CmdKeyControl(int info, int keyCode, char keyChar) {
        this.info = info;
        this.keyCode = keyCode;
        this.keyChar = keyChar;
    }

    @Override
    public CmdType getType() {
        return CmdType.KeyControl;
    }

    public int getKeyCode() {
        return keyCode;
    }

    public char getKeyChar() {
        return keyChar;
    }

    public boolean isPressed() {
        return (info & PRESSED) == PRESSED;
    }

    public boolean isReleased() {
        return (info & RELEASED) == RELEASED;
    }

    @Override
    public int getWireSize() {
        return 10;
    }

    @Override
    public void encode(ByteBuf out) throws IOException {
        out.writeInt(info);
        out.writeInt(keyCode);
        out.writeChar(keyChar);
    }

    public static CmdKeyControl decode(ByteBuf in) throws IOException {
        final int info = in.readInt();
        final int keyCode = in.readInt();
        return new CmdKeyControl(info, keyCode, in.readChar());
    }

    public String toString() {
        return String.format("CmdKeyControl={pressed:%s,key:%d,keyChar:%s}", toStringPressed(), keyCode, keyChar);
    }

    private String toStringPressed() {
        if (isPressed()) {
            return "PRESSED";
        }

        if (isReleased()) {
            return "RELEASED";
        }
        return "";
    }

}
