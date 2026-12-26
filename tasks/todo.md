# 修复记录

## 快捷指令：Win+E / Win+L 与菜单调整（已完成 2026-12-26）

- [x] `CmdKeyControl` 新增 `WIN_E_KEY_CODE` 伪按键码，控制端菜单发送伪码，不走普通键盘协议
- [x] `RemoteControlled` 在非锁屏场景用 Robot 模拟 Win+E（打开资源管理器）；锁屏时记录警告并忽略；在 `inputExecutor` 串行执行并保证释放 Win 键
- [x] `RemoteScreen` 选项菜单中快捷指令一组放在菜单最下方，顺序为「Win+E」「Ctrl+Alt+Delete」，去掉中文释义；移除 Win+L
- [x] 「屏幕切换」与「适配屏幕 / 保持宽高比 / 全屏」同组放在该组最后，启动会话时动态插入/移除
- [x] 快捷指令按被控端系统启用/禁用：`CmdResCapture` 增加 `controlledWindows` 字段，服务端绑定控制关系时由被控端注册的 `osName` 判定并随 START 下发，非 Windows 时菜单项禁用
- [x] 验证：`mvn -B -q -DskipTests compile` 全部模块通过

## README 截图更新（已完成 2026-12-26）

- [x] 更新 `z_launcher.png`（带设备下拉与「历史」按钮）
- [x] 新增 `z_history.png` 连接历史弹窗截图
- [x] 移除 `z_monitor.png`、`z_clipboard.png`，以新版完整选项菜单截图 `z_options.png` 替代
- [x] README.md / README_zh.md 截图区改为表格顶部对齐布局，并统一限定展示宽度

## Web 控制台样式简化（已完成 2026-12-26）

- [x] `server/src/main/resources/static/index.html` 重写为与 RemoteClient 一致的朴素桌面风格：纯色浅灰背景、细边框面板/卡片、经典按钮与输入框，移除渐变、光晕、网格背景、动画与装饰性 SVG 图标
- [x] 保留全部功能（在线设备、控制关系、实时速率、控制时长、搜索筛选、自动刷新、断开、复制设备码、深浅主题），默认浅色主题，深色主题同样使用朴素扁平配色
- [x] 重新生成 `z_dashboard.png`（1100×1020），README / README_zh 使用 `<img width="720">` 限制展示宽度
- [x] 验证：`node --check` 页面脚本语法通过；Chrome 无头截图确认布局与样式正常；`mvn -q -DskipTests package` 通过

## 控制端切换不同分辨率显示器后鼠标坐标偏移（分析并修复）

- [x] 根因一：`RemoteController.onDeCompressed` 仅在 `canvas == null` 时计算一次缩放因子，控制端勾选「适配屏幕」（或全屏自动开启适配）后，`canvas` 已有值；通过「屏幕切换」切到不同分辨率的远端显示器时 `xFactor/yFactor` 仍沿用旧屏幕分辨率，导致鼠标坐标按错误比例映射
- [x] 修复：帧尺寸变化（`prevWidth/prevHeight` 与新帧宽高不同）时重新请求计算缩放参数；`RemoteScreen.requestComputeScaleFactors` 改为只保留最新一次请求，避免计算请求在快速切屏时被丢弃
- [x] 根因二：`RemoteControlled.doHandleMouseControl` 用 `inScreenBounds(局部坐标)` 判断是否叠加显示器原点偏移；当副屏在右侧且偏移量小于副屏宽度（如主屏 1920 宽、副屏 2560 宽），副屏 x >= 1920 的局部坐标被误判为已在屏幕内，不叠加偏移而落到错误位置
- [x] 修复：控制端下发的画面坐标始终是当前采集屏幕内的局部坐标，改为无条件叠加 `sharedScreenSize.x/y` 映射到虚拟桌面绝对坐标；`sharedScreenSize` 增加 `volatile` 保证切屏线程修改后输入线程可见
- [x] 验证：`mvn -B -q -DskipTests compile` 通过

### Review

- 切屏后首帧携带新分辨率且带 reset 全量帧，因此按帧尺寸变化触发重算即可覆盖切到任意分辨率屏幕的场景；若两屏分辨率相同不会触发无谓重算。
- 「适配屏幕」未开启时 `xFactor/yFactor` 为 1、画布按源画面尺寸 1:1 显示，本身不受影响；本次改动涵盖适配屏幕、全屏及全屏+保持宽高比留边布局。
- 锁屏路径走 `RobotMouseControl` 给 `RobotsServer` 的原生接口，仍直接传局部坐标，如需支持锁屏下多屏不同布局应另行处理。

