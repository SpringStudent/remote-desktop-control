package io.github.springstudent.dekstop.client.core;

import io.github.springstudent.dekstop.client.RemoteClient;
import io.github.springstudent.dekstop.client.bean.Capture;
import io.github.springstudent.dekstop.client.compress.DeCompressorEngine;
import io.github.springstudent.dekstop.client.compress.DeCompressorEngineListener;
import io.github.springstudent.dekstop.client.monitor.*;
import io.github.springstudent.dekstop.client.utils.DialogFactory;
import io.github.springstudent.dekstop.common.bean.CompressionMethod;
import io.github.springstudent.dekstop.common.bean.Constants;
import io.github.springstudent.dekstop.common.bean.Gray8Bits;
import io.github.springstudent.dekstop.common.command.*;
import io.github.springstudent.dekstop.common.configuration.CaptureEngineConfiguration;
import io.github.springstudent.dekstop.common.configuration.CompressorEngineConfiguration;
import io.github.springstudent.dekstop.common.log.Log;
import io.github.springstudent.dekstop.common.remote.RemoteScreenListener;
import io.netty.channel.Channel;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import static io.github.springstudent.dekstop.client.utils.ImageUtilities.getOrCreateIcon;
import static io.github.springstudent.dekstop.common.command.CmdKeyControl.KeyState.PRESSED;
import static io.github.springstudent.dekstop.common.command.CmdKeyControl.KeyState.RELEASED;
import static java.lang.String.format;
import static java.lang.String.valueOf;
import static javax.swing.SwingConstants.HORIZONTAL;

/**
 * 控制方
 *
 * @author ZhouNing
 * @date 2024/12/9 8:39
 **/
public class RemoteController extends RemoteControll implements DeCompressorEngineListener, RemoteScreenListener {

    private String deviceCode;

    /**
     * 本次控制会话使用的远程设备密码,仅在控制成功(ResCapture.START)后随历史缓存
     */
    private String sessionPassword;

    private DeCompressorEngine deCompressorEngine;

    private CaptureEngineConfiguration captureEngineConfiguration;

    private CompressorEngineConfiguration compressorEngineConfiguration;

    private final Object prevBufferLOCK = new Object();

    private byte[] prevBuffer = null;

    private int prevWidth = -1;

    private int prevHeight = -1;

    private BitCounter receivedBitCounter;

    private TileCounter receivedTileCounter;

    private SkippedTileCounter skippedTileCounter;

    private MergedTileCounter mergedTileCounter;

    private CaptureCompressionCounter captureCompressionCounter;

    private CaptureRateCounter captureRateCounter;

    private ArrayList<Counter<?>> counters;

    private P2PManager p2pManager;

    /**
     * 鼠标移动合并:高回报率鼠标每次移动都发一条命令会产生大量小包,
     * 这里按固定间隔只发送最新坐标(按下/释放/滚轮前会先冲刷 pending 坐标以保证顺序)。
     */
    private static final long MOUSE_MOVE_FLUSH_INTERVAL_MS = 8;

