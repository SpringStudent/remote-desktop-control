package io.github.springstudent.desktop.robots;

import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import io.github.springstudent.dekstop.common.remote.bean.RobotKeyControl;
import io.github.springstudent.dekstop.common.remote.bean.RobotMouseControl;


/**
 * @author ZhouNing
 * @date 2025/9/30 8:40
 **/
public class RobotsHandler {

    public void handleMouseControl(RobotMouseControl message) {
        WinDesktop.INSTANCE.SimulateMouseEventJNA(message.getX(), message.getY(), message.getInfo(), message.getRotations());
    }

    public void handleKeyControl(RobotKeyControl message) {
        WinDesktop.INSTANCE.SimulateKeyEventJNA(message.getKeyCode(), message.getPressed());
    }

    /**
     * @return 1 已调用 SendSAS; 0 无 sas.dll; -1 策略明确禁止服务生成 SAS; -2 无法读写策略注册表
     */
    public int sendSas() {
        return WinDesktop.INSTANCE.SendSASJNA();
    }

    public byte[] captureScreen() throws Exception {
        PointerByReference ptrRef = new PointerByReference();
        IntByReference sizeRef = new IntByReference();

        int result = WinDesktop.INSTANCE.CaptureDesktopToBytesJNA(ptrRef, sizeRef);
        if (result != 1) {
            return null;
        }
        Pointer dataPtr = ptrRef.getValue();
        if (dataPtr == null) {
            return null;
        }
        // 无论拷贝是否成功/尺寸是否异常,都必须在 finally 中释放 DLL 分配的原生内存
        try {
            int size = sizeRef.getValue();
            if (size < 0) {
                throw new IllegalStateException("CaptureDesktopToBytesJNA returned invalid size: " + size);
            }
            return dataPtr.getByteArray(0, size);
        } finally {
            WinDesktop.INSTANCE.FreeBytesJNA(dataPtr);
        }
    }

}
