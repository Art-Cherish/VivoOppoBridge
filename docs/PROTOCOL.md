# Enco X3 / vivo 桥接协议矩阵

## 1. 端点与方向

- OPPO 私有通道：Bluetooth Classic RFCOMM，UUID `0000079a-d102-11e1-9b23-00025b00a5a5`。
- vivo GAIA 兼容通道：RFCOMM `00000837-d102-11e1-9b23-00025b00a5a5`（仅保留纯字节翻译代码/测试，生产版本通过 ConnectCenter/TWS 接口层直接驱动 OPPO 命令）。
- 多字节字段：OPPO 小端，GAIA 大端；均为流式帧，帧尾无校验。
- **不接管音频**：A2DP/HFP/系统蓝牙路由保持系统原生；模块只维护一个控制 RFCOMM 会话。

## 2. OPPO OPO 帧

```text
AA | TotalLen(7+N) | 00 00 | Command(2 LE) | Sequence(F0) | PayloadLen(2 LE) | Payload
```

- `TotalLen = 7 + PayloadLen`；`PayloadLen == TotalLen - 7` 才接受。
- `OppoStreamDecoder`：支持任意拆包、粘包、前导噪声；长度不一致时只丢一个头字节并重同步。
- 默认 sequence `F0`。

| 能力 | 请求 / 响应 | 载荷与处理 | 证据等级 |
|---|---|---|---|
| 通知支持 | TX `0x0200`，RX `0x8200` | `00 count ids...`；过滤 `0xF0..0xFF` 调试 ID；不足 count 字节则拒绝 | 参考 + 真机样本 |
| 读取产品 ID | TX `0x0103`，RX `0x8103` | `00 id(3 字节小端)`；Enco X3 真机 `00 10 74 06` → `0x067410` | 真机实测 |
| 通知订阅 | TX `0x0205` | `count ids...`，count = ids.size | 参考 |
| 全部电量 | TX `0x0106`，RX `0x8106` | 真机 `00 count` 前缀 + 二元组 `[Component(1/2/3), Raw]`；兼容旧版无前缀。`percent = Raw & 0x7F`，仅 `0..100` 接受；`Raw & 0x80` 表示充电 | 真机样本 + 参考 |
| 增量电量推送 | RX `0x0204` | `01 count pairs...`；至少 `count*2` 字节完整；只改出现的部件，其余保留 | 真机样本 + 参考 |
| 查询降噪 | TX `0x010C` 载荷 `01 01` | 真机响应 `00 01 01 <掩码>`，如 `00 01 01 08 00`=关闭；兼容旧式裸 `01 01 primary secondary` | 真机样本 + 参考 |
| 设置降噪 | TX `0x0404` 载荷 `01 01 <掩码>` | Enco X3：ANC=`02`，OFF=`01`，通透=`04`。**先等 `0x8404 [00]` 和/或主动事件，再查询 `0x010C`**；同一批立即回读会被固件拒绝为 `0x8404 [0E]` | 真机实测 |
| 状态表 | TX `0x010D`，RX `0x810D` | 真机 `00 count` 前缀，随后 `id/value` 对；兼容旧版 count-first。9 对样本中 `05=1` 游戏 feature。必须完整 | 真机样本 + 参考 |
| 游戏低延迟设置 | TX `0x0403` 载荷 `<feature> <00/01>` | family feature `0x05`；`0x28` 无公开依据，已移除 | 参考保守映射 / 待确认 |
| 空间音频设置 | TX `0x0422` 载荷 `<mode>` | 0=关，1=固定，2=头动；RX `0x0510` 状态 | **实验性** |
| 降噪写入应答 | RX `0x8404` | `[00]` 表示接受；`[0E]` 是本次捕获到的失败应答（立即回读批次），不产生状态确认 | 真机实测 |
| 降噪主动事件 | RX `0x0204` | 载荷 `03 01 01 <掩码>`；掩码 `0x0010` → ANC，`0x0100` → 通透，`0x0008` → 关闭。事件可能早于 `0x8404` 到达 | 真机实测 |
| 空间音频上报 | RX `0x0510` | 首字节 mode，仅 0..2 接受 | **实验性** |

### 降噪读值映射

| OPPO primary/secondary | 统一模式 | vivo wire（兼容路径） |
|---|---|---|
| `02` + 空/`00` | ANC | `00` |
| `01` + 空/`00` | OFF | `01` |
| `04` + 空/`00` | TRANSPARENCY | `02` |
| `00` + `01/02` | TRANSPARENCY | `02` |
| `00` + `08` | ANC | `00` |
| `08` + 空/`00` | OFF | `01` |
| `10/20/40/80` + 空/`00` | ANC（投影，不伪称强度档） | `00` |
| 其他 | 拒绝，保持旧状态并记日志 | — |