## 在线设备实时速率监控（已完成 2026-12-22）

- [x] 新增 `NettyTrafficHandler` 并挂在 Netty 管线最前端：入站统计解码前原始 ByteBuf 字节，出站统计编码后的 ByteBuf 字节，计数器用 Channel Attribute + LongAdder 按连接隔离
- [x] 新增 `NettyTrafficSampler` 定时任务每秒采样各在线通道，按采样间隔计算实时速率（字节/秒），空闲后速率回落为 0
- [x] `/web/info` 快照新增设备 `inboundRate/outboundRate` 与控制关系的 `controllerInboundRate/controllerOutboundRate/controlledInboundRate/controlledOutboundRate`（不再返回累计字节）
- [x] 页面展示：控制关系卡片为「实时速率」（被控端 → 控制端、控制端 → 被控端、合计），设备卡片为实时「上行/下行」速率，深浅主题均适配，说明不含 HTTP 文件传输
- [x] 验证：编译打包通过；模拟客户端持续发送 ReqPing 验证有流量时速率 > 0、停止流量约 2 秒后速率回落为 0；浅色主题截图与 README 已同步
- [x] README.md / README_zh.md 补充功能表、管理页面说明与浅色主题截图 `z_dashboard.png`，移除「某些按键不生效/切换英语输入法」FAQ
- [x] 页面自动刷新间隔调整为 1 秒 / 2 秒 / 5 秒（默认 2 秒，保留关闭），README 与截图同步
- [x] 控制关系卡片新增「控制时长」：后端快照返回 `startedAt`，前端每秒刷新 `HH:MM:SS`，README 截图同步

### Review

- 流量统计仅覆盖 Netty 控制通道（画面帧、键鼠/剪贴板文本、心跳等），剪贴板文件 HTTP 分片上传/下载不在此 Handler 统计范围内，页面已标注。
- 实时速率按发送端上行统计：被控端 → 控制端取 `controlledInboundRate`（主要是画面帧），控制端 → 被控端取 `controllerInboundRate`（主要控制指令）；出站速率也一并返回用于核对服务端转发速率。
- 计数器挂载在 Channel Attribute 上，通道断开后随连接回收，不在服务端全局 Map 中保留历史对象。

## 在线设备与控制关系监控页面（已完成 2026-12-22）

- [x] 后端新增安全快照接口：在线设备（设备码/IP/系统/屏幕数/角色/最近心跳）与控制关系，不返回密码或 Netty Channel 对象
- [x] 修复 `/web/info` 直接序列化 Channel 的问题，并修正断开接口返回值（线程安全按设备码解绑）
- [x] 新增 `server/src/main/resources/static/index.html`：统计概览、控制关系卡片、在线设备卡片、搜索筛选、自动刷新与断开控制
- [x] 页面支持深色/浅色主题切换：`localStorage` 记忆、跨标签页同步，浅色主题完整配色适配
- [x] 编译并校验静态页面脚本

### Review

- 页面地址：`http://<服务器>:12345/remote-desktop-control/`；静态资源放在 Maven 标准目录 `server/src/main/resources/static/`。
- `/web/info` 旧实现直接返回 Netty `Channel` 与 `NettyChannelBrother`，Jackson 无法安全序列化且可能暴露内部对象；现改为在 `synchronized (NettyChannelManager.class)` 内生成 `OverviewView` 纯数据快照，保证角色与关系一致，密码字段不下发。
- `unbindChannelBrother/{controlledDeviceCode}` 旧实现返回 `NettyChannelBrother`（序列化同样有问题），现返回 `{controlledCode, unbound}`；管理类新增按设备码原子解绑重载，避免取到旧关系后误断新建会话。
- 前端零外部依赖、相对上下文路径请求；未获取到设备时区分「无在线设备」与「请求失败」，连接中断时保留上次数据并提示自动重试。
- 验证：`mvn -B -q -DskipTests package` 成功；临时端口启动服务并用 3 个模拟设备验证在线列表/绑定/HTTP 解绑/断线清理与静态页访问；Chrome 无头截图确认 5 台设备、2 条控制关系布局正常。

