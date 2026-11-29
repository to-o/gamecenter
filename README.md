# GameCenter

面向 Root Android 设备的独立 HDMI 游戏主机管理系统，优先支持 Galaxy Z Flip5 / One UI 8。

## 第一阶段目标

- 开机自动启动与单一核心服务；异常退出后手动恢复。
- 自动识别并绑定外接游戏手柄，恢复 HDMI 输入焦点。
- 提供可独立使用的管理界面，支持服务状态、启停、重启、一键修复及日志。

## 架构

采用原生 Android APK + 单一 Root 核心服务 + 一次性 Magisk 开机启动入口（无独立监督进程）。复用 Extend 的特权显示及输入路由接口；Jarn 作为外屏游戏前端。正式运行不依赖 ADB、Python 或 Termux。

- [正式架构设计 v1.1](docs/architecture.md)
- [开发及验收约定](AGENTS.md)
- [历史研究、现有脚本与真机记录](https://github.com/to-o/android-external-game-launcher-research)
- [Extend Fork（参考实现）](https://github.com/to-o/android-display-extend/tree/develop/gamepad-router)

## 当前状态

设计基线已确认。此新仓库尚未实现或发布 APK、核心服务、Magisk 模块；旧设备方案继续保留，待新实现通过验收后迁移。
