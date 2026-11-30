# 0.3.0 Cover Screen First
基于 0.2.7 四个独立页面继续开发，优先适配 Z Flip5 的折叠外屏（不是 HDMI）。
- 紧凑布局：短标题、服务状态、动态启动/修复主按钮、双卡片、重启/停止、固定四项底部导航；内容可滚动，反馈可点击查看完整内容。根据 Android systemBars/displayCutout insets 保留安全区域；保留宽屏双栏布局。
- HDMI 管理界面只有在最近已确认 HDMI ID 与 Activity 自身显示 ID 一致时才执行原有退后台操作；其他情况调用 REPAIR_ENV，保留小外屏 UI，不强制切换全局焦点、不主动覆盖 HDMI 管理任务或运行中游戏。
- 可见期间每 3 秒读取缓存诊断，onPause 停止，不触发 reconcile；不会新增后台监督进程。手动刷新仍使用原有显式查询。
- Samsung Flex Window Widget 按官方开发文档提供 sub_screen 声明及 SM-F731* 的 cover display 1 入口。仅打开 UI，不发送 Root 操作，不修改启动策略。不保证 One UI 接受 Widget 或首次 Magisk 授权可见；优先复用 MultiStar Launcher。
- 暂不增加虚拟遥控注入、鼠标或新的系统级授权绕过；待外屏、HDMI 焦点和真实手柄独立验证后设计固定白名单输入接口。
- 本轮真机 localhost 离线，尚未确认设备实际显示 ID、cutout、安全区域或安装；保留所有既有安全限制。
参考 https://developer.samsung.com/galaxy-z/flex_window.html