## 定时器/Swing 线程/全屏鼠标配对/JNA 资源释放修复（已完成 2026-12-22）

- [x] `RemoteScreen` 输入法状态刷新 Timer 保存引用，`close()` 停止、`launch()` 按需重启，避免窗口销毁后定时器继续持有 Frame
- [x] `StatusBar` 计数器与内存信息更新统一通过 `SwingUtilities.invokeLater` 切回 EDT，避免 BigBrother 后台线程直接操作 Swing 标签
- [x] 全屏 + 保持宽高比鼠标按下状态改为 `forwardedMouseButtons` 记录已转发按钮，布局刷新不再清零；拖动/抬起按实际转发过的按钮配对，修复布局刷新导致远端鼠标卡键
- [x] `RobotsHandler.captureScreen` 将 `FreeBytesJNA` 放入 `finally` 并校验 size，拷贝异常/尺寸非法时也释放 DLL 原生内存
- [x] client/robots 两处 `WinDesktop.extractDll` 用 try-with-resources 关闭资源流，写临时 DLL 失败时删除残留文件
- [x] 编译验证：`mvn -q -DskipTests compile` 全部模块 BUILD SUCCESS

### Review

- 输入法 Timer 随会话启停：首次构造即启动，`close()` 后停止，`launch()` 重新启动；Swing Timer 回调本身在 EDT。
- 全屏布局刷新（150ms settle、窗口尺寸变化、适配/宽高比切换）只更新画布/缩放因子，不再清空已转发鼠标按钮；在留边按下未转发的按钮抬起仍会被忽略。
- JNA 截图返回 `result != 1` 或空指针时直接返回；`size < 0` 抛异常但仍走 `finally` 释放内存。

## 并发/会话稳定性与 P2P 修复（已完成 2026-12-22）

- [x] P2P 绑定地址恢复使用配置 `p2pServerIp/p2pServerPort`，未配置时传 `null/0` 自动检测地址与随机端口（移除 `RemoteClient.main` 写死的 `192.168.3.38:9876`）
- [x] 服务端绑定控制关系改为原子 `tryBindChannelBrother`：统一加锁检查双方标志与已有会话，先写入 `channelBrotherMap` 再 `startControl()` 发送 START/START_；绑定失败回滚 Map 与通道标记；`unbind/remove` 同步化并使用条件删除 + 归属校验
- [x] 被控端会话停止/断线时通过 RobotInput 串行线程释放仍按下的键盘按键与鼠标按钮（含锁屏分支），并用 `inputEnabled` 阻止释放后到达的在途键鼠事件再次按下
- [x] 服务端画面背压暂停后复查控制端可写性，避免跨 EventLoop 丢失唤醒导致被控端永久 `autoRead=false`
- [x] P2P 监听启动移入会话生命周期执行器同步绑定；`P2PManager` 增加 `listenerAccepting` 与代次保护，关闭后拒绝已 accept 的连接、取消在途 connect/bind，并修正失败路径 EventLoopGroup/Channel 泄漏
- [x] `RemoteControlled.doSwitchScreen` 校验 `sessionRunning`，忽略会话结束后的 SelectScreen，避免启动无压缩器的空采集线程
- [x] 分片上传/校验先 `SELECT ... FOR UPDATE` 锁定进度行，串行化同一 md5 的分片事务，避免并发最后分片重复创建 `file_info` 及 checkChunk 重复扣减进度
- [x] 编译验证：`mvn -q -DskipTests compile` 全部模块 BUILD SUCCESS

### Review

- 背压修复采用“暂停后复查可写性”：控制端在暂停前恢复可写时不会丢失恢复信号；若写操作本身再次触发拥塞，下一帧会重新进入暂停逻辑。
- 服务端绑定现在以 `tryBindChannelBrother` 返回值作为唯一判定；并发竞争失败方返回 `CONTROL`，不再出现两个 brother 同时发送 START 或响应早于 Map 写入的情况。
- 被控端释放键鼠使用 `releaseAllInputsSync` 等待最多 2 秒；若 Robot 调用异常不会阻塞 stop，后续仍会继续停止引擎与关闭 P2P。
- P2P 监听绑定改为生命周期线程同步执行（本地 bind 阻塞时间很短），保证 `STOP_` 触发的 shutdown 一定排在 bind 之后。
- 分片上传依赖 InnoDB 行锁与 Spring 事务；需实机验证并发上传同一文件时只生成一条 `file_info` 记录，以及并发重传不同大小分片时进度不再被重复递减。

