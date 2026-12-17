# 修复记录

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
