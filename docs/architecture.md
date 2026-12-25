# GameCenter 统一外屏管理系统架构设计

> **0.5.8 单电视架构**见 [当前说明](../README.md)。以下为历史决策，不再实现旧启动器、手柄路由、焦点修复或遥控。

| 项目 | 内容 |
|---|---|
| 版本 | v1.4 架构基线（ADR-006 纯手动正常运行） |
| 日期 | 2026-11-29 |
| 状态 | 设计方向已确认；实现与真机验收待完成 |
| 主工程 | to-o/gamecenter |
| 目标设备 | Galaxy Z Flip5（SM-F7310），Android 16 / One UI 8，Root，内屏损坏 |

## 1. 背景及范围

现有研究方案使用 Extend、Jarn、Shizuku 与两个 Python/ADB 监听脚本。独立 HDMI 启动及 UHD 外屏 1080p 逻辑分辨率热插拔恢复已通过实际测试；重启后监听进程消失、手柄关联丢失、Jarn 冷启动 Stage→Deck 失败，曾需人工恢复。手柄关联与输入焦点必须分别验证。

第一期仅交付三个核心需求：
1. 手动启动、单一常驻核心；异常退出由管理界面手动恢复。
2. 手柄自动识别、绑定 HDMI、重连及焦点恢复。
3. 独立管理界面：状态、启停、重启、一键修复、日志。

目标体验：重启后从折叠外屏打开 App 并点击启动，再连接电视和手柄使用游戏中心；发生故障可通过外屏、scrcpy 或独立应急通道修复。游戏库、模拟器 ROM 管理、性能监控等暂不纳入第一期。

## 2. 架构决策 ADR-001

采用 **原生 Android APK + 手动启动的单一 Root 核心服务**。独立 GameCenter 仓库为正式主工程，Extend Fork 仅作为可复用代码与系统接口来源；Jarn 继续作为游戏前端。

- 所有常驻业务由一个核心实例执行，控制器仅是代码模块，不是独立进程、守护脚本或重复调度器。
- 管理界面独立于核心生命周期；界面退出不停止核心，核心退出也能经独立控制通道恢复。
- 不再提供 Magisk 开机模块或自启入口；仅手动启动，不常驻监督、不心跳、不自动重启。核心故障由管理界面或独立应急通道手动恢复。
- 正式运行不依赖 Python、ADB、Termux、PRoot、MMRL、runit 或 WebUI 容器。ADB/scrcpy 可用于诊断及独立恢复。
- 优先复用 Extend 的显示和输入特权接口，参考 Shizuku Root UserService、Binder；具体 root Java 进程托管和 IPC 注册方式需先原型验证，不假设普通 Service 自动取得 root。
- 优先原生 API 和特权 Binder；必要时才评估局部 LSPosed/Framework 适配。
- 保持游戏直接在物理 HDMI 渲染，不默认引入镜像编解码或输入转发。

```mermaid
flowchart TD
    UI["GameCenter APK 管理界面"] -->|"受控 Binder/AIDL"| Q
    UI -->|"核心离线：手动恢复"| MANUAL["独立特权控制入口"]
    MANUAL --> Q
    subgraph CORE["GameCenter Core：唯一业务常驻实例"]
      Q["串行事件队列 · 状态机 · 配置 · 日志"]
      Q --> D["DisplayController"]
      Q --> I["InputController"]
      Q --> L["LauncherController"]
      Q --> H["HomeController"]
      Q --> R["RecoveryController"]
      Q --> S["ServiceController"]
    end
    D --> API["Android API / 特权 Binder"]
    I --> API
    L --> API
    H --> API
    R --> API
    S --> API
    API --> OS["One UI / Android Framework"]
    L --> J["Jarn 游戏中心"]
```

## 3. 模块职责

