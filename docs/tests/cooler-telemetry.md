# 红魔磁吸散热器 8 Pro：只读监测候选版

在 GameCenter → 监测详情 → 红魔 8 Pro → 连接散热器。首次按需授权。不会自动开启蓝牙；不用启动电视模式或 Root。离开监测详情或 Activity 进入后台立即断开。多个同型号设备需要手选。

六秒前台扫描，名称或 Nubia 0x08CA 型号前缀识别。实际使用 ScanResult 中的设备建连；核对 D520… 服务、1015 通知与标准 CCCD，只写 CCCD 开启订阅，不会发送风扇、功率、温控、灯光或升级命令。无后台服务、无自动重连。单项超过十五秒不再显示旧值；— 代表未收到新数据而不是零。

协议依据：[ColdFront 8 Pro 协议](https://github.com/wxmyyds/ColdFront/blob/282a6db2bf93677158dc784ad158b0238a553a52/docs/protocol/protocol-8pro.md) 和 [RedMagic Cooler BLE](https://github.com/Maheidem/redmagic-cooler-ble)。按独立实现解析标签 04/08/09；04 为带符号原始温度再减 6，仅标为散热器估温，不是手机温度，也不是经过校准的传感器。功率是设备上报值，不是手机功耗。其他机型、单独遥测特征的回退、持续后台监控均不在本次范围。

验收：CoreTests、CoolerTests、check-manual-lifecycle.py；具体实机结果另行记录。需要验证：附近权限拒绝；关闭蓝牙；头玩占用；正常连接并将三个数值与官方应用分开比对；设备断电；连续断连/重连；离开监测页、App 后台后不再扫描，并确认原有 HDMI 状态不变。未实测前不将上述项标为通过。
