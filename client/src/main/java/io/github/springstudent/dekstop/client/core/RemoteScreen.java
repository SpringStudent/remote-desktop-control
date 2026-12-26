package io.github.springstudent.dekstop.client.core;

import io.github.springstudent.dekstop.client.RemoteClient;
import io.github.springstudent.dekstop.client.bean.Listeners;
import io.github.springstudent.dekstop.client.bean.RepeatingReleasedEventsFixer;
import io.github.springstudent.dekstop.client.bean.StatusBar;
import io.github.springstudent.dekstop.client.monitor.Counter;
import io.github.springstudent.dekstop.common.command.CmdKeyControl;
import io.github.springstudent.dekstop.common.remote.RemoteScreenListener;
import io.github.springstudent.dekstop.common.log.Log;
import io.github.springstudent.dekstop.common.utils.EmptyUtils;

import javax.swing.*;
import javax.swing.event.MenuEvent;
import javax.swing.event.MenuListener;
import java.awt.*;
import java.awt.event.*;
import java.awt.im.InputContext;
import java.awt.image.BufferedImage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.springstudent.dekstop.client.utils.ImageUtilities.getOrCreateIcon;
import static java.awt.event.KeyEvent.VK_CONTROL;
import static java.awt.event.KeyEvent.VK_WINDOWS;
import static java.lang.Math.abs;
import static java.lang.String.format;

/**
 * @author ZhouNing
 * @date 2024/12/9 8:42
 */
public class RemoteScreen extends JFrame {

    private static final int OFFSET = 6;

    /**
     * 输入法处理中的占位键码（Win32 VK_PROCESSKEY，0xE5）；JDK 未公开该 KeyEvent 常量。
     */
    private static final int VK_PROCESSKEY = 0xE5;

    /**
     * 顶部工具栏图标边长: 原图 24px 偏大,缩到 16px 降低工具栏高度,给远程画面留出更多空间。
     */
    public static final int TOOLBAR_ICON_SIZE = 16;

    private transient Listeners<RemoteScreenListener> listeners = new Listeners();

    private ArrayList<Counter<?>> counters = new ArrayList<>();

    private static final int DEFAULT_FACTOR = 1;
    private double xFactor = DEFAULT_FACTOR;
    private double yFactor = DEFAULT_FACTOR;

    /**
     * 全屏 + 保持宽高比时启用居中留边绘制（letterbox）：窗口保持独占全屏尺寸，
     * 远程画面按统一比例缩放到 fitImageWidth x fitImageHeight 并居中绘制，不能反过来改全屏窗口尺寸。
     */
    private boolean letterboxActive;
    private int fitImageWidth;
    private int fitImageHeight;
    private int fitImageOffsetX;
    private int fitImageOffsetY;
    /**
     * 当前已在远端触发按下且尚未释放的鼠标按钮,用于在窗口/全屏布局变化导致留边重算时
     * 仍能正确配对拖动/抬起事件,避免远端鼠标卡在按下状态。
     */
    private final Set<Integer> forwardedMouseButtons = new HashSet<>();

    private StatusBar statusBar;
    private volatile Dimension canvas;

    private CanvasPannel screenPannel;

    private JScrollPane screenPanelWrapper;

    private Timer sessionTimer;

    /**
     * 键盘布局状态刷新定时器:随会话窗口关闭停止,避免 dispose 后继续持有 Frame 引用。
     */
    private Timer inputLocaleTimer;

    private JButton reqClipboardButton;

    private JButton sendClipboardButton;

    private JToggleButton windowsKeyToggleButton;

    private JToggleButton ctrlKeyToggleButton;

    private JMenu optionsMenu;

    private JMenu selectScreenMenu;

    private JMenuItem sendSasItem;

    private JMenuItem sendWinEItem;

    private JMenuBar menuBar;

    private JCheckBoxMenuItem fullScreenItem;

    private Rectangle windowedBounds;

    private int windowedExtendedState;

    private boolean windowedFitToScreen;

    private boolean fullScreenActive;

    private JCheckBoxMenuItem fitToScreenItem;

    private JCheckBoxMenuItem keepAspectRatioItem;
    private final AtomicBoolean fitToScreenActivated = new AtomicBoolean(false);

    private final AtomicBoolean keepAspectRatioActivated = new AtomicBoolean(false);

    private final AtomicBoolean scaleRequestPending = new AtomicBoolean(false);

    /**
     * 待计算的缩放参数:同一时刻只保留最新一次请求,避免快速切屏/改窗口尺寸时请求被丢弃后沿用旧缩放因子。
     */
    private final AtomicReference<ScaleRequest> pendingScaleRequest = new AtomicReference<>();

    private static final class ScaleRequest {
        private final int sourceWidth;
        private final int sourceHeight;
        private final boolean keepAspectRatio;

        private ScaleRequest(int sourceWidth, int sourceHeight, boolean keepAspectRatio) {
            this.sourceWidth = sourceWidth;
            this.sourceHeight = sourceHeight;
            this.keepAspectRatio = keepAspectRatio;
        }
    }

    private final AtomicBoolean isImmutableWindowsSize = new AtomicBoolean(false);

    private final AtomicBoolean windowsKeyActivated = new AtomicBoolean(false);

    private final AtomicBoolean ctrlKeyActivated = new AtomicBoolean(false);

