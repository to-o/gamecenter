# HDMI 残留任务恢复（0.5.2 候选）

## 0.5.1 真机复现及临时恢复

- 海信 HDMI，新物理身份，动态 Display 15，4K 30Hz；小外屏 Display 1。核心 MANUAL_RUN，DEGRADED，HDMI task section 空，电视截图镜像 GameCenter。
- Stage t276、Deck t277 均留在 Display 1。反复 am start Stage 无法迁移既有 singleTask。
- PASS（手动）：核对身份及任务，逐个 `am display move-stack` 移至 HDMI；双屏截图确认 Deck 与 GameCenter 分离，无游戏被杀。
- PASS（手动）：仅 HDMI `wm size 1920x1080 -d <current HDMI>`，读回 physical 3840x2160 / override 1920x1080；Deck 保留、外屏 748x720 未变。物理 30Hz 未修改。
- 0.5.2 自动化回归：PASS（148 项 JVM、20 项生命周期结构检查）；候选 APK 真机安装与实际拔插验收 NOT TESTED。保持 Extend、现有系统配置及手动生命周期。

## 候选构建与升级预检

- 源码提交 `942ddfc287752e96b6ba3d681a9ed3e4117bf331`；CI `46402704005`、签名 `46402703954` 均成功。
- 14 项新增测试含残留任务迁移、混合/重复/截断任务保护、逻辑尺寸读回及迁移后 1080p 恢复链路。
- 手机侧已下载 `~/gamecenter-0.5.2-run46402703954/GameCenter.apk`，SHA256SUMS 校验 PASS；签名与 0.5.1 一致，versionCode 20。
- 升级预检：HDMI 未连接，旧版 0.5.1 Root 核心运行，手柄路由日志 entries 为空；马里奥 NativeActivity 位于 Display 0 前台且进程存活。为避免打断游戏，未切换前台、停止核心、安装或启动候选版。
- 真机自动迁移、1080p 自动恢复与拔插回归仍 NOT TESTED；游戏结束后进行正常手动停服务、确认进程退出、同签名升级与实际 HDMI 验收。
