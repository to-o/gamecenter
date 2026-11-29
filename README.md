# GameCenter

面向 Root Android 设备的独立 HDMI 游戏主机管理系统，优先支持 Galaxy Z Flip5 / One UI 8。

## 第一阶段目标

- 开机自动启动与单一核心服务；异常退出后手动恢复。
- 自动识别并绑定外接游戏手柄，恢复 HDMI 输入焦点。
- 提供可独立使用的管理界面，支持服务状态、启停、重启、一键修复及日志。

## 架构

采用原生 Android APK + 单一 Root 核心服务 + 一次性 Magisk 开机启动入口（无独立监督进程）。复用 Extend 的特权显示及输入路由接口；Jarn 作为外屏游戏前端。正式运行不依赖 ADB、Python 或 Termux。

- [正式架构设计 v1.0](docs/architecture.md)
- [开发及验收约定](AGENTS.md)
- [历史研究、现有脚本与真机记录](https://github.com/to-o/android-external-game-launcher-research)
- [Extend Fork（参考实现）](https://github.com/to-o/android-display-extend/tree/develop/gamepad-router)

## 当前状态

设计基线已确认。`develop/core-foundation` 已实现 Java 核心策略及串行调度，GitHub Actions 的 19 项模拟平台回归测试通过。Android Root Host、AIDL 和只读诊断 APK 原型已编译通过；按用户要求已移除常驻监督和心跳机制，改为一次性开机启动入口；新版本测试待确认。固定签名、实际 Root IPC、开机自启、系统写操作及实体手柄仍待真机验收。旧设备方案继续保留，待新实现通过验收后迁移。

- [核心实现及验证记录](docs/core-foundation.md)

- [Root Host](docs/root-host.md)
- [开机启动与手动恢复](docs/boot-start.md)