    public RemoteScreen() {
        super("远程桌面");
        RepeatingReleasedEventsFixer.install();
        listeners.add(RemoteClient.getRemoteClient().getController());
        counters.addAll(RemoteClient.getRemoteClient().getController().getCounters());
        initFrame();
        initCanvasPanel();
        initMenuBar();
        initListeners();
        initStatusBar();
        installFullScreenKeyBinding();
        // 远程会话窗口只转发物理按键，不启用控制端输入法，避免中文/日文等 IME 抢占按键事件。
        disableInputMethodsRecursively(this);
    }


    private void initFrame() {
        this.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        this.setSize(800, 600);
        this.setLayout(new BorderLayout());
        this.setLocationRelativeTo(null);
        this.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                RemoteClient.getRemoteClient().closeRemoteScreen();
            }
        });
    }

    private void initCanvasPanel() {
        this.screenPannel = new CanvasPannel();
        screenPannel.setBackground(Color.WHITE);
        // 远程画面作为专用键盘捕获组件：必须可聚焦，且把 TAB 等焦点遍历键也作为普通按键转发。
        screenPannel.setFocusable(true);
        screenPannel.setFocusTraversalKeysEnabled(false);
        this.screenPanelWrapper = new JScrollPane(screenPannel);
        this.add(screenPanelWrapper, BorderLayout.CENTER);
    }

    /**
     * 递归关闭组件树上的输入法支持。enableInputMethods 是组件级 API，不会自动作用于轻量级子组件，
     * 因此必须覆盖会话窗口内所有可能获得焦点的组件，避免 AWT InputContext 为窗口重新绑定本地 IME。
     */
    private static void disableInputMethodsRecursively(Component component) {
        component.enableInputMethods(false);
        if (component instanceof Container) {
            for (Component child : ((Container) component).getComponents()) {
                disableInputMethodsRecursively(child);
            }
        }
    }

    /**
     * 根面板级 F11 兜底绑定：即使全屏切换过程中画布短暂未持有焦点，也能在窗口内任何焦点组件上退出/进入全屏，
     * 避免焦点丢失后被锁死在全屏窗口里。
     */
    private void installFullScreenKeyBinding() {
        final String actionKey = "toggleFullScreen";
        getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_F11, 0), actionKey);
        getRootPane().getActionMap().put(actionKey, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent ev) {
                toggleFullScreen();
            }
        });
    }

    private void initMenuBar() {
        this.menuBar = new JMenuBar();
        this.menuBar.setBorder(BorderFactory.createEmptyBorder(1, 2, 1, 2));
        // 适配屏幕菜单项
        fitToScreenItem = new JCheckBoxMenuItem(new AbstractAction("适配屏幕") {
            @Override
            public void actionPerformed(ActionEvent ev) {
                applyFitToScreen(!fitToScreenActivated.get());
            }
        });
        // 保持宽高比菜单项
        keepAspectRatioItem = new JCheckBoxMenuItem(new AbstractAction("保持宽高比") {
            @Override
            public void actionPerformed(ActionEvent ev) {
                keepAspectRatioActivated.set(!keepAspectRatioActivated.get());
                keepAspectRatioItem.setSelected(keepAspectRatioActivated.get());
                refreshFitToScreen();
            }
        });
        keepAspectRatioItem.setEnabled(false);
        // 全屏菜单项: 小分辨率屏幕上隐藏系统标题栏/工具栏/状态栏,让远程画面占满屏幕
        fullScreenItem = new JCheckBoxMenuItem(new AbstractAction("全屏 (F11)") {
            @Override
            public void actionPerformed(ActionEvent ev) {
                toggleFullScreen();
            }
        });
        // 会话配置
        JMenuItem sessionConfigItem = new JMenuItem(RemoteClient.getRemoteClient().getController().createCaptureConfigurationAction());
        // 压缩设置
        JMenuItem compressionConfigItem = new JMenuItem(RemoteClient.getRemoteClient().getController().createCompressionConfigurationAction());
        // Win+E：被控端非锁屏时由 Robot 模拟组合键打开资源管理器
        this.sendWinEItem = new JMenuItem(new AbstractAction("Win+E") {
            @Override
            public void actionPerformed(ActionEvent ev) {
                fireOnKeyPressed(CmdKeyControl.WIN_E_KEY_CODE, ' ');
                fireOnKeyReleased(CmdKeyControl.WIN_E_KEY_CODE, ' ');
            }
        });
        // 发送 SAS(Ctrl+Alt+Del)：被控机策略要求按 Ctrl+Alt+Del 才显示登录/密码界面时使用
        this.sendSasItem = new JMenuItem(new AbstractAction("Ctrl+Alt+Delete") {
            @Override
            public void actionPerformed(ActionEvent ev) {
                fireOnKeyPressed(CmdKeyControl.SAS_KEY_CODE, ' ');
                fireOnKeyReleased(CmdKeyControl.SAS_KEY_CODE, ' ');
            }
        });
        // 被控端系统类型未知或非 Windows 时禁用快捷指令，建立会话后在 launch 中按被控端系统启用
        sendWinEItem.setEnabled(false);
        sendSasItem.setEnabled(false);

        // 菜单分组: 适配屏幕/保持宽高比/全屏为同一组
        this.optionsMenu = new JMenu("选项");
        // 菜单关闭后把焦点还给远程画面，保证后续按键继续走远程转发。
        optionsMenu.addMenuListener(new MenuListener() {
            @Override
            public void menuSelected(MenuEvent e) {
            }

            @Override
            public void menuDeselected(MenuEvent e) {
                requestCaptureFocus();
            }

            @Override
            public void menuCanceled(MenuEvent e) {
                requestCaptureFocus();
            }
        });
        optionsMenu.add(fitToScreenItem);
        optionsMenu.add(keepAspectRatioItem);
        optionsMenu.add(fullScreenItem);
        optionsMenu.addSeparator();
        optionsMenu.add(sessionConfigItem);
        optionsMenu.add(compressionConfigItem);
        optionsMenu.addSeparator();
        // 快捷指令统一放在选项菜单最下方
        optionsMenu.add(sendWinEItem);
        optionsMenu.add(sendSasItem);
        menuBar.add(optionsMenu);
        //发送win键
        this.windowsKeyToggleButton = createToggleButton(createSendWindowsKeyAction());
        menuBar.add(windowsKeyToggleButton);
        menuBar.add(Box.createHorizontalStrut(5));
        this.ctrlKeyToggleButton = createToggleButton(createSendCtrlKeyAction());
        menuBar.add(ctrlKeyToggleButton);
        menuBar.add(Box.createHorizontalStrut(5));
        //粘贴板按钮
        if (EmptyUtils.isNotEmpty(RemoteClient.getRemoteClient().getClipboardServer())) {
            JPanel buttonPanel = new JPanel();
            buttonPanel.setLayout(new BoxLayout(buttonPanel, BoxLayout.X_AXIS));
            this.reqClipboardButton = createButton(RemoteClient.getRemoteClient().getController().createRequireRemoteClipboardAction());
            this.sendClipboardButton = createButton(RemoteClient.getRemoteClient().getController().createSendLoacalClibboardAction());
            buttonPanel.add(reqClipboardButton);
            buttonPanel.add(Box.createHorizontalStrut(5));
            buttonPanel.add(sendClipboardButton);
            menuBar.add(buttonPanel);
        }
        //重置捕获按钮
        menuBar.add(Box.createHorizontalStrut(5));
        JButton resetCaptureButton = createButton(RemoteClient.getRemoteClient().getController().createResetAction());
        menuBar.add(resetCaptureButton);
        this.setJMenuBar(menuBar);
    }

    private JMenu createScreenSelectionMenu(int screenNum) {
        this.selectScreenMenu = new JMenu("屏幕切换");
        // 独立菜单关闭后同样把焦点还给远程画面
        selectScreenMenu.addMenuListener(new MenuListener() {
            @Override
            public void menuSelected(MenuEvent e) {
            }

            @Override
            public void menuDeselected(MenuEvent e) {
                requestCaptureFocus();
            }

            @Override
            public void menuCanceled(MenuEvent e) {
                requestCaptureFocus();
            }
        });
        ButtonGroup screenGroup = new ButtonGroup();
        for (int i = 0; i < screenNum; i++) {
            JRadioButtonMenuItem screenItem = new JRadioButtonMenuItem("屏幕 " + (i + 1));
            final int screenIndex = i;
            screenItem.addActionListener(e -> RemoteClient.getRemoteClient().getController().sendScreenSelect(screenIndex));
            screenGroup.add(screenItem);
            selectScreenMenu.add(screenItem);
        }
        return selectScreenMenu;
    }

    private Action createSendWindowsKeyAction() {
        final Action sendWindowsKey = new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent ev) {
                if (windowsKeyActivated.get()) {
                    fireOnKeyReleased(VK_WINDOWS, ' ');
                } else {
                    fireOnKeyPressed(VK_WINDOWS, ' ');
                }
                windowsKeyActivated.set(!windowsKeyActivated.get());
            }
        };
        sendWindowsKey.putValue(Action.SHORT_DESCRIPTION, "发送win键(mac的command)");
        sendWindowsKey.putValue(Action.SMALL_ICON, getOrCreateIcon("win.png", TOOLBAR_ICON_SIZE));
        return sendWindowsKey;
    }

    private Action createSendCtrlKeyAction() {
        final Action sendCtrlKey = new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent ev) {
                if (ctrlKeyActivated.get()) {
                    fireOnKeyReleased(VK_CONTROL, ' ');
                } else {
                    fireOnKeyPressed(VK_CONTROL, ' ');
                }
                ctrlKeyActivated.set(!ctrlKeyActivated.get());
            }
        };
        sendCtrlKey.putValue(Action.SHORT_DESCRIPTION, "发送ctrl键");
        sendCtrlKey.putValue(Action.SMALL_ICON, getOrCreateIcon("ctrl.png", TOOLBAR_ICON_SIZE));
        return sendCtrlKey;
    }


    public final void transferClipboarButton(final boolean enabled) {
        // 可能从 Netty/剪贴板 IO 线程调用;按钮在未配置 clipboardServer 时不会创建,需判空。
        SwingUtilities.invokeLater(() -> {
            if (sendClipboardButton != null) {
                sendClipboardButton.setEnabled(enabled);
            }
            if (reqClipboardButton != null) {
                reqClipboardButton.setEnabled(enabled);
            }
        });
    }

    protected JToggleButton createToggleButton(Action action) {
        final JToggleButton button = new JToggleButton();
        addButtonProperties(action, button);
        return button;
    }

    private JButton createButton(Action action) {
        final JButton button = new JButton();
        addButtonProperties(action, button);
        return button;
    }

    private void addButtonProperties(Action action, AbstractButton button) {
        button.setMargin(new Insets(1, 1, 1, 1));
        button.setHideActionText(true);
        button.setAction(action);
        button.setFocusable(false);
        button.setDisabledIcon(null);
        button.setSelected(false);
        button.setVisible(true);
    }

    private void initListeners() {
        addFocusListeners();
        addKeyListeners();
        addMouseListeners();
        addResizeListener();
        addMinMaximizedListener();
    }

    private void initStatusBar() {
        final StatusBar statusBar = new StatusBar();
        final Component horizontalStrut = Box.createHorizontalStrut(20);
        statusBar.add(horizontalStrut);
        for (Counter<?> counter : counters) {
            statusBar.addSeparator();
            statusBar.addCounter(counter, counter.getWidth());
        }
        statusBar.addSeparator();
        statusBar.addRamInfo();
        statusBar.addSeparator();
        statusBar.addConnectionDuration();
        statusBar.add(horizontalStrut);
        statusBar.add(Box.createHorizontalStrut(10));
        add(statusBar, BorderLayout.SOUTH);
        this.statusBar = statusBar;
        updateInputLocale();
        startInputLocaleTimer();
    }

    private void startInputLocaleTimer() {
        if (inputLocaleTimer == null) {
            inputLocaleTimer = new Timer(5000, e -> updateInputLocale());
        }
        if (!inputLocaleTimer.isRunning()) {
            inputLocaleTimer.start();
        }
    }

    private void stopInputLocaleTimer() {
        if (inputLocaleTimer != null) {
            inputLocaleTimer.stop();
            inputLocaleTimer = null;
        }
    }

    private void updateInputLocale() {
        String currentKeyboardLayout = InputContext.getInstance().getLocale().toString();
        if (!currentKeyboardLayout.equals(statusBar.getKeyboardLayout())) {
            statusBar.setKeyboardLayout(currentKeyboardLayout);
        }
    }

    private void addFocusListeners() {
        // 窗口级失焦（Alt+Tab 切到其他程序）时释放远程按键；重新激活时把键盘焦点拉回远程画面。
        addWindowFocusListener(new WindowAdapter() {
            @Override
            public void windowLostFocus(WindowEvent ev) {
                releaseAllKeys();
            }

            @Override
            public void windowGainedFocus(WindowEvent ev) {
                requestCaptureFocus();
            }
        });
        // 窗口内部焦点离开画布（例如打开菜单）时同样释放按键，避免远端卡键。
        screenPannel.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent ev) {
                releaseAllKeys();
            }
        });
    }

    /**
     * 释放所有远程按键并同步重置工具栏上的 Win/Ctrl 切换状态。
     */
    private void releaseAllKeys() {
        fireOnKeyReleased(-1, Character.MIN_VALUE);
        if (windowsKeyActivated.getAndSet(false) && windowsKeyToggleButton != null) {
            windowsKeyToggleButton.setSelected(false);
        }
        if (ctrlKeyActivated.getAndSet(false) && ctrlKeyToggleButton != null) {
            ctrlKeyToggleButton.setSelected(false);
        }
    }

    /**
     * 让远程画面重新获得键盘焦点，确保后续按键由 CanvasPannel 捕获。
     */
    private void requestCaptureFocus() {
        if (screenPannel == null) {
            return;
        }
        SwingUtilities.invokeLater(() -> {
            if (isShowing()) {
                screenPannel.requestFocusInWindow();
            }
        });
    }

    private void addMouseListeners() {
        screenPannel.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent ev) {
                // 点击远程画面时确保键盘焦点在捕获组件上（不依赖窗口激活时系统自动分配焦点）。
                screenPannel.requestFocusInWindow();
                final int x = ev.getX();
                final int y = ev.getY();
                if (letterboxActive) {
                    // 全屏保持宽高比时的留边区域不属于远程画面：在留边内按下不向远端发送鼠标按下，
                    // 后续拖动/抬起按是否真正转发过按下决定是否转发，避免远端出现未配对的鼠标事件。
                    if (!isInsideLetterboxImage(x, y)) {
                        return;
                    }
                }
                forwardedMouseButtons.add(ev.getButton());
                fireOnMousePressed(x, y, ev.getButton());
            }

            @Override
            public void mouseReleased(MouseEvent ev) {
                if (!forwardedMouseButtons.remove(ev.getButton())) {
                    return;
                }
                fireOnMouseReleased(ev.getX(), ev.getY(), ev.getButton());
            }
        });

        screenPannel.addMouseMotionListener(new MouseMotionListener() {
            @Override
            public void mouseDragged(MouseEvent ev) {
                if (letterboxActive && forwardedMouseButtons.isEmpty()) {
                    return;
                }
                fireOnMouseMove(ev.getX(), ev.getY());
            }

            @Override
            public void mouseMoved(MouseEvent ev) {
                if (letterboxActive && !isInsideLetterboxImage(ev.getX(), ev.getY())) {
                    return;
                }
                fireOnMouseMove(ev.getX(), ev.getY());
            }
        });

        screenPannel.addMouseWheelListener(ev -> {
            if (letterboxActive && !isInsideLetterboxImage(ev.getX(), ev.getY())) {
                return;
            }
            fireOnMouseWheeled(ev.getX(), ev.getY(), ev.getWheelRotation());
        });
    }

    private boolean isInsideLetterboxImage(int x, int y) {
        return x >= fitImageOffsetX && x < fitImageOffsetX + fitImageWidth
                && y >= fitImageOffsetY && y < fitImageOffsetY + fitImageHeight;
    }

    private void addKeyListeners() {
        // 监听器挂在真正持有焦点的画布上，而不是 JFrame 上，避免焦点落到子组件后丢键。
        screenPannel.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent ev) {
                if (shouldIgnoreImeKey(ev)) {
                    return;
                }
                if (ev.getKeyCode() == KeyEvent.VK_F11) {
                    ev.consume();
                    toggleFullScreen();
                    return;
                }
                fireOnKeyPressed(ev.getKeyCode(), ev.getKeyChar());
                ev.consume();
            }

            @Override
            public void keyReleased(KeyEvent ev) {
                if (shouldIgnoreImeKey(ev)) {
                    return;
                }
                if (ev.getKeyCode() == KeyEvent.VK_F11) {
                    ev.consume();
                    return;
                }
                fireOnKeyReleased(ev.getKeyCode(), ev.getKeyChar());
                ev.consume();
            }
        });
    }

    /**
     * 关闭输入法支持后理论上不应再出现 VK_PROCESSKEY；若个别输入法仍抢占按键，丢弃该事件并释放全部按键，
     * 防止把 229 当成普通键码下发或在远端留下卡住的修饰键。
     */
    private boolean shouldIgnoreImeKey(KeyEvent ev) {
        if (ev.getKeyCode() != VK_PROCESSKEY) {
            return false;
        }
        if (ev.getID() == KeyEvent.KEY_PRESSED) {
            Log.warn("IME intercepted key event on remote screen, releasing all remote keys");
            releaseAllKeys();
        }
        ev.consume();
        return true;
    }

    private void addResizeListener() {
        addComponentListener(new ComponentAdapter() {
            private Timer resizeTimer;

            @Override
            public void componentResized(ComponentEvent ev) {
                if (resizeTimer != null) {
                    resizeTimer.stop();
                }
                resizeTimer = new Timer(500, e -> {
                    if (fitToScreenActivated.get()) {
                        refreshFitToScreen();
                    } else {
                        resetCanvas();
                    }
                });
                resizeTimer.setRepeats(false);
                resizeTimer.start();
            }
        });
    }

    private void addMinMaximizedListener() {
        addWindowStateListener(event -> isImmutableWindowsSize.set((event.getNewState() & Frame.ICONIFIED) == Frame.ICONIFIED || (event.getNewState() & Frame.MAXIMIZED_BOTH) == Frame.MAXIMIZED_BOTH));
    }

    public boolean getFitToScreenActivated() {
        return fitToScreenActivated.get();
    }

    public boolean getKeepAspectRatioActivated() {
        return keepAspectRatioActivated.get();
    }

    public double getxFactor() {
        return xFactor;
    }

    public double getyFactor() {
        return yFactor;
    }

    public Dimension getCanvas() {
        return canvas;
    }

    public CanvasPannel getScreenPannel() {
        return screenPannel;
    }

    public void launch(final int screenNum, final boolean controlledWindows) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> launch(screenNum, controlledWindows));
            return;
        }
        if (sessionTimer != null) {
            sessionTimer.stop();
            sessionTimer = null;
        }
        // 快捷指令仅支持 Windows 被控端
        sendWinEItem.setEnabled(controlledWindows);
        sendSasItem.setEnabled(controlledWindows);
        // 屏幕切换与适配屏幕/保持宽高比/全屏同组，放在该组最后
        if (selectScreenMenu != null && selectScreenMenu.getParent() != null) {
            selectScreenMenu.getParent().remove(selectScreenMenu);
        }
        if (screenNum > 0) {
            selectScreenMenu = createScreenSelectionMenu(screenNum);
            int insertIndex = optionsMenu.getPopupMenu().getComponentIndex(fullScreenItem) + 1;
            optionsMenu.insert(selectScreenMenu, insertIndex);
        }
        long sessionStartTime = Instant.now().getEpochSecond();
        sessionTimer = new Timer(1000, e -> {
            final long seconds = Instant.now().getEpochSecond() - sessionStartTime;
            statusBar.setSessionDuration(format("%02d:%02d:%02d", seconds / 3600, (seconds % 3600) / 60, seconds % 60));
        });
        sessionTimer.start();
        if (EmptyUtils.isNotEmpty(RemoteClient.getRemoteClient().getClipboardServer())) {
            if (sendClipboardButton != null) {
                sendClipboardButton.setEnabled(true);
            }
            if (reqClipboardButton != null) {
                reqClipboardButton.setEnabled(true);
            }
        }
        this.setVisible(true);
        startInputLocaleTimer();
        requestCaptureFocus();
    }

    public void close() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::close);
            return;
        }
        if (sessionTimer != null) {
            sessionTimer.stop();
            sessionTimer = null;
        }
        stopInputLocaleTimer();
        if (fullScreenActive) {
            exitFullScreen();
        }
        this.setVisible(false);
        this.dispose();
    }


    /**
     * 由解压线程请求重算缩放参数:合并短时间内重复请求,统一投递到 EDT 执行。
     */
    public void requestComputeScaleFactors(final int sourceWidth, final int sourceHeight, final boolean keepAspectRatio) {
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            return;
        }
        pendingScaleRequest.set(new ScaleRequest(sourceWidth, sourceHeight, keepAspectRatio));
        if (scaleRequestPending.compareAndSet(false, true)) {
            SwingUtilities.invokeLater(this::drainPendingScaleRequests);
        }
    }

    private void drainPendingScaleRequests() {
        try {
            ScaleRequest request;
            while ((request = pendingScaleRequest.getAndSet(null)) != null) {
                computeScaleFactors(request.sourceWidth, request.sourceHeight, request.keepAspectRatio);
            }
        } finally {
            scaleRequestPending.set(false);
            if (pendingScaleRequest.get() != null && scaleRequestPending.compareAndSet(false, true)) {
                SwingUtilities.invokeLater(this::drainPendingScaleRequests);
            }
        }
    }

    public void computeScaleFactors(final int sourceWidth, final int sourceHeight, final boolean keepAspectRatio) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> computeScaleFactors(sourceWidth, sourceHeight, keepAspectRatio));
            return;
        }
        Log.debug(format("ComputeScaleFactors for w: %d h: %d", sourceWidth, sourceHeight));
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            return;
        }
        // 用视口可用区域计算画布,而不是滚动面板外框尺寸:外框含边框/滚动条,算出的画布会略大于视口,
        // 面板一旦比视口大,滚动条就会出现
        final Dimension viewportSize = screenPanelWrapper.getViewport().getExtentSize();
        // 全屏切换/窗口刚显示时布局可能尚未完成,视口还是 0 尺寸;此时放弃计算,等布局完成后重算,
        // 否则会把画布和缩放因子算成 1x1/极小值,导致鼠标命中区域和远端坐标全部错乱。
        if (viewportSize.width <= OFFSET || viewportSize.height <= OFFSET) {
            return;
        }
        final int canvasWidth = viewportSize.width - OFFSET;
        final int canvasHeight = viewportSize.height - OFFSET;
        // 全屏 + 保持宽高比时，窗口尺寸由显示器决定，不能再像窗口模式那样调用 resizeWindow/setSize 改窗口，
        // 否则会破坏独占全屏窗口尺寸，画布/缩放因子/输入坐标全部错乱。
        // 这里改为画布铺满视口、远程画面按统一比例居中缩放（上下或左右留边）。
        if (fullScreenActive && keepAspectRatio) {
            applyFullScreenAspectFit(sourceWidth, sourceHeight, canvasWidth, canvasHeight);
            return;
        }
        letterboxActive = false;
        canvas = new Dimension(canvasWidth, canvasHeight);
        xFactor = canvasWidth / (double) sourceWidth;
        yFactor = canvasHeight / (double) sourceHeight;
        if (keepAspectRatio && abs(xFactor - yFactor) > 0.01) {
            resizeWindow(sourceWidth, sourceHeight);
        }
    }

    /**
     * 全屏保持宽高比布局：画布仍占满可用区域，远程画面按统一缩放比例居中绘制。
     * 鼠标坐标由 scaleXPosition/scaleYPosition 先减去留边偏移再按统一比例映射到远端。
     */
    private void applyFullScreenAspectFit(final int sourceWidth, final int sourceHeight, final int areaWidth, final int areaHeight) {
        final double scale = Math.min(areaWidth / (double) sourceWidth, areaHeight / (double) sourceHeight);
        fitImageWidth = Math.max(1, Math.min(areaWidth, (int) Math.round(sourceWidth * scale)));
        fitImageHeight = Math.max(1, Math.min(areaHeight, (int) Math.round(sourceHeight * scale)));
        fitImageOffsetX = Math.max(0, (areaWidth - fitImageWidth) / 2);
        fitImageOffsetY = Math.max(0, (areaHeight - fitImageHeight) / 2);
        canvas = new Dimension(areaWidth, areaHeight);
        xFactor = fitImageWidth / (double) sourceWidth;
        yFactor = fitImageHeight / (double) sourceHeight;
        letterboxActive = true;
    }

    /**
     * 重新计算并应用“适配屏幕”布局(在 EDT 上执行)。
     * <p>
     * 画面是差量发送的,静止桌面可能长时间没有新帧到达,所以切换适配屏幕、保持宽高比或窗口尺寸变化后,
     * 不能等下一帧的 onDeCompressed 来更新面板尺寸,必须在这里主动重算并同步。
     */
    private void refreshFitToScreen() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::refreshFitToScreen);
            return;
        }
        if (!fitToScreenActivated.get()) {
            // 退出适配模式:恢复按需滚动条,面板恢复为源画面尺寸
            letterboxActive = false;
            screenPanelWrapper.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED);
            screenPanelWrapper.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED);
            resetCanvas();
            resetFactors();
            screenPannel.refreshFitLayout();
            return;
        }
        // 适配模式下禁用滚动条:视口始终是完整可用区域,画布尺寸不会因滚动条出现/消失而抖动,
        // 面板按画布尺寸设置后也永远不会撑出滚动条
        screenPanelWrapper.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        screenPanelWrapper.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER);
        screenPanelWrapper.doLayout(); // 立即让视口占满整个滚动面板,后面读到的 extentSize 才是准确的
        final Dimension extent = screenPanelWrapper.getViewport().getExtentSize();
        if (extent.width <= OFFSET || extent.height <= OFFSET) {
            // 窗口/全屏布局尚未完成，保留旧画布尺寸，等待过渡结束后的布局重算
            return;
        }
        final BufferedImage image = screenPannel.getCaptureImage();
        if (image == null) {
            return;
        }
        resetCanvas();
        computeScaleFactors(image.getWidth(), image.getHeight(), keepAspectRatioActivated.get());
        screenPannel.refreshFitLayout();
        screenPanelWrapper.getViewport().setViewPosition(new Point(0, 0));
    }

    /**
     * 统一设置「适配屏幕」状态并同步菜单勾选、宽高比可用性与画面布局。
     */
    private void applyFitToScreen(final boolean activate) {
        fitToScreenActivated.set(activate);
        if (fitToScreenItem != null) {
            fitToScreenItem.setSelected(activate);
        }
        if (keepAspectRatioItem != null) {
            keepAspectRatioItem.setEnabled(activate);
        }
        refreshFitToScreen();
    }

    /**
     * 切换全屏: 隐藏系统标题栏、顶部工具栏与底部状态栏,让远程画面占满整块屏幕,
     * 适合分辨率较小的电脑远程控制时避免窗口装饰挤占可用高度。
     */
    private void toggleFullScreen() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::toggleFullScreen);
            return;
        }
        if (fullScreenActive) {
            exitFullScreen();
        } else {
            enterFullScreen();
        }
    }

    private void enterFullScreen() {
        if (fullScreenActive) {
            return;
        }
        fullScreenActive = true;
        windowedBounds = getBounds();
        windowedExtendedState = getExtendedState();
        windowedFitToScreen = fitToScreenActivated.get();
        if (fullScreenItem != null) {
            fullScreenItem.setSelected(true);
        }
        setJMenuBar(null);
        if (statusBar != null) {
            statusBar.setVisible(false);
        }
        GraphicsDevice device = getGraphicsConfiguration().getDevice();
        if (device.isFullScreenSupported()) {
            device.setFullScreenWindow(this);
        } else {
            // 不支持独占全屏的平台上退化为最大化并隐藏工具栏/状态栏
            setExtendedState(JFrame.MAXIMIZED_BOTH);
        }
        // 必须先同步完成根面板/滚动面板布局，再读取视口尺寸计算适配缩放；
        // 否则会拿切换前的旧视口（甚至零视口）算出错误画布，导致全屏后鼠标区域和远端坐标错乱。
        revalidate();
        validate();
        applyFitToScreen(true);
        repaint();
        settleFullScreenTransition();
    }

    private void exitFullScreen() {
        if (!fullScreenActive) {
            return;
        }
        GraphicsDevice device = getGraphicsConfiguration().getDevice();
        if (device.getFullScreenWindow() == this) {
            device.setFullScreenWindow(null);
        }
        fullScreenActive = false;
        setJMenuBar(menuBar);
        if (statusBar != null) {
            statusBar.setVisible(true);
        }
        if (windowedExtendedState != 0) {
            setExtendedState(windowedExtendedState);
        } else if (windowedBounds != null) {
            setExtendedState(JFrame.NORMAL);
            setBounds(windowedBounds);
        }
        // 与进入全屏相同：先完成布局再按恢复后的窗口视口重算适配尺寸
        revalidate();
        validate();
        applyFitToScreen(windowedFitToScreen);
        if (fullScreenItem != null) {
            fullScreenItem.setSelected(false);
        }
        repaint();
        settleFullScreenTransition();
    }

    /**
     * 全屏切入/退出后，系统窗口尺寸变化可能晚于本次 Java 布局完成。延迟补一次布局、适配计算和焦点请求，
     * 保证画布尺寸/缩放因子与最终视口一致，并把键盘焦点重新交回远程画面（避免全屏后鼠标坐标错乱、按键无响应）。
     */
    private void settleFullScreenTransition() {
        requestCaptureFocus();
        Timer settleTimer = new Timer(150, e -> {
            ((Timer) e.getSource()).stop();
            if (!isShowing()) {
                return;
            }
            revalidate();
            validate();
            if (fitToScreenActivated.get()) {
                refreshFitToScreen();
            }
            repaint();
            requestCaptureFocus();
        });
        settleTimer.setRepeats(false);
        settleTimer.start();
    }

    private void resizeWindow(int sourceWidth, int sourceHeight) {
        Log.debug("%s", () -> format("Resize  W:H %d:%d x:y %f:%f", this.getWidth(), this.getHeight(), xFactor, yFactor));
        int menuHeight = this.getHeight() - canvas.height;
        final Rectangle maximumWindowBounds = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        if (xFactor < yFactor) {
            if ((sourceWidth * yFactor) + OFFSET < maximumWindowBounds.width) {
                xFactor = yFactor;
                this.setSize((int) (sourceWidth * xFactor) + OFFSET, this.getHeight());
            } else {
                yFactor = xFactor;
                this.setSize(this.getWidth(), (int) (sourceHeight * yFactor) + menuHeight + OFFSET);
            }
        } else {
            if ((sourceHeight * xFactor) + menuHeight + OFFSET < maximumWindowBounds.height) {
                yFactor = xFactor;
                this.setSize(this.getWidth(), (int) (sourceHeight * yFactor) + menuHeight + OFFSET);
            } else {
                xFactor = yFactor;
                this.setSize((int) (sourceWidth * xFactor) + OFFSET, this.getHeight());
            }
        }
        Log.debug("%s", () -> format("Resized W:H %d:%d x:y %f:%f", this.getWidth(), this.getHeight(), xFactor, yFactor));
    }

    private void resetFactors() {
        xFactor = DEFAULT_FACTOR;
        yFactor = DEFAULT_FACTOR;
    }

    void resetCanvas() {
        canvas = null;
    }

    private void fireOnMouseMove(int x, int y) {
        listeners.getListeners().forEach(listener -> listener.onMouseMove(scaleXPosition(x), scaleYPosition(y)));
    }

    private void fireOnMousePressed(int x, int y, int button) {
        listeners.getListeners().forEach(listener -> listener.onMousePressed(scaleXPosition(x), scaleYPosition(y), button));
    }

    private void fireOnMouseReleased(int x, int y, int button) {
        listeners.getListeners().forEach(listener -> listener.onMouseReleased(scaleXPosition(x), scaleYPosition(y), button));
    }

    private void fireOnMouseWheeled(int x, int y, int rotations) {
        listeners.getListeners().forEach(listener -> listener.onMouseWheeled(scaleXPosition(x), scaleYPosition(y), rotations));
    }

    private int scaleYPosition(int y) {
        if (letterboxActive) {
            // 鼠标拖出画面进入留边时夹到画面边缘，保证按下/拖动/抬起始终成对下发，不会让远端按键卡住
            y = Math.max(0, Math.min(Math.max(1, fitImageHeight) - 1, y - fitImageOffsetY));
        }
        return (int) Math.round(y / yFactor);
    }

    private int scaleXPosition(int x) {
        if (letterboxActive) {
            x = Math.max(0, Math.min(Math.max(1, fitImageWidth) - 1, x - fitImageOffsetX));
        }
        return (int) Math.round(x / xFactor);
    }

    private void fireOnKeyPressed(int keyCode, char keyChar) {
        listeners.getListeners().forEach(listener -> listener.onKeyPressed(keyCode, keyChar));
    }

    private void fireOnKeyReleased(int keyCode, char keyChar) {
        listeners.getListeners().forEach(listener -> listener.onKeyReleased(keyCode, keyChar));
    }

    class CanvasPannel extends JPanel {

        private int captureWidth = -1;
        private int captureHeight = -1;

        private transient volatile BufferedImage captureImage;

        /**
         * 只保留最新一帧:EDT 来不及绘制时旧帧直接丢弃,避免 invokeLater 队列无限堆积。
         */
        private final AtomicReference<BufferedImage> pendingImage = new AtomicReference<>();

        private final AtomicBoolean repaintScheduled = new AtomicBoolean(false);

        CanvasPannel() {
            setOpaque(true);
        }

        @Override
        protected void paintComponent(Graphics g) {
            // 与解压线程写 prevBuffer 使用同一把锁,防止绘制过程中字节数组被下一帧原地修改。
            synchronized (this) {
                super.paintComponent(g);
                final BufferedImage image = captureImage;
                if (image == null) {
                    return;
                }
                if (fitToScreenActivated.get()) {
                    // 适配模式下,面板尺寸已经同步为缩放后的画布尺寸(见 updatePanelSize),这里把画面缩放到面板自身大小。
                    // 面板必须和缩放后的显示尺寸等大;如果仍按源画面尺寸(1920x1080)设置,面板会比视口大,滚动条就会出现。
                    final int width = getWidth();
                    final int height = getHeight();
                    if (width <= 0 || height <= 0) {
                        return;
                    }
                    final Graphics2D g2 = (Graphics2D) g;
                    final Object oldInterpolation = g2.getRenderingHint(RenderingHints.KEY_INTERPOLATION);
                    g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    if (letterboxActive) {
                        // 全屏 + 保持宽高比：按统一比例居中绘制，四周留边，不能用拉伸填满整个画布
                        g2.drawImage(image, fitImageOffsetX, fitImageOffsetY, fitImageWidth, fitImageHeight, null);
                    } else {
                        g2.drawImage(image, 0, 0, width, height, null);
                    }
                    if (oldInterpolation != null) {
                        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, oldInterpolation);
                    }
                } else {
                    g.drawImage(image, 0, 0, this);
                }
            }
        }

        void onCaptureUpdated(final BufferedImage image) {
            pendingImage.set(image);
            if (repaintScheduled.compareAndSet(false, true)) {
                SwingUtilities.invokeLater(this::applyPendingImage);
            }
        }

        private void applyPendingImage() {
            try {
                final BufferedImage image = pendingImage.getAndSet(null);
                if (image != null) {
                    captureImage = image;
                    updatePanelSize(image);
                    repaint();
                }
            } finally {
                repaintScheduled.set(false);
            }
            // 处理期间若又到了新帧,补一次调度,保证最新帧一定会被绘制
            if (pendingImage.get() != null && repaintScheduled.compareAndSet(false, true)) {
                SwingUtilities.invokeLater(this::applyPendingImage);
            }
        }

        /**
         * 适配屏幕时面板尺寸取缩放后的画布尺寸,否则取源画面尺寸(可滚动查看原始大小)。
         */
        private void updatePanelSize(final BufferedImage image) {
            final Dimension scaled = canvas;
            final boolean fit = fitToScreenActivated.get() && scaled != null && scaled.width > 0 && scaled.height > 0;
            final int targetWidth = fit ? scaled.width : image.getWidth();
            final int targetHeight = fit ? scaled.height : image.getHeight();
            if (captureWidth != targetWidth || captureHeight != targetHeight) {
                captureWidth = targetWidth;
                captureHeight = targetHeight;
                final Dimension size = new Dimension(targetWidth, targetHeight);
                setSize(size);
                setPreferredSize(size);
                revalidate();
            }
        }

        BufferedImage getCaptureImage() {
            return captureImage;
        }

        /**
         * 立即按当前 fit/canvas 状态同步面板尺寸并重绘(供菜单切换、窗口尺寸变化时在 EDT 上调用)。
         */
        void refreshFitLayout() {
            final BufferedImage image = captureImage;
            if (image == null) {
                return;
            }
            updatePanelSize(image);
            revalidate();
            repaint();
        }
    }
}
