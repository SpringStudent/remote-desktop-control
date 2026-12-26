package io.github.springstudent.dekstop.client.core;

import io.github.springstudent.dekstop.client.RemoteClient;
import io.github.springstudent.dekstop.client.capture.CaptureEngine;
import io.github.springstudent.dekstop.client.capture.RobotCaptureFactory;
import io.github.springstudent.dekstop.client.compress.CompressorEngine;
import io.github.springstudent.dekstop.client.compress.CompressorEngineListener;
import io.github.springstudent.dekstop.client.jni.WinDesktop;
import io.github.springstudent.dekstop.client.utils.ScreenUtilities;
import io.github.springstudent.dekstop.common.bean.CompressionMethod;
import io.github.springstudent.dekstop.common.bean.Constants;
import io.github.springstudent.dekstop.common.bean.MemByteBuffer;
import io.github.springstudent.dekstop.common.command.*;
import io.github.springstudent.dekstop.common.configuration.CaptureEngineConfiguration;
import io.github.springstudent.dekstop.common.configuration.CompressorEngineConfiguration;
import io.github.springstudent.dekstop.common.log.Log;
import io.github.springstudent.dekstop.common.remote.RemoteScreenRobot;
import io.github.springstudent.dekstop.common.remote.bean.RobotKeyControl;
import io.github.springstudent.dekstop.common.remote.bean.RobotMouseControl;
import io.netty.channel.Channel;

import java.awt.*;
import java.awt.event.InputEvent;
import java.io.File;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.awt.event.KeyEvent.*;

/**
 * 被控制方
 *
 * @author ZhouNing
 * @date 2024/12/9 8:40
 **/
public class RemoteControlled extends RemoteControll implements CompressorEngineListener, RemoteScreenRobot {

    private volatile CaptureEngine captureEngine;

    private CompressorEngine compressorEngine;

    private volatile CaptureEngineConfiguration captureEngineConfiguration;

    private volatile CompressorEngineConfiguration compressorEngineConfiguration;

    private static final char UNIX_SEPARATOR_CHAR = '/';

    private final Set<Integer> pressedKeys = new HashSet<>();

    /**
     * 当前在远端仍处于按下状态的鼠标按钮(AWT BUTTONx_DOWN_MASK),仅在 inputExecutor 线程读写。
     */
    private final Set<Integer> pressedMouseButtons = new HashSet<>();

    /**
     * 最近一次鼠标事件坐标,锁屏分支释放鼠标按钮时用于构造 RobotMouseControl。
     */
    private int lastMouseX;

    private int lastMouseY;

    /**
     * 是否接收键鼠输入:会话停止/断开时置 false,避免释放动作执行后又被在途事件按下。
     */
    private volatile boolean inputEnabled = false;

