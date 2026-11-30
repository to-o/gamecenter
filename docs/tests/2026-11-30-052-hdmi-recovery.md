# HDMI 残留任务恢复（0.5.2 候选）

## 0.5.1 真机复现及临时恢复

- 海信 HDMI，新物理身份，动态 Display 15，4K 30Hz；小外屏 Display 1。核心 MANUAL_RUN，DEGRADED，HDMI task section 空，电视截图镜像 GameCenter。
- Stage t276、Deck t277 均留在 Display 1。反复 am start Stage 无法迁移既有 singleTask。
- PASS（手动）：核对身份及任务，逐个 `am display move-stack` 移至 HDMI；双屏截图确认 Deck 与 GameCenter 分离，无游戏被杀。
- PASS（手动）：仅 HDMI `wm size 1920x1080 -d <current HDMI>`，读回 physical 3840x2160 / override 1920x1080；Deck 保留、外屏 748x720 未变。物理 30Hz 未修改。
- 0.5.2 自动化回归：待 CI；候选 APK 真机安装与实际拔插验收 NOT TESTED。保持 Extend、现有系统配置及手动生命周期。
