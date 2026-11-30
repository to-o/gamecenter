# HDMI 1080p60 物理模式优先

- 需求：优先协商实际物理 1080p60，再恢复 Jarn。Android AOSP DisplayManagerShellCommand 提供 per-display user preferred mode；DisplayManagerService 按物理设备持久化。
- 实现：支持模式枚举、59.94/60Hz、仅 HDMI 作用域、前台/隐藏游戏保护、一次请求及有界读回、逻辑尺寸兜底。
- 当前手机远程命令无回执，0.5.2 安装结果未知。未执行真机物理模式切换或安装 0.5.3，独立恢复路径未确认。CI 和真机验证待完成。
