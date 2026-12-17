package io.github.springstudent.dekstop.client.core;

import io.github.springstudent.dekstop.client.RemoteClient;
import io.github.springstudent.dekstop.client.bean.Listeners;
import io.github.springstudent.dekstop.client.bean.RepeatingReleasedEventsFixer;
import io.github.springstudent.dekstop.client.bean.StatusBar;
import io.github.springstudent.dekstop.client.monitor.Counter;
import io.github.springstudent.dekstop.common.remote.RemoteScreenListener;
import io.github.springstudent.dekstop.common.log.Log;
import io.github.springstudent.dekstop.common.utils.EmptyUtils;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.im.InputContext;
import java.awt.image.BufferedImage;
import java.time.Instant;
import java.util.ArrayList;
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
     * 顶部工具栏图标边长: 原图 24px 偏大,缩到 16px 降低工具栏高度,给远程画面留出更多空间。
     */
    public static final int TOOLBAR_ICON_SIZE = 16;

    private transient Listeners<RemoteScreenListener> listeners = new Listeners();

    private ArrayList<Counter<?>> counters = new ArrayList<>();

    private static final int DEFAULT_FACTOR = 1;
    private double xFactor = DEFAULT_FACTOR;
    private double yFactor = DEFAULT_FACTOR;

    private StatusBar statusBar;
    private volatile Dimension canvas;

    private CanvasPannel screenPannel;

    private JScrollPane screenPanelWrapper;

    private Timer sessionTimer;

    private JButton reqClipboardButton;

    private JButton sendClipboardButton;

    private JToggleButton windowsKeyToggleButton;

    private JToggleButton ctrlKeyToggleButton;

    private JMenu optionsMenu;

    private JMenu selectScreenMenu;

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
        //allows for seeing the TAB with a regular KEY listener ...
        setFocusTraversalKeysEnabled(false);
        initMenuBar();
        initListeners();
        initStatusBar();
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
        screenPannel.setFocusable(false);
        this.screenPanelWrapper = new JScrollPane(screenPannel);
        this.add(screenPanelWrapper, BorderLayout.CENTER);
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

        // 菜单分组
        this.optionsMenu = new JMenu("选项");
        optionsMenu.add(fullScreenItem);
        optionsMenu.addSeparator();
        optionsMenu.add(fitToScreenItem);
        optionsMenu.add(keepAspectRatioItem);
        optionsMenu.addSeparator();
        optionsMenu.add(sessionConfigItem);
        optionsMenu.add(compressionConfigItem);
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
        addFocusListener();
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
        new Timer(5000, e -> updateInputLocale()).start();
    }

    private void updateInputLocale() {
        String currentKeyboardLayout = InputContext.getInstance().getLocale().toString();
        if (!currentKeyboardLayout.equals(statusBar.getKeyboardLayout())) {
            statusBar.setKeyboardLayout(currentKeyboardLayout);
        }
    }

    private void addFocusListener() {
        addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent ev) {
                fireOnKeyReleased(-1, Character.MIN_VALUE);
                if (windowsKeyActivated.get()) {
                    windowsKeyToggleButton.setSelected(false);
                    windowsKeyActivated.set(!windowsKeyActivated.get());
                }
                if (ctrlKeyActivated.get()) {
                    ctrlKeyToggleButton.setSelected(false);
                    ctrlKeyActivated.set(!ctrlKeyActivated.get());
                }
            }
        });
    }

    private void addMouseListeners() {
        screenPannel.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent ev) {
                fireOnMousePressed(ev.getX(), ev.getY(), ev.getButton());
            }

            @Override
            public void mouseReleased(MouseEvent ev) {
                fireOnMouseReleased(ev.getX(), ev.getY(), ev.getButton());
            }
        });

        screenPannel.addMouseMotionListener(new MouseMotionListener() {
            @Override
            public void mouseDragged(MouseEvent ev) {
                fireOnMouseMove(ev.getX(), ev.getY());
            }

            @Override
            public void mouseMoved(MouseEvent ev) {
                fireOnMouseMove(ev.getX(), ev.getY());
            }
        });

        screenPannel.addMouseWheelListener(ev -> {
            fireOnMouseWheeled(ev.getX(), ev.getY(), ev.getWheelRotation());
        });
    }

    private void addKeyListeners() {
        addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent ev) {
                if (ev.getKeyCode() == KeyEvent.VK_F11) {
                    ev.consume();
                    toggleFullScreen();
                    return;
                }
                fireOnKeyPressed(ev.getKeyCode(), ev.getKeyChar());
            }

            @Override
            public void keyReleased(KeyEvent ev) {
                if (ev.getKeyCode() == KeyEvent.VK_F11) {
                    ev.consume();
                    return;
                }
                fireOnKeyReleased(ev.getKeyCode(), ev.getKeyChar());
            }
        });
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

    public void launch(final int screenNum) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> launch(screenNum));
            return;
        }
        if (sessionTimer != null) {
            sessionTimer.stop();
            sessionTimer = null;
        }
        if (selectScreenMenu != null) {
            optionsMenu.remove(selectScreenMenu);
        }
        if (screenNum > 0) {
            this.optionsMenu.add(createScreenSelectionMenu(screenNum));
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
        if (!scaleRequestPending.compareAndSet(false, true)) {
            return;
        }
        SwingUtilities.invokeLater(() -> {
            try {
                computeScaleFactors(sourceWidth, sourceHeight, keepAspectRatio);
            } finally {
                scaleRequestPending.set(false);
            }
        });
    }

    public void computeScaleFactors(final int sourceWidth, final int sourceHeight, final boolean keepAspectRatio) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> computeScaleFactors(sourceWidth, sourceHeight, keepAspectRatio));
            return;
        }
        Log.debug(format("ComputeScaleFactors for w: %d h: %d", sourceWidth, sourceHeight));
        // 用视口可用区域计算画布,而不是滚动面板外框尺寸:外框含边框/滚动条,算出的画布会略大于视口,
        // 面板一旦比视口大,滚动条就会出现
        final Dimension viewportSize = screenPanelWrapper.getViewport().getExtentSize();
        final int canvasWidth = Math.max(1, viewportSize.width - OFFSET);
        final int canvasHeight = Math.max(1, viewportSize.height - OFFSET);
        canvas = new Dimension(canvasWidth, canvasHeight);
        xFactor = canvasWidth / (double) sourceWidth;
        yFactor = canvasHeight / (double) sourceHeight;
        if (keepAspectRatio && abs(xFactor - yFactor) > 0.01) {
            resizeWindow(sourceWidth, sourceHeight);
        }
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
        applyFitToScreen(true);
        revalidate();
        repaint();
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
        applyFitToScreen(windowedFitToScreen);
        if (fullScreenItem != null) {
            fullScreenItem.setSelected(false);
        }
        revalidate();
        repaint();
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
        return (int) Math.round(y / yFactor);
    }

    private int scaleXPosition(int x) {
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
                    g2.drawImage(image, 0, 0, width, height, null);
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