## 全屏 + 保持宽高比导致键鼠异常（已完成 2026-12-22）

- [x] 定位根因：`computeScaleFactors` 在 `keepAspectRatio=true` 且 x/y 比例差 > 0.01 时调用 `resizeWindow()`，全屏下会对独占全屏窗口执行 `setSize` 改窗口尺寸，破坏全屏尺寸与画布/缩放因子一致性；不勾选保持宽高比时不走该分支，所以全屏正常
- [x] 全屏 + 保持宽高比改为居中留边（letterbox）：窗口保持全屏尺寸，画布铺满视口，远程画面按 `min(w/sourceW, h/sourceH)` 统一比例居中绘制
- [x] 鼠标坐标映射先减去留边偏移再按统一比例缩放到远端；拖动到留边时夹到画面边缘保证按下/移动/抬起成对；留边内点击/滚轮忽略
- [x] 退出全屏/退出适配时复位 letterbox 状态，避免沿用全屏留边偏移
- [x] 编译验证：mvn -B -DskipTests compile BUILD SUCCESS

### Review

- 全屏窗口尺寸由显示器决定，不能为保持比例去改窗口；窗口模式仍沿用原有 `resizeWindow` 行为，仅全屏分支改走 letterbox。
- 全屏且比例接近时 letterbox 偏移约为 0，效果与铺满基本一致；宽高比不同时画面居中、两侧/上下留边且不再拉伸。
- 需实机确认：控制端与被控端分辨率/宽高比不同、勾选「适配屏幕 + 保持宽高比」后进入全屏，鼠标点击位置准确、按住拖动到留边不卡键、F11 可正常进出全屏。

## 全屏切换后鼠标/键盘事件异常修复（已完成 2026-12-22）

- [x] 全屏切入/退出时先同步完成窗口与滚动面板布局，再按当前视口计算适配缩放，避免用旧视口/零视口算出错误画布尺寸
- [x] 全屏切换后延迟补一次布局、适配计算与焦点请求，覆盖系统全屏尺寸变化晚于 Java 布局完成的场景
- [x] 布局未完成（视口 <= OFFSET/零尺寸）时放弃缩放计算，避免画布被缩成 1x1
- [x] 增加根面板 F11 兜底键绑定：即使画布暂时未拿到焦点也能退出全屏
- [x] 编译验证：mvn -B -DskipTests compile BUILD SUCCESS

### Review

- 根因判断：进入全屏时 `setFullScreenWindow` 后立刻在旧布局上执行 `applyFitToScreen(true)`，视口尺寸可能是切换前尺寸或 0，导致 `canvas/xFactor/yFactor` 及 `CanvasPannel` 尺寸错误；画布缩成极小/旧尺寸后，落在外面的鼠标事件收不到、键盘焦点也不在画布上，表现为键鼠都异常。
- 修复：全屏切换先 `revalidate()+validate()` 再适配；`computeScaleFactors/refreshFitToScreen` 对视口 <= OFFSET 直接返回；150ms 后补一次布局/适配/焦点；F11 同时在根面板做 WHEN_IN_FOCUSED_WINDOW 绑定，避免画布失焦后困在全屏。
- 未做真实双机全屏交互验证，需实机确认进入全屏后鼠标坐标、点击、键盘以及 F11 退出均正常。

## 方案 A：控制端远程会话窗口禁用输入法（已完成 2026-12-22）

- [x] RemoteScreen 会话窗口内所有组件递归关闭输入法支持（enableInputMethods(false)）
- [x] 键盘捕获迁移到可聚焦的 CanvasPannel，并在会话启动/鼠标点击/全屏切换/窗口与菜单激活后主动请求焦点
- [x] 按键处理过滤 VK_PROCESSKEY（229，JDK 未公开常量，类内定义 0xE5），丢弃事件并释放全部按键；按键事件消费避免触发本机菜单/焦点遍历
- [x] 画布失焦与窗口失焦时释放所有远程按键并同步重置 Win/Ctrl 状态
- [x] 编译验证：mvn -B -DskipTests compile BUILD SUCCESS

### Review

