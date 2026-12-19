# 修复记录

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