    /**
     * 键鼠事件统一在单独的串行线程执行:避免 AWT Robot 调用阻塞 Netty 事件循环,
     * 同时保证按下/移动/释放的严格顺序(原锁屏分支每次 runAsync 到公共池会乱序)。
     */
    private final ExecutorService inputExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "RobotInput");
        t.setDaemon(true);
        return t;
    });

    private Robot robot;

    /**
     * 当前是否处于被控会话中,保证重复收到 START_ 时不会重复启动采集/压缩/P2P 监听。
     */
    private final AtomicBoolean sessionRunning = new AtomicBoolean(false);

    private P2PManager p2pManager;
    private String p2pBindAddress;
    private int p2pBindPort;

    public RemoteControlled() {
        this(null, 0);
    }

    public RemoteControlled(String p2pBindAddress, int p2pBindPort) {
        this.p2pBindAddress = p2pBindAddress;
        this.p2pBindPort = p2pBindPort;
        p2pManager = new P2PManager();
        captureEngineConfiguration = new CaptureEngineConfiguration();
        compressorEngineConfiguration = new CompressorEngineConfiguration();
        captureEngine = new CaptureEngine(new RobotCaptureFactory(-1));
        captureEngine.configure(captureEngineConfiguration);
        compressorEngine = new CompressorEngine();
        compressorEngine.configure(compressorEngineConfiguration);
        compressorEngine.setResyncCallback(() -> {
            CaptureEngine current = captureEngine;
            if (current != null) {
                current.requestReset();
            }
        });
        captureEngine.addListener(compressorEngine);
        compressorEngine.addListener(this);
        captureEngine.setNetworkAvailableCheck(this::isScreenChannelWritable);
        try {
            robot = new Robot();
            robot.setAutoDelay(1);
        } catch (AWTException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Override
    public synchronized void stop() {
        sessionRunning.set(false);
        inputEnabled = false;
        // 先释放仍按下的键鼠,避免后续引擎停止/P2P 关闭阻塞导致被控机长时间卡键
        releaseAllInputsSync();
        captureEngine.stop();
        compressorEngine.stop();
        p2pManager.shutdown();
        setP2PChannel(null);
        super.stop();
    }

    @Override
    public synchronized void start() {
        if (!sessionRunning.compareAndSet(false, true)) {
            Log.warn("RemoteControlled session already started, ignore duplicate start");
            return;
        }
        // 用当前已协商配置重置采集/压缩引擎(产生 reset 全量帧),不要用本地 Preferences
        // 重新构造默认配置:否则会话开始前刚下发的远端配置会被覆盖,首屏模式/压缩参数丢失。
        // 必须先启动压缩引擎再启动采集引擎,避免采集线程先回调 onCaptured 时 executor 仍为 null。
        captureEngine.configure(captureEngineConfiguration);
        compressorEngine.configure(compressorEngineConfiguration);
        compressorEngine.start(1);
        captureEngine.start();
        startP2PListener();
        inputEnabled = true;
        super.start();
    }

    public void closeSession(String deviceCode) {
        fireCmd(new CmdReqCapture(deviceCode, CmdReqCapture.STOP_CAPTURE_BY_CONTROLLED));
    }

    /**
     * 供 Netty 事件循环线程调用:异步切换采集屏幕(内部会停掉旧采集引擎并重建)。
     * start/stop 的异步封装(startAsync/stopAsync)由父类 {@link RemoteControll} 提供。
     */
    public void switchScreenAsync(int screenIndex) {
        runLifecycle(() -> doSwitchScreen(screenIndex));
    }

    private void doSwitchScreen(int screenIndex) {
        if (!sessionRunning.get()) {
            Log.warn("SelectScreen ignored: session is not running, screenIndex=" + screenIndex);
            return;
        }
        if (captureEngineConfiguration == null) {
            Log.error("CaptureEngineConfiguration is null");
            return;
        }
        if (captureEngine != null) {
            captureEngine.stop();
        }
        captureEngine = new CaptureEngine(new RobotCaptureFactory(screenIndex));
        captureEngine.configure(captureEngineConfiguration);
        captureEngine.setNetworkAvailableCheck(this::isScreenChannelWritable);
        if (compressorEngine != null) {
            captureEngine.addListener(compressorEngine);
        }
        captureEngine.start();
    }

    @Override
    public void handleCmd(Channel channel, Cmd cmd) {
        if (cmd.getType().equals(CmdType.ResCapture)) {
            CmdResCapture cmdResCapture = (CmdResCapture) cmd;
            if (cmdResCapture.getCode() == CmdResCapture.START_) {
                inputEnabled = true;
                RemoteClient.getRemoteClient().setControlledAndCloseSessionLabelVisible(true);
                // 引擎启停可能阻塞数秒(join(5000)),绝不能在 Netty 事件循环上执行
                startAsync();
            } else if (cmdResCapture.getCode() == CmdResCapture.STOP_) {
                inputEnabled = false;
                RemoteClient.getRemoteClient().setControlledAndCloseSessionLabelVisible(false);
                stopAsync();
            }
        } else if (cmd.getType().equals(CmdType.CaptureConfig)) {
            this.captureEngineConfiguration = ((CmdCaptureConf) cmd).getConfiguration();
            captureEngine.reconfigure(this.captureEngineConfiguration);
        } else if (cmd.getType().equals(CmdType.CompressorConfig)) {
            this.compressorEngineConfiguration = ((CmdCompressorConf) cmd).getConfiguration();
            compressorEngine.reconfigure(compressorEngineConfiguration);
        } else if (cmd.getType().equals(CmdType.KeyControl)) {
            this.handleMessage((CmdKeyControl) cmd);
        } else if (cmd.getType().equals(CmdType.MouseControl)) {
            this.handleMessage((CmdMouseControl) cmd);
        } else if (cmd.getType().equals(CmdType.ReqRemoteClipboard)) {
            super.sendClipboard().whenComplete((aByte, throwable) -> {
                if (throwable != null || aByte != CmdResRemoteClipboard.OK) {
                    fireCmd(new CmdResRemoteClipboard());
                }
            });
        } else if ((cmd.getType().equals(CmdType.ClipboardText) || cmd.getType().equals(CmdType.ClipboardTransfer))) {
            if (needSetClipboard(cmd)) {
                super.setClipboard(cmd).whenComplete((o, o2) -> {
                    fireCmd(new CmdResRemoteClipboard());
                });
            }
        } else if (cmd.getType().equals(CmdType.SelectScreen)) {
            // 切屏内部会 stop 旧采集引擎(join 最多 5 秒),同样移出事件循环
            switchScreenAsync(((CmdSelectScreen) cmd).getScreenIndex());
        } else if (cmd.getType().equals(CmdType.P2PAnswer)) {
            CmdP2PAnswer answer = (CmdP2PAnswer) cmd;
            if (answer.isSuccess()) {
                // P2P channel was already activated via the onChannelAccepted callback
                // in setAcceptedChannel(). Here we just confirm the controller side.
                if (getP2PChannel() != null) {
                    Log.info("P2P channel active (controlled side), controller confirmed");
                } else {
                    // Fallback: if the callback didn't fire (e.g. race), activate now
                    Channel p2pCh = p2pManager.getP2PChannel();
                    if (p2pCh != null) {
                        setP2PChannel(p2pCh);
                        Log.info("P2P channel active (controlled side, via answer)");
                    } else {
                        Log.warn("P2P answer received but no P2P channel found (controlled side)");
                    }
                }
            } else {
                Log.info("P2P connection failed, falling back to server relay (controlled side)");
            }
        }
    }

    @Override
    public String getType() {
        return Constants.CONTROLLED;
    }

    @Override
    public void onCompressed(int captureId, CompressionMethod compressionMethod, CompressorEngineConfiguration compressionConfiguration, MemByteBuffer compressed) {
        fireCmd(new CmdCapture(captureId, compressionMethod, compressionConfiguration, compressed));
    }

    private boolean isScreenChannelWritable() {
        Channel p2pChannel = getP2PChannel();
        Channel target = p2pChannel != null && p2pChannel.isActive() ? p2pChannel : getChannel();
        return target == null || !target.isActive() || target.isWritable();
    }

    @Override
    public void handleMessage(CmdMouseControl message) {
        if (!inputEnabled) {
            return;
        }
        inputExecutor.execute(() -> {
            if (!inputEnabled) {
                return;
            }
            doHandleMouseControl(message);
        });
    }

    private void doHandleMouseControl(CmdMouseControl message) {
        lastMouseX = message.getX();
        lastMouseY = message.getY();
        if (message.isPressed()) {
            if (message.isButton1()) pressedMouseButtons.add(InputEvent.BUTTON1_DOWN_MASK);
            if (message.isButton2()) pressedMouseButtons.add(InputEvent.BUTTON2_DOWN_MASK);
            if (message.isButton3()) pressedMouseButtons.add(InputEvent.BUTTON3_DOWN_MASK);
        } else if (message.isReleased()) {
            if (message.isButton1()) pressedMouseButtons.remove(InputEvent.BUTTON1_DOWN_MASK);
            if (message.isButton2()) pressedMouseButtons.remove(InputEvent.BUTTON2_DOWN_MASK);
            if (message.isButton3()) pressedMouseButtons.remove(InputEvent.BUTTON3_DOWN_MASK);
        }
        if (WinDesktop.isWindowsAndLockScreen()) {
            int info = 0;
            if (message.isPressed()) {
                if (message.isButton1()) info |= 0x1;
                if (message.isButton2()) info |= 0x10;
                if (message.isButton3()) info |= 0x4;
            } else if (message.isReleased()) {
                if (message.isButton1()) info |= 0x2;
                if (message.isButton2()) info |= 0x20;  // 中键释放
                if (message.isButton3()) info |= 0x8;   // 右键释放
            } else if (message.isWheel()) {
                info |= 0x40;
            }
            RemoteClient.getRemoteClient().sendMouseControl(new RobotMouseControl(message.getX(), message.getY(), info, message.getRotations()));
        } else {
            if (message.isPressed()) {
                if (message.isButton1()) {
                    robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
                } else if (message.isButton2()) {
                    robot.mousePress(InputEvent.BUTTON2_DOWN_MASK);
                } else if (message.isButton3()) {
                    robot.mousePress(InputEvent.BUTTON3_DOWN_MASK);
                }
            } else if (message.isReleased()) {
                if (message.isButton1()) {
                    robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
                } else if (message.isButton2()) {
                    robot.mouseRelease(InputEvent.BUTTON2_DOWN_MASK);
                } else if (message.isButton3()) {
                    robot.mouseRelease(InputEvent.BUTTON3_DOWN_MASK);
                }
            } else if (message.isWheel()) {
                robot.mouseWheel(message.getRotations());
            }
            // 控制端下发的是当前采集屏幕内的局部坐标,必须始终叠加该屏幕在虚拟桌面中的原点偏移:
            // 副屏在右侧时 x 偏移可能小于副屏宽度,不能再用 inScreenBounds 判断是否已偏移,
            // 否则副屏右半部分坐标会被误当成绝对坐标而落到错误位置。
            final Rectangle screenBounds = ScreenUtilities.getSharedScreenSize();
            final int x = message.getX() + screenBounds.x;
            final int y = message.getY() + screenBounds.y;
            robot.mouseMove(x, y);

        }
    }


    @Override
    public void handleMessage(CmdKeyControl message) {
        if (!inputEnabled) {
            return;
        }
        // 控制端“发送 Ctrl+Alt+Del”菜单项走伪按键码，由 SYSTEM 辅助进程调用 SendSAS，
        // 不能作为普通按键模拟（SendInput 无法生成 SAS）。
        if (message.getKeyCode() == CmdKeyControl.SAS_KEY_CODE) {
            if (message.isPressed()) {
                inputExecutor.execute(() -> {
                    if (inputEnabled) {
                        RemoteClient.getRemoteClient().sendSasControl();
                    }
                });
            }
            return;
        }
        // 控制端菜单发送的 Win+E 伪按键码：仅非锁屏场景下用 Robot 模拟组合键。
        if (message.getKeyCode() == CmdKeyControl.WIN_E_KEY_CODE) {
            if (message.isPressed()) {
                inputExecutor.execute(() -> sendWinCombo(VK_E, "Win+E"));
            }
            return;
        }
        inputExecutor.execute(() -> {
            if (!inputEnabled) {
                return;
            }
            if (message.isPressed()) {
                try {
                    pressKey(message);
                } catch (IllegalArgumentException ex) {
                    Log.error("Error while handling " + message);
                }
            } else if (message.isReleased()) {
                try {
                    releaseKey(message);
                } catch (IllegalArgumentException ex) {
                    Log.error("Error while handling " + message);
                }
            }
        });
    }


    /**
     * 模拟 Win+指定键 组合键。仅用于控制端菜单快捷指令，锁屏场景下直接忽略。
     */
    private void sendWinCombo(int keyCode, String name) {
        if (!inputEnabled) {
            return;
        }
        if (WinDesktop.isWindowsAndLockScreen()) {
            Log.warn(name + " 仅在非锁屏场景下支持");
            return;
        }
        try {
            robot.keyPress(VK_WINDOWS);
            robot.delay(20);
            robot.keyPress(keyCode);
            robot.delay(20);
            robot.keyRelease(keyCode);
            robot.delay(20);
            robot.keyRelease(VK_WINDOWS);
        } catch (Exception ex) {
            Log.error("模拟 " + name + " 失败", ex);
            try {
                robot.keyRelease(keyCode);
                robot.keyRelease(VK_WINDOWS);
            } catch (Exception ignored) {
            }
        }
    }

    private void pressKey(CmdKeyControl message) {
        int keyCode = escapeByOsId(message.getKeyCode());
        if (keyCode != VK_UNDEFINED) {
            if (keyCode == VK_ALT_GRAPH && File.separatorChar != UNIX_SEPARATOR_CHAR) {
//                robot.keyPress(VK_CONTROL);
                nativePressKey(VK_CONTROL);
                pressedKeys.add(VK_CONTROL);
//                robot.keyPress(VK_ALT);
                nativePressKey(VK_ALT);
                pressedKeys.add(VK_ALT);
                Log.debug("KeyCode ALT_GRAPH %s", () -> String.valueOf(message));
                return;
            }
            Log.debug("KeyCode %s", () -> String.valueOf(message));
            try {
//                robot.keyPress(keyCode);
                nativePressKey(keyCode);
                pressedKeys.add(keyCode);
                return;
            } catch (IllegalArgumentException ie) {
                Log.debug("Proceeding with plan B");
            }
        }
        Log.debug("Undefined KeyCode %s", () -> String.valueOf(message));
        if (message.getKeyChar() != CHAR_UNDEFINED) {
            int dec = message.getKeyChar();
            Log.debug("KeyChar as unicode " + dec + " %s", () -> String.valueOf(message));
            // 输入 unicode 字符前先临时释放仍按住的修饰键,输入完成后恢复按下状态,
            // 避免修饰键残留导致组合键/字符错乱,也避免原来重复释放两次。
            pressedKeys.forEach(kc -> nativeReleaseKey(kc));
            typeUnicode(dec);
            pressedKeys.forEach(kc -> nativePressKey(kc));
            return;
        }
        Log.warn("Undefined KeyChar " + message);
    }

    private void nativePressKey(int keyCode) {
        if (WinDesktop.isWindowsAndLockScreen()) {
            RemoteClient.getRemoteClient().sendKeyControl(new RobotKeyControl(keyCode, 1));
        } else {
            robot.keyPress(keyCode);
        }
    }

    private void nativeReleaseKey(int keyCode) {
        if (WinDesktop.isWindowsAndLockScreen()) {
            RemoteClient.getRemoteClient().sendKeyControl(new RobotKeyControl(keyCode, 0));
        } else {
            robot.keyRelease(keyCode);
        }
    }

    private void typeUnicode(int keyCode) {
        if (File.separatorChar == UNIX_SEPARATOR_CHAR) {
            typeLinuxUnicode(keyCode);
            return;
        }
        typeWindowsUnicode(keyCode);
    }

    private void releaseKey(CmdKeyControl message) {
        int keyCode = escapeByOsId(message.getKeyCode());
        if (keyCode != VK_UNDEFINED) {
            if (keyCode == VK_ALT_GRAPH && File.separatorChar != UNIX_SEPARATOR_CHAR) {
//                robot.keyRelease(VK_ALT);
                nativeReleaseKey(VK_ALT);
                pressedKeys.remove(VK_ALT);
//                robot.keyRelease(VK_CONTROL);
                nativeReleaseKey(VK_CONTROL);
                pressedKeys.remove(VK_CONTROL);
                Log.debug("KeyCode ALT_GRAPH %s", () -> String.valueOf(message));
                return;
            }
            Log.debug("KeyCode %s", () -> String.valueOf(message));
            try {
//                robot.keyRelease(keyCode);
                nativeReleaseKey(keyCode);
                pressedKeys.remove(keyCode);
            } catch (IllegalArgumentException ie) {
                Log.warn("Error releasing KeyCode " + message);
            }
        }
    }

    private int escapeByOsId(int keyCode) {
        if (RemoteClient.getRemoteClient().getOsId() == 'm' && keyCode == VK_WINDOWS) {
            return VK_META;
        } else {
            return keyCode;
        }
    }

    /**
     * Unicode characters are typed in decimal on Windows ä => 228
     */
    private void typeWindowsUnicode(int keyCode) {
//        robot.keyPress(VK_ALT);
        nativePressKey(VK_ALT);
        // simulate a numpad key press for each digit
        for (int i = 3; i >= 0; --i) {
            int code = keyCode / (int) (Math.pow(10, i)) % 10 + VK_NUMPAD0;
//            robot.keyPress(code);
//            robot.keyRelease(code);
            nativePressKey(code);
            nativeReleaseKey(code);
        }
//        robot.keyRelease(VK_ALT);
        nativeReleaseKey(VK_ALT);
    }

    /**
     * Unicode characters are typed in hex on Linux ä => e4
     */
    private void typeLinuxUnicode(int keyCode) {
//        robot.keyPress(VK_CONTROL);
//        robot.keyPress(VK_SHIFT);
//        robot.keyPress(VK_U);
//        robot.keyRelease(VK_U);
        nativePressKey(VK_CONTROL);
        nativePressKey(VK_SHIFT);
        nativePressKey(VK_U);
        nativeReleaseKey(VK_U);
        char[] charArray = Integer.toHexString(keyCode).toCharArray();
        // simulate a key press/release for each char
        // char[] { 'e', '4' }  => keyPress(69), keyRelease(69), keyPress(52), keyRelease(52)
        for (char c : charArray) {
            int code = Character.toUpperCase(c);
//            robot.keyPress(code);
//            robot.keyRelease(code);
            nativePressKey(code);
            nativeReleaseKey(code);
        }
//        robot.keyRelease(VK_SHIFT);
//        robot.keyRelease(VK_CONTROL);
        nativeReleaseKey(VK_SHIFT);
        nativeReleaseKey(VK_CONTROL);
    }

    /**
     * 释放被控端当前仍处于按下状态的所有键盘按键与鼠标按钮(仅在 inputExecutor 线程执行)。
     */
    private void releaseAllInputs() {
        for (Integer keyCode : pressedKeys.toArray(new Integer[0])) {
            try {
                nativeReleaseKey(keyCode);
            } catch (Exception e) {
                Log.warn("Failed to release keyCode " + keyCode + " on session stop", e);
            }
        }
        pressedKeys.clear();
        boolean lockScreen = WinDesktop.isWindowsAndLockScreen();
        for (Integer buttonMask : pressedMouseButtons.toArray(new Integer[0])) {
            try {
                releaseMouseButton(buttonMask, lockScreen);
            } catch (Exception e) {
                Log.warn("Failed to release mouse button " + buttonMask + " on session stop", e);
            }
        }
        pressedMouseButtons.clear();
    }

    private void releaseMouseButton(int buttonMask, boolean lockScreen) {
        if (lockScreen) {
            final int info;
            if (buttonMask == InputEvent.BUTTON1_DOWN_MASK) {
                info = 0x2;
            } else if (buttonMask == InputEvent.BUTTON2_DOWN_MASK) {
                info = 0x20;
            } else if (buttonMask == InputEvent.BUTTON3_DOWN_MASK) {
                info = 0x8;
            } else {
                return;
            }
            RemoteClient.getRemoteClient().sendMouseControl(new RobotMouseControl(lastMouseX, lastMouseY, info, 0));
        } else {
            robot.mouseRelease(buttonMask);
        }
    }

    /**
     * 把释放键鼠的任务投递到 RobotInput 串行线程并等待其完成(带超时),保证 stop 返回时旧会话的按下状态已清理。
     */
    private void releaseAllInputsSync() {
        if (inputExecutor.isShutdown()) {
            return;
        }
        try {
            Future<?> future = inputExecutor.submit(this::releaseAllInputs);
            try {
                future.get(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                Log.warn("Wait for release all inputs timed out", e);
            }
        } catch (Exception e) {
            Log.warn("Submit release all inputs task failed", e);
        }
    }

    private void startP2PListener() {
        // Register callback so P2P channel is activated the moment a TCP connection
        // is accepted, rather than waiting for the relay-round-tripped CmdP2PAnswer.
        p2pManager.setOnChannelAccepted(this::setP2PChannel);
        try {
            // 必须在生命周期执行器内同步完成绑定:若另起线程,会话 stop() 的 shutdown 可能先于 bind 执行,
            // 导致监听器在会话结束后才建立并遗留端口/通道。
            int port = p2pManager.startListener(p2pBindAddress, p2pBindPort);
            if (port > 0) {
                java.util.List<String> addresses = p2pManager.getOfferAddresses();
                Log.info(String.format("P2P offering addresses: %s, port: %d", addresses, port));
                fireCmd(new CmdP2POffer(addresses, port));
            }
        } catch (Exception e) {
            Log.error(String.format("Failed to start P2P listener: %s", e.getMessage()));
        }
    }
}