- 仅修改 `RemoteScreen`：递归禁用输入法只作用于远程会话窗口，登录/配置弹窗与其他程序仍可正常使用中文输入法；不需要修改按键协议与被控端。
- `KeyEvent.VK_PROCESSKEY` 在 JDK 中不是公开常量，首次编译报找不到符号，改为类内常量 `0xE5` 后通过。
- 捕获焦点迁移到 `CanvasPannel` 后，`JFrame` 不再挂键盘监听；菜单关闭、窗口重新激活、启动、鼠标点击和全屏切换都会请求焦点，避免丢键。
- 尚未在真实双机 + 中文输入法环境做交互验证，需实机确认微软拼音/搜狗等输入法下不再出现 229 且被控端候选框显示正常。

## 生命周期异步模板抽取到 RemoteControll（已完成 2026-12-17）

- [x] RemoteControll 新增 `SessionLifecycle` 单线程 daemon 执行器 + protected `runLifecycle` + `startAsync/stopAsync`（复用既有 start/stop 钩子）
- [x] RemoteController / RemoteControlled 删除各自的重复模板代码，调用点不变（startAsync/stopAsync 改由父类提供）
- [x] switchScreenAsync 为被控端特有，保留在 RemoteControlled（内部调用父类 runLifecycle）
- [x] 编译验证：mvn -B -DskipTests compile BUILD SUCCESS

## Netty 事件循环阻塞修复：会话启停/切屏移出 EventLoop（已完成 2026-12-17）

- [x] RemoteControlled 增加 `ControlledLifecycle` 单线程执行器 + `startAsync/stopAsync/switchScreenAsync`
  - handleCmd 的 START_/STOP_ 改走 async 变体；SelectScreen 逻辑抽为 doSwitchScreen 后异步执行
- [x] RemoteController 增加 `ControllerLifecycle` 单线程执行器 + `startAsync/stopAsync`
  - handleCmd 的 START/STOP/STOP_BYCONTROLLED/STOP_CHANNELINACTIVE 改走 async 变体
- [x] RemoteClient.stopClient（由 channelInactive 在 EventLoop 调用）：controller/controlled 的重停改 async，事件循环立即走重连
- [x] 单线程 FIFO 保证"停旧会话 → 启新会话"顺序不颠倒；任务包 try-catch 防异常逃逸触发进程退出兜底
- [x] 编译验证：mvn -B -DskipTests compile BUILD SUCCESS

### Review

- 阻塞量化：captureEngine.stop() join(5000) + compressorEngine.stop() await(2s) ≈ 最长 7 秒事件循环停滞 → 现为 0；断线重连不再被旧会话回收拖延。
- UI 可见性切换(setControlledAndCloseSessionLabelVisible)/弹窗仍留在事件循环原位置，行为不变；remoteScreen.close/launch 为快速操作未移动。
- 生命周期执行器为进程级 daemon 单例，会话 stop/start 复用，不 shutdown（与 inputExecutor 同理）。


## 线程泄漏回收 + 空闲连接回收 + 帧上限收紧 + 分片上传并发修复（已完成 2026-12-17）

- [x] client 线程池 daemon 化：BigBrother scheduler、RobotsClient listenExecutor/retryExecutor
- [x] client 补关闭调用点：RemoteClient 增加 JVM shutdown hook 调用 robotsClient.close() + BigBrother.shutdown()
- [x] server 空闲连接回收：NettyIdleStateHandler 在 channelActive 初始化 readerTime 锚点，未发消息/慢滴连接按会话超时回收
- [x] common 帧上限分层：Capture 帧 64MB→48MB（4K 未压缩全量帧约 34MB 留余量），控制类命令收紧到 16MB
- [x] server SQL schema：file_chunk 加 UNIQUE(chunkName, chunkNo)、file_upload_progress 加 UNIQUE(fileMd5)、file_info 加 idx_fileMd5；附已有库去重+升级 SQL
- [x] server FileServiceImpl：checkChunk/uploadFileChunk 的 finishSize 改为 SQL 原子增减；分片并发重复由唯一索引兜底；quickUpload 幂等改用 INSERT IGNORE（gysoft save() 不抛检查异常，不能靠 catch 判断冲突）
- [x] 编译验证：mvn -B -DskipTests compile 全部模块 BUILD SUCCESS

### Review