| 模块 | 职责 |
|---|---|
| app | 状态查询、命令提交、结果展示、确认与日志；适配电视 DPAD、手柄、鼠标、触屏、scrcpy |
| core | 唯一核心实例、统一事件队列、状态、控制器生命周期、配置及日志 |
| DisplayController | 识别可信物理 HDMI，处理连接/断开/模式变化，分辨率策略与读回验证 |
| InputController | 枚举外部非虚拟 GAMEPAD/JOYSTICK，建立 Descriptor 到物理 Unique ID 关联，支持多手柄、重连、校验及焦点修复 |
| LauncherController | 指定 HDMI 启动 Jarn，验证 Stage/Deck、实际窗口与焦点；保护运行中的游戏 |
| HomeController | 外屏游戏会话快捷返回，避免影响内屏；现有 logcat 补偿只作临时兼容原型 |
| ServiceController | 状态、统一启停和命令接口，提供手动恢复接口 |
| RecoveryController | 依赖恢复、有限重试、错误分类、诊断与一键修复 |
| privileged | 特权接口、版本适配、权限检查、Binder death/reconnect、调用校验 |

## 4. 生命周期与状态机

```mermaid
stateDiagram-v2
    [*] --> WAIT_SYSTEM
    WAIT_SYSTEM --> WAIT_UNLOCK: 系统就绪但未解锁
    WAIT_SYSTEM --> IDLE: 依赖及用户就绪
    WAIT_UNLOCK --> IDLE: 用户解锁
    IDLE --> CONNECTING: HDMI 接入
    CONNECTING --> CONFIGURING: 显示器就绪
    CONFIGURING --> READY: 分辨率/前端/输入校验
    READY --> GAMING: 游戏启动
    GAMING --> READY: 返回或退出
    CONNECTING --> RECOVERING: 初始化失败
    CONFIGURING --> RECOVERING: 配置失败
    READY --> RECOVERING: 依赖异常
    GAMING --> RECOVERING: 依赖异常
    RECOVERING --> CONFIGURING: 安全重试
    RECOVERING --> DEGRADED: 重试耗尽
    DEGRADED --> CONNECTING: 新事件或手动修复
    CONNECTING --> IDLE: HDMI 断开
    CONFIGURING --> IDLE: HDMI 断开
    READY --> IDLE: HDMI 断开
    GAMING --> IDLE: HDMI 断开
    RECOVERING --> IDLE: HDMI 断开
    DEGRADED --> IDLE: HDMI 断开
```

- 用户明确启动后检查必要系统服务和用户解锁；不注册开机入口，不绕过锁屏。
- DisplayListener 和 InputDeviceListener 回调统一投递至串行事件队列，去抖、按连接代次取消过期任务；耗时 Binder/IO 不阻塞 UI 主线程。
- 已连接、已配置、已校验分别管理；失败不能永久标为完成。有限重试与退避；超限进入 DEGRADED 并允许手动修复。
- 不设常驻 supervisor。用户 stop 后不自动拉起；异常退出后手动启动；restart 先确认旧实例退出再启动。
- 服务重启先重新发现实际状态，不盲目抢占已运行游戏。

## 5. HDMI 分辨率与游戏中心

- 动态识别可信物理 HDMI，排除内屏、封面屏、scrcpy 私有虚拟显示器；多个物理 HDMI 时遵循明确目标策略，不猜测。
- 保存物理显示器配置，不能依赖动态 Display ID。UHD 外屏默认逻辑 1920×1080，2K/1080p 保留原生逻辑模式，可手动覆盖。逻辑覆盖并非改变 HDMI 物理输出模式。
- 实测 One UI 新连接无 Activity 时 wm size 可能静默不生效；需要分阶段初始化并校验。允许安全地先启动前端，再对分辨率做有限重试，不因此强停游戏。
- Jarn 当前使用 Stage 公开入口、内部 Deck 切换；需验证冷启动与已有任务两条路径。Jarn 页面记忆保留，不假定固定 Canvas。对失败提供明确状态与手动恢复，避免无条件重复切换。
- 只在合法连接边沿、游戏退出或用户明确请求时启动前端；若游戏正在前台，默认保留会话。焦点、窗口 Surface 与实际外屏画面分别验收。

## 6. 手柄管理

