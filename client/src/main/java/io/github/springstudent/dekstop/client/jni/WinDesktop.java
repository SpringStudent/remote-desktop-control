package io.github.springstudent.dekstop.client.jni;

import com.sun.jna.*;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import io.github.springstudent.dekstop.client.RemoteClient;
import io.github.springstudent.dekstop.common.log.Log;

import java.io.*;
import java.nio.file.Files;

/**
 * 加载调用c++编写的dll解决锁屏无法抓图/无法模拟输入的问题
 *
 * @author ZhouNing
 * @date 2025/9/26 10:53
 **/
public interface WinDesktop extends Library {
    WinDesktop INSTANCE = loadWinDesktop();

    WinDesktop NULL_INSTANCE = new WinDesktop() {
        @Override
        public boolean IsCurrentInputDesktopJNA() {
            // DLL 不可用时无法检测锁屏，视为普通桌面，走 java.awt.Robot
            return true;
        }

        @Override
        public int CaptureDesktopToBytesJNA(PointerByReference data, IntByReference size) {
            return 0;
        }

        @Override
        public void FreeBytesJNA(Pointer data) {

        }

        @Override
        public void SimulateKeyEventJNA(int keyCode, int pressed) {

        }

        @Override
        public void SimulateMouseEventJNA(int x, int y, int info, int rotations) {

        }

        @Override
        public boolean IsSessionLockedJNA() {
            return false;
        }
    };

    boolean IsCurrentInputDesktopJNA();

//    boolean handleOpenInputDesktopJNA();

    /**
     * 查询 Windows 会话是否处于锁定状态（WTS_SESSIONSTATE_LOCK）。
     * 锁屏壁纸/时钟(LockApp)停留在 Default 桌面时输入桌面仍是 Default，仅靠桌面名无法识别锁屏。
     */
    boolean IsSessionLockedJNA();

    int CaptureDesktopToBytesJNA(PointerByReference data, IntByReference size);

    void FreeBytesJNA(Pointer data);

    void SimulateKeyEventJNA(int keyCode, int pressed);

    void SimulateMouseEventJNA(int x, int y, int info, int rotations);

    static WinDesktop loadWinDesktop() {
        if (RemoteClient.getRemoteClient().getOsId() == 'w') {
            try {
                if (!Platform.is64Bit()) {
                    Log.warn("WinDesktop64.dll is a 64-bit native library, but the current JVM is 32-bit. "
                            + "Lock-screen capture/input will be unavailable; please run with a 64-bit JVM.");
                    return NULL_INSTANCE;
                }
                String dllPath = extractDll("/dll/WinDesktop64.dll");
                return Native.loadLibrary(dllPath, WinDesktop.class);
            } catch (Exception e) {
                return NULL_INSTANCE;
            }
        } else {
            return NULL_INSTANCE;
        }
    }

    static String extractDll(String resourcePath) throws IOException {
        try (InputStream in = WinDesktop.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                throw new FileNotFoundException("DLL not found: " + resourcePath);
            }
            File temp = Files.createTempFile("WinDesktop64", ".dll").toFile();
            boolean success = false;
            try {
                try (OutputStream out = new FileOutputStream(temp)) {
                    byte[] buffer = new byte[4096];
                    int len;
                    while ((len = in.read(buffer)) != -1) {
                        out.write(buffer, 0, len);
                    }
                }
                success = true;
            } finally {
                if (!success) {
                    temp.delete();
                }
            }
            temp.deleteOnExit();
            return temp.getAbsolutePath();
        }
    }

    static boolean isWindowsAndLockScreen() {
        if (RemoteClient.getRemoteClient().getOsId() != 'w') {
            return false;
        }
        // 会话锁定必须独立判断：Win10/11 锁屏画面(LockApp)在 Default 桌面，此阶段输入桌面
        // 与普通用户进程相同，!IsCurrentInputDesktop 为 false，会导致锁屏键鼠仍走本地 Robot。
        // 保留 !IsCurrentInputDesktop 用于覆盖 UAC 等未锁定但输入桌面切到 Winlogon 的场景。
        return WinDesktop.INSTANCE.IsSessionLockedJNA()
                || !WinDesktop.INSTANCE.IsCurrentInputDesktopJNA();
    }
}