- mouseMoveScheduler（RemoteController）与 inputExecutor（RemoteControlled）均为 daemon + 进程级单例，会话 stop/start 会复用，shutdown 会导致重启后任务被拒，故不关闭、非泄漏。
- uploadFileChunk 完成判定改为"原子递增后重查 finishSize 与 fileSize 比较"：并发下只有把进度精确推到 fileSize 的那次创建 FileInfo；超出 fileSize 仍抛 FileException 由事务回滚分片插入与递增。
- 存量库需手工执行 remote-desktop-control.sql 末尾的去重 + ALTER 语句后新索引才生效。



## 灰/彩屏切换闪烁与适配屏幕滚动条（已提交 00fad0e）

- [x] 灰/彩模式显式随帧下发（复用 reset 标志字节，不增加协议字节数）
- [x] 解码端延迟物化单级/缺失缓存瓦片，按帧模式确定 1/4 字节每像素
- [x] 处理队列合并时 reset 标志丢失与跨模式瓦片混用
- [x] 解码端每帧校验缓存瓦片像素大小与本帧模式一致
- [x] 渲染端按显式模式选择灰阶/彩色缓冲区，并增加跨模式防御转换
- [x] 适配屏幕：按视口 extentSize 计算画布、适配模式禁用滚动条、面板尺寸同步为缩放后尺寸
- [x] 修复重复 start 导致多个采集/压缩线程同时发帧
  - CaptureEngine 生命周期锁、运行代次、start 幂等、stop 等待旧线程退出
  - CompressorEngine start 幂等、stop 等待任务结束并释放 executor
  - RemoteControlled 会话级 start/stop 幂等，忽略重复 START_

## 交互与线程开销优化 + 首屏彩色模式不生效修复

- [x] 鼠标移动合并：按 8ms 间隔只发最新坐标；按下/释放/滚轮前先冲刷 pending 坐标保证顺序
- [x] 配置下发去掉 `new Thread`：Netty `writeAndFlush` 线程安全且非阻塞，直接发送
- [x] 剪贴板阻塞 IO 从 ForkJoinPool.commonPool 迁到专用 `ClipboardIO` 守护线程池
- [x] 被控端键鼠事件统一到单线程 `RobotInput` 串行执行：Robot 调用不阻塞 Netty 事件循环，锁屏分支不再用公共池 async 导致乱序
- [x] 服务端热路径：`NettyServerHandler` 改为 `switch(cmd.getType())`；`readerTime` 改存 `Long` 避免每条消息字符串转换/分配
- [x] 会话建立（ResCapture.START）时由控制端主动下发当前抓图与压缩配置，修复被控端沿用本机旧 Preferences（灰阶）导致首屏灰白、切换一次才生效的问题
- [x] 编译验证：`mvn -B -DskipTests compile` 全部模块成功

## 小分辨率远程控制窗口标题栏/工具栏过宽优化

- [x] 顶部工具栏图标由 24px 缩小为 16px（`ImageUtilities.getOrCreateIcon(name, size)` 缩放并缓存），压缩菜单栏高度
- [x] 菜单栏边框收窄，减少垂直占用
- [x] 新增「全屏 (F11)」：隐藏系统标题栏、菜单栏与状态栏，远程画面占满整个屏幕；退出恢复原窗口位置/最大化状态/适配屏幕设置
- [x] F11 在本地拦截，不再发送给被控端
- [x] 编译验证：`mvn -q -pl client -am -DskipTests compile` 通过

## 选项菜单调整（已完成 2026-12-19）

- [x] 「选项」菜单中「全屏 (F11)」移到「保持宽高比」下方，与「适配屏幕 / 保持宽高比」同组
- [x] 按要求移除「解除锁屏」（Ctrl+Alt+Delete）菜单项及全部相关协议/被控端/Robots 代码
- [x] 编译验证：`mvn -B -DskipTests package` 全部模块 BUILD SUCCESS

## Windows 锁屏无法进入用户名密码界面 + Ctrl+Alt+Del 解锁（已完成 2026-12-26）