    private final ScheduledExecutorService mouseMoveScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "MouseMoveFlush");
        t.setDaemon(true);
        return t;
    });

    private final Object mouseMoveLock = new Object();

    /**
     * 解压失败时请求全量复位帧的最小间隔,避免坏帧洪泛导致反复重配。
     */
    private static final long RESYNC_REQUEST_INTERVAL_MS = 500;

    private final AtomicLong lastResyncRequestTime = new AtomicLong(0);

    private int pendingMouseX;
    private int pendingMouseY;
    private boolean mouseMovePending;
    private boolean mouseMoveScheduled;

    public RemoteController() {
        p2pManager = new P2PManager();
        captureEngineConfiguration = new CaptureEngineConfiguration();
        compressorEngineConfiguration = new CompressorEngineConfiguration();
        deCompressorEngine = new DeCompressorEngine(this);
        deCompressorEngine.start(8);
        receivedBitCounter = new BitCounter("receivedBits", "网络宽带使用量");
        receivedBitCounter.start(1000);
        receivedTileCounter = new TileCounter("receivedTiles", "收到的块数量(缓存命中率)");
        receivedTileCounter.start(1000);
        skippedTileCounter = new SkippedTileCounter("skippedTiles", "跳过块的数量");
        skippedTileCounter.start(1000);
        mergedTileCounter = new MergedTileCounter("mergedTiles", "合并的块数量");
        mergedTileCounter.start(1000);
        captureCompressionCounter = new CaptureCompressionCounter("captureCompression", "压缩比");
        captureCompressionCounter.start(1000);
        captureRateCounter = new CaptureRateCounter("captureRate", "每秒画面帧数");
        captureRateCounter.start(1000);
        counters = new ArrayList<>(Arrays.asList(captureRateCounter, receivedBitCounter, receivedTileCounter, skippedTileCounter, mergedTileCounter, captureCompressionCounter));
    }

    @Override
    public void stop() {
        synchronized (mouseMoveLock) {
            mouseMovePending = false;
        }
        deCompressorEngine.stop();
        p2pManager.shutdown();
        setP2PChannel(null);
        super.stop();
    }

    @Override
    public void start() {
        super.start();
        synchronized (prevBufferLOCK) {
            prevBuffer = null;
            prevWidth = -1;
            prevHeight = -1;
        }
        deCompressorEngine.start(8);
        lastResyncRequestTime.set(0);
    }

    public void openSession(String deviceCode, String password) {
        this.deviceCode = deviceCode;
        // 记住本次会话用于控制的密码,仅在校验成功(ResCapture.START)后写入连接历史
        this.sessionPassword = password;
        fireCmd(new CmdReqCapture(deviceCode, CmdReqCapture.START_CAPTURE, password));
    }

    public void closeSession() {
        fireCmd(new CmdReqCapture(deviceCode, CmdReqCapture.STOP_CAPTURE));
    }

    public ArrayList<Counter<?>> getCounters() {
        return counters;
    }

    @Override
    public void handleCmd(Channel channel, Cmd cmd) {
        if (cmd.getType().equals(CmdType.ResOpen)) {
            CmdResOpen cmdResOpen = (CmdResOpen) cmd;
            if (cmdResOpen.getCode() == CmdResOpen.OFFLINE) {
                showMessageDialog("被控制端不在线", JOptionPane.ERROR_MESSAGE);
            } else if (cmdResOpen.getCode() == CmdResOpen.CONTROL) {
                showMessageDialog("请先断开其他远程控制中的连接", JOptionPane.ERROR_MESSAGE);
            } else if (cmdResOpen.getCode() == CmdResOpen.OK) {
                SwingUtilities.invokeLater(() -> RemoteClient.getRemoteClient().openRemoteScreen());
            }
        } else if (cmd.getType().equals(CmdType.ResCapture)) {
            CmdResCapture cmdResCapture = (CmdResCapture) cmd;
            if (cmdResCapture.getCode() == CmdResCapture.START) {
                // 只有真正控制建立成功才记入连接历史(连同校验通过的密码一起缓存)
                RemoteClient.getRemoteClient().onRemoteConnected(deviceCode, sessionPassword);
                RemoteClient.getRemoteClient().getRemoteScreen().launch(cmdResCapture.getScreenNum(), cmdResCapture.isControlledWindows());
                // start/stop 含等待型操作(await 2 秒/P2P close sync),移出事件循环执行
                startAsync();
                // 会话建立后把控制端当前配置同步给被控端:
                // 否则被控端会沿用本机 Preferences 里上次残留的配置(例如灰阶),
                // 表现为控制端默认彩色但首屏仍是灰白,只有手动切换一次才生效。
                sendCaptureConfiguration(captureEngineConfiguration);
                sendCompressorConfiguration(compressorEngineConfiguration);
            } else if (cmdResCapture.getCode() == CmdResCapture.STOP) {
                RemoteClient.getRemoteClient().getRemoteScreen().close();
                stopAsync();
            } else if (cmdResCapture.getCode() == CmdResCapture.STOP_BYCONTROLLED) {
                RemoteClient.getRemoteClient().getRemoteScreen().close();
                stopAsync();
                showMessageDialog("被控制端断开了连接", JOptionPane.ERROR_MESSAGE);
            } else if (cmdResCapture.getCode() == CmdResCapture.STOP_CHANNELINACTIVE) {
                RemoteClient.getRemoteClient().getRemoteScreen().close();
                stopAsync();
                showMessageDialog("被控制端不在线", JOptionPane.ERROR_MESSAGE);
            } else if (cmdResCapture.getCode() == CmdResCapture.OFFLINE) {
                showMessageDialog("被控制端不在线", JOptionPane.ERROR_MESSAGE);
            } else if (cmdResCapture.getCode() == CmdResCapture.CONTROL) {
                showMessageDialog("请先断开其他远程控制中的连接", JOptionPane.ERROR_MESSAGE);
            } else if (cmdResCapture.getCode() == CmdResCapture.PWDERROR) {
                showMessageDialog("密码错误", JOptionPane.ERROR_MESSAGE);
            }
        } else if (cmd.getType().equals(CmdType.Capture)) {
            deCompressorEngine.handleCapture((CmdCapture) cmd, channel);
            countReceivedBit(cmd);
        } else if (cmd.getType().equals(CmdType.ClipboardText) || cmd.getType().equals(CmdType.ClipboardTransfer)) {
            if (needSetClipboard(cmd)) {
                super.setClipboard(cmd).whenComplete((o, o2) -> RemoteClient.getRemoteClient().getRemoteScreen().transferClipboarButton(true));
            }
        } else if (cmd.getType().equals(CmdType.ResRemoteClipboard)) {
            RemoteClient.getRemoteClient().getRemoteScreen().transferClipboarButton(true);
        } else if (cmd.getType().equals(CmdType.P2POffer)) {
            handleP2POffer((CmdP2POffer) cmd);
        } else if (cmd.getType().equals(CmdType.P2PAnswer)) {
            CmdP2PAnswer answer = (CmdP2PAnswer) cmd;
            if (answer.isSuccess()) {
                Channel p2pCh = p2pManager.getP2PChannel();
                if (p2pCh != null) {
                    setP2PChannel(p2pCh);
                    Log.info("P2P channel active (controller side)");
                }
            } else {
                Log.info("P2P connection failed, falling back to server relay (controller side)");
            }
        }
    }

    @Override
    public String getType() {
        return Constants.CONTROLLER;
    }

    private void countReceivedBit(Cmd cmd) {
        receivedBitCounter.add(8d * cmd.getWireSize());
    }

    @Override
    public void onDeCompressError(Throwable error) {
        // 差分帧解码失败会丢失脏瓦片:请求被控端用当前采集配置重新配置,从而发送全量复位帧。
        final Channel channel = getChannel();
        if (channel == null || !channel.isActive()) {
            return;
        }
        final long now = System.currentTimeMillis();
        final long last = lastResyncRequestTime.get();
        if (now - last < RESYNC_REQUEST_INTERVAL_MS || !lastResyncRequestTime.compareAndSet(last, now)) {
            return;
        }
        Log.warn("解压失败,请求被控端发送全量复位帧", error);
        sendCaptureConfiguration(captureEngineConfiguration);
    }

    @Override
    public void onDeCompressed(Capture capture, int cacheHits, double compressionRatio) {
        RemoteScreen remoteScreen = RemoteClient.getRemoteClient().getRemoteScreen();
        final RemoteScreen.CanvasPannel panel = remoteScreen.getScreenPannel();
        final AbstractMap.SimpleEntry<BufferedImage, byte[]> image;
        final int frameWidth;
        final int frameHeight;
        final boolean frameSizeChanged;
        // prevBuffer 会被下一帧原地修改,而返回的 BufferedImage 直接包裹该数组:
        // 与 EDT 绘制共用 panel 锁,避免解压线程写数组的同时 EDT 正在绘制同一缓冲区。
        synchronized (prevBufferLOCK) {
            synchronized (panel) {
                image = capture.createBufferedImage(prevBuffer, prevWidth, prevHeight);
                prevBuffer = image.getValue();
                // 切换远端屏幕后分辨率可能变化:必须重新计算缩放因子,否则鼠标坐标仍按旧分辨率换算会偏移
                frameSizeChanged = prevWidth != image.getKey().getWidth() || prevHeight != image.getKey().getHeight();
                prevWidth = image.getKey().getWidth();
                prevHeight = image.getKey().getHeight();
            }
            frameWidth = prevWidth;
            frameHeight = prevHeight;
        }
        if (remoteScreen.getFitToScreenActivated() && (remoteScreen.getCanvas() == null || frameSizeChanged)) {
            Log.debug(format("ComputeScaleFactors for w: %s h: %s", frameWidth, frameHeight));
            // 内部会切到 EDT 且合并重复请求,避免在解压线程操作 Swing 组件
            remoteScreen.requestComputeScaleFactors(frameWidth, frameHeight, remoteScreen.getKeepAspectRatioActivated());
        }
        // 缩放交给绘制阶段(CanvasPannel.paintComponent),这里不再每帧生成缩放临时图
        panel.onCaptureUpdated(image.getKey());
        receivedTileCounter.add(capture.getDirtyTileCount(), cacheHits);
        skippedTileCounter.add(capture.getSkipped());
        mergedTileCounter.add(capture.getMerged());
        captureRateCounter.add(1);
        captureCompressionCounter.add(capture.getDirtyTileCount(), compressionRatio);
    }

    public Action createCaptureConfigurationAction() {
        final Action configure = new AbstractAction() {

            @Override
            public void actionPerformed(ActionEvent ev) {
                JFrame captureFrame = (JFrame) SwingUtilities.getRoot(RemoteClient.getRemoteClient().getRemoteScreen());

                final JPanel pane = new JPanel();
                pane.setLayout(new GridLayout(3, 2, 10, 10));

                final JLabel tickLbl = new JLabel("屏幕捕获间隔");
                tickLbl.setToolTipText("屏幕捕获间隔");
                final JSlider tickMillisSlider = new JSlider(HORIZONTAL, 10, 1000, captureEngineConfiguration.getCaptureTick());
                final Properties tickLabelTable = new Properties();
                JLabel actualTick = new JLabel(format("  %dms  ", tickMillisSlider.getValue()));
                tickLabelTable.put(10, new JLabel("最小值"));
                tickLabelTable.put(550, actualTick);
                tickLabelTable.put(1000, new JLabel("最大值"));
                tickMillisSlider.setLabelTable(tickLabelTable);
                tickMillisSlider.setMajorTickSpacing(50);
                tickMillisSlider.setPaintTicks(true);
                tickMillisSlider.setPaintLabels(true);
                pane.add(tickLbl);
                pane.add(tickMillisSlider);

                final JLabel grayLevelsLbl = new JLabel("灰度值");
                final JSlider grayLevelsSlider = new JSlider(HORIZONTAL, 0, 6, 6 - captureEngineConfiguration.getCaptureQuantization().ordinal());
                final Properties grayLabelTable = new Properties();
                JLabel actualLevels = new JLabel(format("  %d  ", Gray8Bits.toGrayLevel(grayLevelsSlider.getValue()).getLevels()));
                grayLabelTable.put(0, new JLabel("最小"));
                grayLabelTable.put(3, actualLevels);
                grayLabelTable.put(6, new JLabel("最大"));
                grayLevelsSlider.setLabelTable(grayLabelTable);
                grayLevelsSlider.setMajorTickSpacing(1);
                grayLevelsSlider.setPaintTicks(true);
                grayLevelsSlider.setPaintLabels(true);
                grayLevelsSlider.setSnapToTicks(true);
                pane.add(grayLevelsLbl).setEnabled(!captureEngineConfiguration.isCaptureColors());
                pane.add(grayLevelsSlider).setEnabled(!captureEngineConfiguration.isCaptureColors());

                final JLabel colorsLbl = new JLabel("彩色模式");
                final JCheckBox colorsCb = new JCheckBox();
                colorsCb.setSelected(captureEngineConfiguration.isCaptureColors());
                pane.add(colorsLbl).setEnabled(!false);
                pane.add(colorsCb).setEnabled(!false);
                tickMillisSlider.addChangeListener(e -> {
                    actualTick.setText(tickMillisSlider.getValue() < 1000 ? format("%dms", tickMillisSlider.getValue()) : "1s");
                    if (!tickMillisSlider.getValueIsAdjusting()) {
                        sendCaptureConfiguration(new CaptureEngineConfiguration(tickMillisSlider.getValue(), Gray8Bits.toGrayLevel(grayLevelsSlider.getValue()), captureEngineConfiguration.isCaptureColors()));
                    }
                });
                grayLevelsSlider.addChangeListener(e -> {
                    actualLevels.setText(format("%d", Gray8Bits.toGrayLevel(grayLevelsSlider.getValue()).getLevels()));
                    if (!grayLevelsSlider.getValueIsAdjusting() && !captureEngineConfiguration.isCaptureColors()) {
                        sendCaptureConfiguration(new CaptureEngineConfiguration(tickMillisSlider.getValue(), Gray8Bits.toGrayLevel(grayLevelsSlider.getValue()), false));
                    }
                });
                colorsCb.addActionListener(e -> {
                    grayLevelsLbl.setEnabled(!colorsCb.isSelected());
                    grayLevelsSlider.setEnabled(!colorsCb.isSelected());
                });

                final boolean ok = DialogFactory.showOkCancel(captureFrame, "远程图像设置", pane, true, null);

                if (ok) {
                    final CaptureEngineConfiguration newCaptureEngineConfiguration = new CaptureEngineConfiguration(tickMillisSlider.getValue(), Gray8Bits.toGrayLevel(grayLevelsSlider.getValue()), colorsCb.isSelected());
                    updateCaptureConfiguration(newCaptureEngineConfiguration);
                }
            }
        };
        configure.putValue(Action.NAME, "抓图设置");
        return configure;
    }

    private void updateCaptureConfiguration(CaptureEngineConfiguration newCaptureEngineConfiguration) {
        if (!newCaptureEngineConfiguration.equals(captureEngineConfiguration)) {
            captureEngineConfiguration = newCaptureEngineConfiguration;
            captureEngineConfiguration.persist();
            sendCaptureConfiguration(captureEngineConfiguration);
        }
    }

    private void sendCaptureConfiguration(final CaptureEngineConfiguration captureEngineConfiguration) {
        // Netty writeAndFlush 本身线程安全且非阻塞,无需每次配置变更都新建线程
        this.fireCmd(new CmdCaptureConf(captureEngineConfiguration));
    }

    public Action createCompressionConfigurationAction() {
        final Action configure = new AbstractAction() {

            @Override
            public void actionPerformed(ActionEvent ev) {
                JFrame parent = (JFrame) SwingUtilities.getRoot(RemoteClient.getRemoteClient().getRemoteScreen());

                final JPanel pane = new JPanel();
                pane.setLayout(new BoxLayout(pane, BoxLayout.Y_AXIS));
                pane.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

                // ── 压缩算法 ──
                JPanel algoRow = new JPanel(new BorderLayout(5, 0));
                algoRow.add(new JLabel("压缩算法"), BorderLayout.WEST);
                final JComboBox<CompressionMethod> methodCb = new JComboBox<>(
                        Stream.of(CompressionMethod.values()).filter(e -> !e.equals(CompressionMethod.NONE)).toArray(CompressionMethod[]::new));
                methodCb.setSelectedItem(compressorEngineConfiguration.getMethod());
                algoRow.add(methodCb, BorderLayout.CENTER);
                pane.add(algoRow);
                pane.add(Box.createVerticalStrut(8));

                // ── 压缩级别 (仅ZSTD可见) ──
                final JPanel levelRow = new JPanel(new BorderLayout(5, 0));
                final JLabel levelLbl = new JLabel("压缩级别");
                final JLabel levelVal = new JLabel();
                final JSlider levelSlider = new JSlider(HORIZONTAL, 1, 9, compressorEngineConfiguration.getCompressionLevel());
                levelSlider.setMajorTickSpacing(4);
                levelSlider.setMinorTickSpacing(1);
                levelSlider.setPaintTicks(true);
                levelSlider.setSnapToTicks(true);
                levelVal.setText(String.valueOf(levelSlider.getValue()));
                levelSlider.addChangeListener(e -> levelVal.setText(String.valueOf(levelSlider.getValue())));

                JPanel levelBar = new JPanel(new BorderLayout(5, 0));
                levelBar.add(new JLabel("最快"), BorderLayout.WEST);
                levelBar.add(levelSlider, BorderLayout.CENTER);
                levelBar.add(new JLabel("最优"), BorderLayout.EAST);

                levelRow.add(levelLbl, BorderLayout.WEST);
                levelRow.add(levelBar, BorderLayout.CENTER);
                levelRow.add(levelVal, BorderLayout.EAST);
                pane.add(levelRow);
                pane.add(Box.createVerticalStrut(2));
                final JLabel levelHint = new JLabel("仅对 ZSTD 压缩算法生效");
                levelHint.setFont(levelHint.getFont().deriveFont(Font.ITALIC, 10f));
                levelHint.setForeground(Color.GRAY);
                pane.add(levelHint);
                pane.add(Box.createVerticalStrut(10));

                // ── 瓦片缓存 ──
                final JPanel cachePanel = new JPanel();
                cachePanel.setLayout(new BoxLayout(cachePanel, BoxLayout.Y_AXIS));
                cachePanel.setBorder(BorderFactory.createTitledBorder("瓦片缓存"));

                final JCheckBox useCacheCb = new JCheckBox("启用瓦片缓存");
                useCacheCb.setSelected(compressorEngineConfiguration.useCache());
                cachePanel.add(useCacheCb);
                cachePanel.add(Box.createVerticalStrut(5));

                JPanel maxRow = new JPanel(new BorderLayout(5, 0));
                maxRow.add(new JLabel("最大缓存"), BorderLayout.WEST);
                final JSpinner maxSizeSp = new JSpinner(new SpinnerNumberModel(
                        compressorEngineConfiguration.getCacheMaxSize(), 100, 100000, 100));
                ((JSpinner.DefaultEditor) maxSizeSp.getEditor()).getTextField().setColumns(6);
                maxRow.add(maxSizeSp, BorderLayout.CENTER);
                maxRow.add(new JLabel("个瓦片"), BorderLayout.EAST);
                cachePanel.add(maxRow);
                cachePanel.add(Box.createVerticalStrut(3));

                JPanel purgeRow = new JPanel(new BorderLayout(5, 0));
                purgeRow.add(new JLabel("清理阈值"), BorderLayout.WEST);
                final JSpinner purgeSizeSp = new JSpinner(new SpinnerNumberModel(
                        compressorEngineConfiguration.getCachePurgeSize(), 50, 50000, 100));
                ((JSpinner.DefaultEditor) purgeSizeSp.getEditor()).getTextField().setColumns(6);
                purgeRow.add(purgeSizeSp, BorderLayout.CENTER);
                purgeRow.add(new JLabel("个瓦片"), BorderLayout.EAST);
                cachePanel.add(purgeRow);
                cachePanel.add(Box.createVerticalStrut(3));

                JLabel cacheHint = new JLabel("缓存满时自动清理至阈值");
                cacheHint.setFont(cacheHint.getFont().deriveFont(Font.ITALIC, 10f));
                cacheHint.setForeground(Color.GRAY);
                cachePanel.add(cacheHint);

                pane.add(cachePanel);

                // ── 交互逻辑 ──
                final JLabel cacheHintRef = cacheHint;

                Runnable updateVisibility = () -> {
                    boolean useCache = useCacheCb.isSelected();
                    maxSizeSp.setEnabled(useCache);
                    purgeSizeSp.setEnabled(useCache);
                    cacheHintRef.setEnabled(useCache);
                    boolean isZstd = methodCb.getSelectedItem() == CompressionMethod.ZSTD;
                    levelSlider.setEnabled(isZstd);
                    levelHint.setEnabled(isZstd);
                    levelLbl.setEnabled(isZstd);
                    levelVal.setEnabled(isZstd);
                };
                useCacheCb.addActionListener(e -> updateVisibility.run());
                methodCb.addActionListener(e -> updateVisibility.run());

                // Initial visibility
                updateVisibility.run();

                final boolean ok = DialogFactory.showOkCancel(parent, "压缩", pane, true, () -> {
                    if (useCacheCb.isSelected()) {
                        try {
                            int maxVal = (Integer) maxSizeSp.getValue();
                            int purgeVal = (Integer) purgeSizeSp.getValue();
                            if (maxVal <= 0) return "缓存最大值必须为正整数";
                            if (purgeVal <= 0) return "缓存清理阈值必须为正整数";
                            if (purgeVal >= maxVal) return "清理阈值不能大于最大缓存";
                        } catch (Exception e) {
                            return "请输入有效的数字";
                        }
                    }
                    return null;
                });

                if (ok) {
                    final CompressorEngineConfiguration newConfig = new CompressorEngineConfiguration(
                            (CompressionMethod) methodCb.getSelectedItem(),
                            useCacheCb.isSelected(),
                            (Integer) maxSizeSp.getValue(),
                            (Integer) purgeSizeSp.getValue(),
                            levelSlider.getValue());
                    if (!newConfig.equals(compressorEngineConfiguration)) {
                        compressorEngineConfiguration = newConfig;
                        compressorEngineConfiguration.persist();
                        sendCompressorConfiguration(compressorEngineConfiguration);
                    }
                }
            }
        };
        configure.putValue(Action.NAME, "压缩设置");
        return configure;
    }

    private void sendCompressorConfiguration(final CompressorEngineConfiguration compressorEngineConfiguration) {
        this.fireCmd(new CmdCompressorConf(compressorEngineConfiguration));
    }

    public Action createResetAction() {
        final Action configure = new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent ev) {
                sendCaptureConfiguration(captureEngineConfiguration);
            }
        };
        configure.putValue(Action.SHORT_DESCRIPTION, "重置屏幕捕获");
        configure.putValue(Action.SMALL_ICON, getOrCreateIcon("reset_capture.png", RemoteScreen.TOOLBAR_ICON_SIZE));
        return configure;
    }

    @Override
    public void onMouseMove(final int xs, final int ys) {
        synchronized (mouseMoveLock) {
            pendingMouseX = xs;
            pendingMouseY = ys;
            mouseMovePending = true;
            if (!mouseMoveScheduled) {
                mouseMoveScheduled = true;
                mouseMoveScheduler.schedule(this::flushPendingMouseMove, MOUSE_MOVE_FLUSH_INTERVAL_MS, TimeUnit.MILLISECONDS);
            }
        }
    }

    private void flushPendingMouseMove() {
        final int x;
        final int y;
        synchronized (mouseMoveLock) {
            mouseMoveScheduled = false;
            if (!mouseMovePending) {
                return;
            }
            mouseMovePending = false;
            x = pendingMouseX;
            y = pendingMouseY;
        }
        fireCmd(new CmdMouseControl(x, y));
    }

    /**
     * 鼠标按键/滚轮前立即发送尚未发出的移动坐标,保证事件顺序。
     */
    private void flushPendingMouseMoveNow() {
        final int x;
        final int y;
        synchronized (mouseMoveLock) {
            if (!mouseMovePending) {
                return;
            }
            mouseMovePending = false;
            x = pendingMouseX;
            y = pendingMouseY;
        }
        fireCmd(new CmdMouseControl(x, y));
    }

    @Override
    public void onMousePressed(final int xs, final int ys, final int button) {
        int xbutton = getActingMouseButton(button);
        if (xbutton != CmdMouseControl.UNDEFINED) {
            flushPendingMouseMoveNow();
            fireCmd(new CmdMouseControl(xs, ys, CmdMouseControl.ButtonState.PRESSED, xbutton));
        }
    }

    @Override
    public void onMouseReleased(final int x, final int y, final int button) {
        int xbutton = getActingMouseButton(button);
        if (xbutton != CmdMouseControl.UNDEFINED) {
            flushPendingMouseMoveNow();
            fireCmd(new CmdMouseControl(x, y, CmdMouseControl.ButtonState.RELEASED, xbutton));
        }
    }

    private int getActingMouseButton(final int button) {
        if (MouseEvent.BUTTON1 == button) {
            return CmdMouseControl.BUTTON1;
        }
        if (MouseEvent.BUTTON2 == button) {
            return CmdMouseControl.BUTTON2;
        }
        if (MouseEvent.BUTTON3 == button) {
            return CmdMouseControl.BUTTON3;
        }
        return CmdMouseControl.UNDEFINED;
    }

    @Override
    public void onMouseWheeled(final int x, final int y, final int rotations) {
        flushPendingMouseMoveNow();
        fireCmd(new CmdMouseControl(x, y, rotations));
    }


    private final Map<Integer, Character> pressedKeys = new ConcurrentHashMap<>();

    @Override
    public void onKeyPressed(final int keyCode, final char keyChar) {
        pressedKeys.put(keyCode, keyChar);
        fireCmd(new CmdKeyControl(PRESSED, keyCode, keyChar));
    }

    /**
     * From AWT thread (!)
     */
    @Override
    public void onKeyReleased(final int keyCode, final char keyChar) {
        // -------------------------------------------------------------------------------------------------------------
        // E.g., Windows + R : [Windows.PRESSED] and then the focus is LOST =>
        // missing RELEASED events
        //
        // Currently trying to lease the 'assisted' in a consistent state - not
        // sure I should send the
        // [Windows] key and the like (e.g.,CTRL-ALT-DEL, etc...) at all ...
        // -------------------------------------------------------------------------------------------------------------
        if (keyCode == -1) {
            Log.warn(format("Got keyCode %s keyChar '%s' - releasing all keys", keyCode, keyChar));
            pressedKeys.forEach(this::onKeyReleased);
            return;
        }
        if (!pressedKeys.containsKey(keyCode)) {
            Log.warn(format("Not releasing unpressed keyCode %s keyChar '%s'", keyCode, keyChar));
            return;
        }
        pressedKeys.remove(keyCode);
        fireCmd(new CmdKeyControl(RELEASED, keyCode, keyChar));
    }

    public Action createRequireRemoteClipboardAction() {
        final Action getRemoteClipboard = new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent ev) {
                requireRemoteClipboard();
            }
        };
        getRemoteClipboard.putValue(Action.SHORT_DESCRIPTION, "获取远程粘贴板");
        getRemoteClipboard.putValue(Action.SMALL_ICON, getOrCreateIcon("down.png", RemoteScreen.TOOLBAR_ICON_SIZE));
        return getRemoteClipboard;
    }

    private void requireRemoteClipboard() {
        RemoteClient.getRemoteClient().getRemoteScreen().transferClipboarButton(false);
        fireCmd(new CmdReqRemoteClipboard());
    }

    public Action createSendLoacalClibboardAction() {
        final Action setRemoteClipboard = new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent ev) {
                RemoteClient.getRemoteClient().getRemoteScreen().transferClipboarButton(false);
                RemoteController.this.sendClipboard().whenComplete((aByte, throwable) -> {
                    if (throwable != null || aByte != CmdResRemoteClipboard.OK) {
                        RemoteClient.getRemoteClient().getRemoteScreen().transferClipboarButton(true);
                    }
                });
            }
        };
        setRemoteClipboard.putValue(Action.SHORT_DESCRIPTION, "发送本机粘贴板");
        setRemoteClipboard.putValue(Action.SMALL_ICON, getOrCreateIcon("up.png", RemoteScreen.TOOLBAR_ICON_SIZE));
        return setRemoteClipboard;
    }

    public void sendScreenSelect(int screenIndex) {
        fireCmd(new CmdSelectScreen(screenIndex));
    }

    private void handleP2POffer(CmdP2POffer offer) {
        new Thread(() -> {
            try {
                Channel p2pCh = p2pManager.connect(offer.getAddresses(), offer.getPort());
                boolean success = p2pCh != null;
                if (success) {
                    setP2PChannel(p2pCh);
                }
                fireCmd(new CmdP2PAnswer(success));
            } catch (Exception e) {
                Log.error(String.format("P2P connect error: %s", e.getMessage()));
                fireCmd(new CmdP2PAnswer(false));
            }
        }, "P2PConnector").start();
    }
    
}