- 依据 Android InputDevice 的 GAMEPAD/JOYSTICK 与 isExternal，过滤鼠标、普通键盘、内部和虚拟设备；不限定品牌及连接方式。
- 复用 Extend IInputManager.addUniqueIdAssociationByDescriptor，兼容性回退须验证。使用 Descriptor 与物理 Display Unique ID；数字 ID 只用于当前操作，不持久化。
- 手动启动、HDMI 重连、手柄新增/重连、Binder 恢复、手动修复均触发统一 reconcile。
- 系统关联必须读回并验证，内存缓存不能当作成功证据。区分本服务拥有的关联与用户/其他组件的关联；安全解绑/还原，避免覆盖非本服务配置；防止 input changed 自触发风暴。
- scrcpy 控制内屏时保持外屏手柄关联；输入焦点可能仍需恢复，不以关联成功替代实体按键测试。
- Home 仅处理指定外屏会话与手柄，避免系统 Home 被全局抢占；若系统策略在无障碍前消耗 Home，优先查证可用特权路径，必要时评估局部 Hook。

## 7. 管理界面及控制契约

首页显示：核心状态、手动运行方式、依赖状态、物理 HDMI 与逻辑分辨率、Jarn/游戏状态、手柄连接/绑定、最近异常及日志。区分实际读回、请求中、失败及未知状态。

操作：启动、停止、重启、一键修复、重新绑定手柄、恢复游戏中心、恢复外屏焦点、设置 1080p、查看/导出脱敏日志。支持电视 DPAD/手柄，也可在内屏经 scrcpy 操作。

统一控制命令（拟定契约，不代表已实现）：
- status, start, stop, restart, repair, logs
- rebind-input, restore-launcher, restore-focus, apply-display-policy

Binder/AIDL 使用明确类型请求、权限校验、调用者 UID/签名验证、任务 ID 与结构化执行结果；不暴露任意 shell、任意系统命令或未认证网络接口。核心离线时，独立特权恢复入口仍可执行受限 start/restart/status。停止/重启服务不等同于停止游戏或重启手机。

一键修复顺序：检查依赖与核心健康 → 恢复服务 → 识别 HDMI → 校验分辨率 → 恢复输入关联 → 检查外屏焦点 → 必要时恢复 Jarn。游戏运行时只做无破坏性修复，涉及会话/分辨率重建须提示并确认。

## 8. 工程与交付

```text
gamecenter/
├── app/             # 管理界面 Android APK
├── core/            # 唯一后台业务服务
├── privileged/      # 系统特权 API / IPC
├── tests/           # 单测、集成及验收
├── docs/
└── .github/workflows/
```

以上为目标结构。2026-11-29 ADR-003：取消独立监督模块、心跳、自动崩溃重启，保留业务级有限重试。2026-11-30 ADR-004：取消开机自动启动，改为纯手动启动；保留运行后的事件驱动业务。Kotlin/Java 为主要实现语言；配置采用版本化 JSON，原子写入；日志有限保留、轮转及脱敏。APK 固定独立 applicationId、持久签名及递增 versionCode；GitHub Actions 构建、签名及校验 APK/证书指纹/SHA256，私钥只保存在用户安全备份及受控 Secrets，不进入仓库。新工程不能假定继承官方 Extend 签名或已配置 Secrets。最终交付一个签名 APK。

## 9. 迁移与恢复

1. 保留现有官方 Extend、Jarn 与 Python 原型，建立独立控制通道并核验。
2. 先实现核心接口和只读诊断，验证 root 进程启动、IPC、服务健康及退出。
3. 逐项迁移 HDMI、分辨率、前端、手柄、Home 逻辑，禁止旧新实例同时修改同一系统状态。
4. 完成管理 UI、固定签名构建与手动生命周期。先不替换官方 APK，不默认修改全局 Home、系统服务或内屏。
5. 真机验证通过后再停用旧 Python 监听，保留旧版与恢复操作说明。
6. 确认独立恢复通道、首次解锁及回退后，才经用户同意做重启测试；不清除个人数据/游戏存档。