Enco X3 真机上报的 `00 01 01 <mask>` 按子索引位解释：`0x0008` 位 3 → OFF、`0x0010` 位 4 → ANC、`0x0100` 位 8 → TRANSPARENCY。写入使用目标掩码单 bit（`01`/`02`/`04`），回读使用归一子索引（3/4/8）。[lingyired/status-trio](https://github.com/lingyired/status-trio) 的 2026-11-11 Enco X3 实测记录与本项目 Android 17 真机的 `0x810C/0x0204` 样本一致。

### Enco X3 降噪闭环

```text
click ANC
  -> AA 0A 00 00 04 04 F0 03 00 01 01 02   (write top-level mask)
  <- AA 06 00 00 04 84 F0 01 00 00          (ACK success; [0E] means failure)
  <- AA 09 00 00 04 02 F0 05 00 03 01 01 10 00 (active state, mask 0x0010 = ANC sub-index 4)
  -> AA 09 00 00 0C 01 F0 02 00 01 01        (optional authoritative readback 0x810C)
```

同一批“写入 + 立即查询”在 Enco X3 上可能收到 `0x8404 [0E]` 且旧状态不变。实现必须先处理成功 ACK/主动事件，必要时再发 `0x010C`；不匹配的回读只展示真实设备状态，不允许伪造确认。

## 3. vivo GAIA（兼容与单测）

- 帧：`FF Version(03/04) Flags 00 PayloadLen Vendor(2 BE) Command(2 BE) Payload`。
- 握手请求 `000A/0300` → `000A/8300` 载荷 `00 03 03 01`。
- 电量查询 `001B/0207` → `001B/8207` 载荷 `00 Left Right Case Flags`。
- 降噪查询 `001B/0230` → `001B/8230` 载荷 `00 mode 04 00`。
- 降噪设置 `001B/0130` 载荷 `<mode> 04 00`；仅回读匹配后生成 `001B/8130 00 <mode> 04 00` + 二次 `8230`。

上述 GAIA 帧仅保留给兼容测试与后续虚拟 vivo 端点场景；1.4.4 的生产链路通过原厂接口层直接驱动 OPPO 命令。

## 4. IPC 与安全边界

- Authority：`dev.ecobridge.vivooppo.bridge`。
- Provider 方法：`get_state`、`publish_state`、`get_settings`、`save_settings`、`enqueue_control`、`take_controls`、`ack_control`、`log`、`get_logs`、`clear_logs`。
- `Binder.getCallingUid()` 对照：模块自身、UID 0/1000、`com.android.bluetooth`、`com.android.settings`、`com.vivo.connbase*`、`com.android.vivo.tws*` 等受信任系统包；其他 UID 返回 `ok=false`。Provider 导出的只是受限 IPC 接口，不是公开文件或任意第三方控制入口。
- 控制消息是 `BridgeAction + mac + value` 的强类型 JSON；蓝牙进程收到广播后从 Provider 重新读取队列，不信任广播附带字段，执行成功后 `ack`。队列 TTL 15 秒、日志环 300 行、设置/状态小 JSON。
- Provider 自身不操作耳机；Bluetooth 是唯一硬件 I/O 所有者，避免多进程抢 RFCOMM。
- **ConnectCenter 注册路径**：`VivoBatteryHelper.mDeviceBatteryRecordMap` 写入记录 → `ConnbaseConnector.bindDevice` → `reportDeviceStatus(device,true)`（原厂发 battery property）→ `ConnectCenterImpl.reportBusinessInfo` 仅发送 `{"propertyChange":...}` 更新降噪状态。只调用 UI 解析 Hook 不会创建设备磁贴。
- **ConnectCenterObserver**：Hook `createSupportServiceList` 返回 `twsconn_noice_reduction`，`createSupportOptionList` 返回 `key_noice_reduction/key_transparent/key_close`，`createPropertyJson` 合并噪声项，`onServiceDispatch` 把点击转成 `BridgeControl(SET_NOISE)` 并回调 `onResult(0,"success")`。

## 5. 参考证据

- [silverpoetry/HyperEars](https://github.com/silverpoetry/HyperEars)：OPPO Enco 协议事实、电量/ANC/通知订阅的保守边界与适配器分层（GPL-3.0-only）。
- [Syuuieo/OriginPods](https://github.com/Syuuieo/OriginPods)：ConnectCenter/TWS 接口、状态上报 JSON 形态与蓝牙设备绑定路径（GPL-3.0）。
- [lingyired/status-trio](https://github.com/lingyired/status-trio)：Enco X3 产品 ID、掩码写入与子索引归一实测记录。
- 本项目 Android 17 / OriginOS 17.0 真机记录：产品 ID `0x067410`、真实电量与状态上报、三态 ACK/事件闭环，见 [DEVICE_TEST.md](DEVICE_TEST.md)。
- 旧 `0x28` 游戏模式等未证字段不再作为生产依据。

## 6. 已知未验证点

1. `0x0403/05` 游戏低延迟是否被 Enco X3 当前固件接受；目前只验证了状态表中 feature `05` 的读回。
2. `0x0422/0510` 空间音频是否适用于 Enco X3，以及 ConnectCenter 是否调用 Android `Spatializer`。
3. `VivoTws` 详情页接口：在 Android 17 / OriginOS 17.0 / ConnectCenter 1.7.6.0 上旧 `VipcHelper.c` 签名不匹配，仍待适配。
4. 其他 ROM 的混淆类名会变化。已验证目标版本的解析器为 `r3.z.t`、选项管理与 SoundItem holder 为 `q0`；其他版本需要独立确认。
