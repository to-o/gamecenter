# GC-02 — 一次性开机启动（取代监督模块）

2026-11-29 用户明确取消监督模块。本决策（ADR-003）覆盖旧 ADR-001/002 中的进程监督、心跳及自动崩溃恢复条款。历史监督原型及测试只保留在 Git 历史，不计入现行方案。

- 保留一个 libsu RootService Daemon，所有业务在同一核心实例内；UI 退出不主动停止核心。
- Magisk service.sh 只在开机执行：有限等待系统完成启动和用户 0 首次解锁，读取持久化开关，仅 AUTO_RUN 时发一次 BOOT_START 启动请求，随后退出。不常驻、不定时检查、不自动重启。
- 当前等待上限为 120 轮，每轮 5 秒加有界系统查询。若超时、Root 授权失败、启动失败或之后崩溃，由用户通过管理界面手动启动/恢复；不得绕过锁屏。
- 删除 RootHealth、周期心跳、PID 健康监控、崩溃重试及监督器锁。保留核心内部对 HDMI/手柄业务操作的有限重试，不是进程监督。
- 管理界面保留开机自启开关、连接/启动、停止、刷新状态；0.2.3 真机已验证进程级 restart 与只读外屏交接；特权焦点修复及独立故障恢复仍待验收。
- 0.2.4 改为非导出 BootstrapService（shortService），只在启动期间保留临时前台通知，绑定 Root daemon 后执行 START，记录确认或失败并立即退出。仍须验证实际 Binder 调用身份、冷启动及首次解锁；未安装模块。APK 与 Magisk ZIP 必须配套升级。
- 旧 AUTO_STOP 仍跨重启保留停止意图，明确启动后才恢复 AUTO_RUN。无开机配置或损坏配置默认不启动。

## 验证
CI 对一次性启动策略进行 shell 语法检查与 7 项纯策略断言；不再统计已删除的 14 项监督策略测试。既有 19 项 JVM 核心测试仍适用。签名、Android 构建与真机结果分别记录。

- [一次性启动 CI 46272698442](https://github.com/to-o/gamecenter/actions/runs/46272698442)：成功，7/7。
- [移除 RootHealth 后的 Android 编译](https://github.com/to-o/gamecenter/actions/runs/46272707760)：独立构建任务，实机尚未安装。

## 2026-11-30 0.2.3 真机缺陷与 0.2.4 修复设计

BOOT_START 持有 goAsync PendingResult 约 8 秒，libsu 的同应用 Binder 回传广播在同一进程队列中阻塞，直到前者超时才投递。两次真机复现；仅拉起 root 进程，未执行核心 START。0.2.4 改用短时前台启动桥，立即返回 onStartCommand，不持有广播，15 秒绑定超时、20 秒 IPC 超时、START_NOT_STICKY，无自动重试、无新增常驻进程。启动日志区分请求、实际核心 START 和失败；AUTO_STOP 继续禁止启动。详见测试记录。尚未完成 0.2.4 真机验收。