## 10. 开发及验收

| 编号 | 工作 | 验收标准 | 当前状态 |
|---|---|---|---|
| GC-01 | Root 核心与 IPC | 一个核心实例，授权客户端可查询和控制，未授权拒绝 | 待开发 |
| GC-02 | 手动生命周期 | 打开 App 不启动；点击启动才运行；主动 stop 或异常退出不被拉起 | 0.4.0 实现，待验收 |
| GC-03 | HDMI 与分辨率 | UHD 实际拔插、同 ID 模式变化和冷启动均恢复 1080p，内屏不变 | 旧原型部分验证 |
| GC-04 | Jarn 恢复 | 冷/热启动均进入 HDMI Deck；不抢占游戏 | 旧原型部分验证 |
| GC-05 | 手柄路由 | Switch Pro、GameSir 等实体手柄及多手柄，先后接入、休眠、HDMI 拔插均可操作外屏 | Extend 源码原型，未真机验收 |
| GC-06 | 焦点与 Home | scrcpy 内屏使用后可恢复外屏控制，Home 返回不强停游戏 | 旧原型部分验证 |
| GC-07 | 管理界面 | 核心正常与异常时可执行启停、重启、修复、日志查询 | 待开发 |
| GC-08 | CI 固定签名 | 构建、验签、同签名覆盖升级成功，签名私钥不公开 | 待开发 |
| GC-09 | 端到端恢复 | 内屏损坏条件下，实际重启、服务崩溃及拔插后恢复；有独立回退路径 | 待验证 |

开发顺序：GC-01/02 → GC-03/04/05 → GC-06/07 → GC-08/09。CI 可并行准备；任何自动化测试都不能替代实体手柄、物理电视画面及真实重启验收。每轮实机测试记录命令、环境、结果和证据边界，区分 PASS、FAIL、PARTIAL、NOT TESTED。

## 11. 参考工程

