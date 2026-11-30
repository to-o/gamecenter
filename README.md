# GameCenter

面向 Root Android 设备的独立 HDMI 游戏主机管理系统，优先支持 Galaxy Z Flip5 / One UI 8 的折叠外屏。

## 当前架构（0.5.5 Manual First）

- 打开 App 不启动核心；用户点击启动或明确重启才连接/启动单一 Root daemon。退出管理界面后已启动的核心继续处理 HDMI 与手柄事件，主动停止或异常退出不自动拉起。
- 取消全部 GameCenter 开机启动入口、Magisk ZIP、自启开关；仅交付同签名 APK。手机原有 Magisk Root 环境保留。
- 原生小外屏 UI + libsu/AIDL + 串行核心状态机；Jarn 为 HDMI 游戏前端。运行不依赖 ADB、Python、Termux。
- 手动启动后启用正常业务：Jarn 恢复、外接手柄绑定、UHD 逻辑分辨率策略、显式焦点修复及受限 Home 补偿。取消高级授权和试验构建；每项操作仍独立核对身份、冲突及运行状态，实体手柄仍待验收。

[架构设计](docs/architecture.md) · [手动生命周期](docs/boot-start.md) · [项目约定](AGENTS.md) · [真机记录](docs/tests/) · [历史研究](https://github.com/to-o/android-external-game-launcher-research)

- 三页小外屏：首页、遥控、管理；固定 IPC execute/getStatus；遥控仅针对新鲜确认的 HDMI Deck 或明确已知游戏返回。统一手柄枚举，稳定路由可跳过冗余只读检查。
- CI 统一为 ci.yml 与 release.yml；硬件验收见 docs/tests/。

- HDMI 恢复优先复用或迁移内屏/外屏残留的独立 Jarn 任务，逐次验证目标，不重复启动已有 singleTask；逻辑尺寸使用 WindowManager 读回，Deck 恢复后执行 1080p 策略。逻辑尺寸与物理输出分别验证。

- HDMI 优先请求实际支持的 1920×1080 60/59.94Hz 物理首选模式，确认实际模式后再恢复 Jarn；一次请求、有限读回，未生效则回退原有逻辑尺寸策略。仅指定物理 HDMI，系统按显示器持久化首选模式；不改全局模式、内屏或小外屏。

- 0.5.4：已验证的 Galaxy Z Flip5 固件使用高通外接屏热插拔属性预配置 1080p60；属性随手动服务生命周期管理，不引入额外进程。其他固件保留原策略。详见 docs/tests/hdmi-vendor-054.md。

- 0.5.5：移除管理界面强制常亮和 3 秒缓存轮询；仅在状态事件或页面恢复时读取缓存，显式刷新仍执行真实观测。过滤无实际几何/模式/电源变化的显示回调、非手柄输入回调；无 HDMI 且无遗留路由时仅枚举手柄。游戏中保留真实热插拔、Home 和有限重试。详见 docs/tests/low-power-055.md。

- 0.5.6：增加实际 Root 核心构建身份握手；旧核心仅允许状态查询和显式停止/重启；IPC 区分排队取消与执行未确认；复用已有事件源监听任务切换，不增加轮询或进程。

- 0.5.7：读取物理模式清单、DRM Connector 及 EDID 指纹；已验证 EDID 才允许新写入厂商 Selector，未知配置使用 Android 标准模式接口。新增持久化显示资源日志（首选模式、逻辑覆盖），显式停止时仅对同一可信物理显示器且安全前台做比对恢复；未完成恢复保留待清理状态。任意 EDID 的动态 Qualcomm flags/selector 获取、多分辨率选择和全资源单文件迁移尚未实现。