- [x] 根因：Win10/11 锁屏幕布(LockApp)在 `Default` 桌面，仅靠 `!IsCurrentInputDesktop()` 判定为非锁屏，键鼠走本地 `java.awt.Robot` 被安全桌面/UIPI 丢弃，进不到 `Winlogon` 的密码界面
- [x] `WinDesktop.cpp` 新增 `IsSessionLockedJNA`（`WTSQuerySessionInformation(WTSSessionInfoEx)` 的 `WTS_SESSIONSTATE_LOCK`），客户端 `isWindowsAndLockScreen()` 改为「会话锁定 || 输入桌面不是当前桌面」
- [x] 锁屏期间截图与键鼠统一经 SYSTEM 的 RobotsServer；截图改为每连接单线程执行，桌面切换句柄按线程复用并关闭旧句柄
- [x] `SimulateKeyEvent/SimulateMouseEvent` 增加输入桌面重检 + `SendInput` 失败 30ms 重试（最多 3 次），覆盖 Win11 锁屏 Default↔Winlogon 瞬态切换
- [x] 新增 SAS(Ctrl+Alt+Del)：控制端菜单「选项 → 发送 Ctrl+Alt+Del（解锁）」→ 伪键码 `CmdKeyControl.SAS_KEY_CODE` → 被控端发 `RobotSasControl` 给 RobotsServer → SYSTEM 辅助进程调用 `SendSAS(FALSE)`（`sas.dll` + 启用 SeTcbPrivilege）
- [x] SAS 策略：`SoftwareSASGeneration` 缺失时临时写 1 并在调用后恢复；值为 1/3 直接调用；显式为 0/2 返回 -1 并记录警告（README FAQ 已说明改为 1 或 3 的方法）
- [x] 锁屏分支补上滚轮事件 `info |= 0x40`
- [x] 服务启动时序：LCS 先上报 SERVICE_RUNNING，后台线程等 explorer/winlogon 并重试启动 helper；JES 后台循环重试 `WTSQueryUserToken`+启动客户端；修复 `GetWinLogonPid` 未调用 `Process32FirstW`、`GetExplorerSessionId` 失败返回 0 的问题
- [x] 重新编译 LC/WinDesktop.dll、LCS/Release、JES/Release，更新 client/robots 资源 DLL 并 `mvn -DskipTests package`
- [x] 验证：`WinDesktop.dll` 导出 `IsSessionLockedJNA/SendSASJNA`，未锁屏时 `IsSessionLockedJNA=false`、`IsCurrentInputDesktopJNA=true`；jar 内 DLL 哈希一致；Maven package BUILD SUCCESS

### Review

- 锁屏阶段现在始终走 SYSTEM helper：幕布在 Default 时 helper 线程本就在 Default 可直接 SendInput；掀幕后自动 `OpenInputDesktop` 切到 Winlogon，避免用户态输入被安全桌面拦截。
- `SendSASJNA` 不再返回 void：1 已调用，0 无 sas.dll，-1 策略显式禁止服务 SAS，-2 无法读写策略注册表；Java 侧记录结果便于排查。
- 未在真实锁屏 + 强制 CAD 机器上实测（会锁死当前开发机）；需替换新 exe/jar 并以管理员重启服务后实机验证一次锁屏输入、USB 键盘密码输入及菜单发送 Ctrl+Alt+Del。

### 修正（2026-12-26 复测问题）

- 回退：截图改回每个请求新建线程（持久截图线程在锁屏 Default→Winlogon 切换后抓不到输入页），并恢复 `handleOpenInputDesktop/IsCurrentInputDesktop` 原实现
- 根因：旧 RobotsServer javaw 进程在服务重启后残留并占用 11889；Win11 25H2 无 wmic，旧 Start.bat 清理失败；新 helper 绑定失败退出，客户端连到旧 helper，发送 RobotSasControl 触发 ClassNotFoundException 断开连接，截图回退到本地 Robot 导致密码页黑屏
- 修复清理：Start.bat 改用 PowerShell 按命令行结束旧 RobotsServer.jar/RemoteClient.jar；LCS 启动时同理清理旧 helper 及占用 robotPort 的 javaw；RobotsServerStart.bat 改用 -D 在 -jar 前并写 RobotsServer.log
- SAS 改由注册服务 RemoteClientService 通过命名管道 `\\.\pipe\RemoteRobotServerSas` 生成（服务上下文 + 模拟目标会话 token），失败再回退辅助进程本地调用；策略缺失/0/2 时临时设为 1/3，调用后恢复
- 已重新编译 exe/dll/jar 并覆盖到 D:\windows-lock-helper，需管理员重新执行 Start.bat 验证