- [原研究项目及真机验证](https://github.com/to-o/android-external-game-launcher-research)
- [Extend Fork](https://github.com/to-o/android-display-extend/tree/develop/gamepad-router)
- [Extend 上游](https://github.com/jqssun/android-display-extend)（参考 v0.0.27）
- [Shizuku](https://github.com/RikkaApps/Shizuku)
- [Magisk](https://github.com/topjohnwu/Magisk)
- [Jarn](https://github.com/BrianJr03/Jarngreipr)
- [scrcpy](https://github.com/Genymobile/scrcpy)

复用代码前核对上游许可证、依赖及版本，保留必要版权/许可声明。新仓库不提交设备唯一标识、签名密钥、ADB 凭据、私人截图。本文是经用户确认的架构方向，不代表任何新服务已安装或验收完成。

## ADR-005 — 分操作授权
手动启动即正常业务运行。可信物理 HDMI 的 EMPTY/STAGE/明确管理交接允许恢复固定 Jarn 组件，仍执行新鲜观察、身份核对、游戏保护及有限重试。输入关联、分辨率、显式焦点和 Home 补偿保留高级授权，旧 write-policy 不自动迁移授权。过渡 UNKNOWN 只有限重新观察，不执行系统动作。不开机启动，不增加监督。

## ADR-006 — 纯手动正常运行
用户确认取消高级授权及双构建，覆盖 ADR-005 的高级授权部分。用户明确点击启动/重启即授权正常业务；保留 Root、解锁、可信 HDMI、新鲜前台及手柄身份检查、路由归属日志与冲突保护、有限重试。Home 补偿仅在已确认 HDMI 游戏会话和已验证输入路由时处理，不拦截全局 Home。遗留绑定恢复仍需人工确认并停止核心调度。旧授权文件不再读取，保留为无效历史数据，不改其他 Magisk/Extend 配置。不新增后台进程或开机入口。Android 关联没有 CAS/所有者标识，部署时必须避免其他路由写入者并验证独立恢复通道；真实手柄、UHD 与 Home 特权操作待验收。

## ADR-007 — 生命周期与热插拔收敛
核心生命周期独立于 HDMI/手柄业务状态，管理屏焦点不再使已就绪 Deck 降级。显式离线停止可连接已有或空闲 Root daemon 完成清理，但不提交 START；保留运行意图撤销与停止失败可诊断。保留物理 HDMI remove 事件，即使随后复用逻辑 ID；短暂观测不确定最多三次重读。手柄清理不确定时仅允许经校验的 Jarn 恢复，不允许继续输入、分辨率或焦点写入。相同会话内用户可能主动关闭 Jarn，仍不强行周期拉起，手动修复或新 HDMI 会话恢复。无新服务、轮询或开机入口。

## ADR-008 — 0.5.0 convergence
One shared ControllerInventory; cached route observation may skip only redundant stale cleanup reads, never authorize writes. Idle with no controller and no owned/unresolved route skips input dump; input/activity read failures are isolated from HDMI discovery. Bounded first-event debounce. HdmiSession groups recovery flags and budgets. RunIntentStore retains legacy filename for safe in-place upgrades. IPC is two fixed methods execute/getStatus (all device/log info in snapshot); process restart is client stop/death/start, no logical restart exposed. Remote keys are fixed enum, session-generation checked, executed once on core queue, fresh HDMI and Deck task verified; explicit Home only known game/Stage/empty/Deck, no arbitrary application input. Three pages Home/Remote/Manage. Two CI workflows. No new daemon or watchdog. Physical controllers, UHD and actual hardware acceptance still require evidence.

## 0.5.1 physical cover polish
All four remote rows retain 48dp targets and compact vertical margins. Successful remote presses do not obscure the controls with toasts; one coalesced readback is queued, never a repeat injection. Explicit Stop remains available even after a prior stop failure cleared the persisted run intent; may bind an inert daemon for cleanup only. UI displays confirmed stopped only after Binder death within the current Activity, not from persisted intent alone.

## 0.5.2 HDMI 会话恢复修订

HDMI 空任务或已确认 Stage 恢复期间，从完整 ActivityTaskManager per-display history 定位用户 0 的单 Activity Jarn 根任务，优先迁移残留 Stage、再迁移 Deck；无残留时才启动 Stage，Stage 已在 HDMI 时才允许 X 切换。拒绝混合、重复、截断、其他外接屏或未知目标，迁移前重新验证物理身份、前台与任务计划，仍使用同一串行队列和有限重试。逻辑尺寸采用 DisplayInfo override/base 读回，物理模式不变；独立确认的 Deck 分辨率操作不因输入清理不确定而阻塞。真实游戏不迁移，不改系统全局设置。

## 0.5.3 HDMI physical-mode-first

在新 HDMI 会话或显式修复中，枚举实际支持模式，若存在 1920×1080 59.9–60.1Hz 且当前未达到目标，先通过 `cmd display set-user-preferred-display-mode WIDTH HEIGHT REFRESH DISPLAY_ID` 提交一次单显示器首选模式（Android 按显示器持久化）。读取实际 Display.Mode 验证，不将首选值误报为生效。有限读回后无论模式请求被拒绝或忽略，恢复原 Jarn/1080p 逻辑策略；不重复写入相同偏好。仅确认目标 HDMI 无其他应用或游戏任务时允许切换，所有动作串行执行。Android 初次链路协商仍可能短暂使用 EDID 默认模式；不保证厂商接受首选模式。尚未真机验收。

## 0.5.23 显示恢复范围

显式 STOP 先写停止标记，撤销临时全局设置，再处理物理屏幕记录。只有全局恢复成功、当前屏记录核验完成且延后记录的显示拓扑复核一致，才可清除停止标记。按 uniqueId 匹配，数字 displayId 只用于本次核验后的系统命令。离线记录仍在原版 v1 文件内，沿用 16 条上限。未知拓扑、损坏记录、当前目标恢复失败及写入回读不一致均保留失败状态。接回旧屏后显式停止才恢复，防止接线时干扰游戏。系统命令与物理热拔插无法原子化。
