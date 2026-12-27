# 真机验证与回归清单

> 2026-12-27 的 1.4.4 已在 **Android 17 / OriginOS 17.0 / ConnectCenter 1.7.6.0** 的 vivo 真机上完成连接中心磁贴与三态降噪验收；1.4.5 完成了打开欢律抢占后的连接中心回收验证。本文同时作为其他版本、其他耳机固件升级后的回归清单；未执行的项目不要标记为已验证。

## 0.0 1.4.5 欢律抢占回收验证

- 场景：模块会话正常连接（`CONNECTED`），从桌面打开欢律 `17.6.5`。
- 现象复现：`[BT] RFCOMM session failed ... IOException: bt socket closed, read return: -1`，随后 `reportDeviceStatus(false)`；模块快照为 `connected=false / transport=ERROR`，连接中心卡片显示“未连接 / 连接”。
- 点击连接中心卡片下方 **连接** 后，预期日志顺序：
  1. `[Provider] reconnect: requested background stop of com.heytap.headset`（best effort）
  2. `[BT-ConnectCenter] reconnect dispatch for <MAC> accepted=true`
  3. `[BT] manual reconnect requested for <MAC>`
  4. 若旧会话尚未释放：`manual reconnect retry queued ... after ERROR` → `retrying manual RFCOMM reclaim`（800 ms 后）
  5. `[BT] manual reconnect succeeded for <MAC>` → `bindDevice requested` → `OPPO RFCOMM connected`
- 本次实测第一轮 RFCOMM 失败（`read failed, socket might closed or timeout`），800 ms 后重试，两次完整操作分别在约 1.1 秒与 2.2 秒恢复；卡片恢复 L/R 100%、盒电量和三态控件，欢律后台进程号仍可见，但随后切换降噪/通透稳定生效，未被反向覆盖。
- 预期恢复时间：通常约 1–2 秒，取决于旧会话释放时机；当前重试窗口 25 秒，每 800 ms 重试一次。
- 注意：`killBackgroundProcesses` 只是对后台欢律的 best-effort 请求，不需要额外 LSPosed 作用域；不要把它写成“强制停止一定成功”。真正恢复依赖原厂 connectAllEnabledProfiles 释放会话后，模块重开 `079a`、重新 bindDevice/report 状态。

## 1. 1.4.4 已验证记录

- 耳机：OPPO Enco X3；系统蓝牙与连接中心正常连接（A2DP/HFP）。
- 产品 ID：`0x8103 [00 10 74 06]` → `0x067410`。
- 蓝牙 Hook 日志：`[BT-ConnectCenter] installed VivoBatteryHelper observer hooks`、`bindDevice requested for <MAC>`、`supported=true`。
- 控制中心多次收到 `[BT-ConnectCenter] support services requested for <MAC> -> noise`。
- 桌面下拉快捷区显示 `OPPO Enco X3`、`L 100% R 100%`；展开显示左右/盒电量（耳机在盒内时曾为 `L/R 100% / 盒 10%`，撤下后盒电量未知，符合回包）与“降噪 / 通透 / 关闭”三态按钮。
- 从磁贴点击三种模式的真实闭环：
  - 降噪：写 `0x0404 01 01 02` → `0x8404 [00]`，收到 `0x0204 [03 01 01 10 00]` → ANC，高亮“降噪”；
  - 通透：写 `0x0404 01 01 04` → `0x8404 [00]`，收到 `0x0204 [03 01 01 00 02]` → TRANSPARENCY，高亮“通透”；
  - 关闭：写 `0x0404 01 01 01` → `0x8404 [00]`，收到 `0x0204 [03 01 01 08 00]` → OFF，高亮“关闭”。
- 固件细节：写入和 `0x010C` 不能放进同一批立即发送；那样会收到失败态 `0x8404 [0E]` 且读回保持旧值。1.4.4 已改为等待 ACK/主动事件后按需回读。
- 覆盖安装后若只重启了蓝牙进程，快捷区可能暂时回到通用“连接中心”卡片；打开一次“连接中心”应用会重新查询并恢复磁贴。新装后建议重启手机，并在蓝牙进程重启后打开一次连接中心。

### 明确未验证

- `VivoTws` 详情页新接口：本机旧签名探测日志为 `VipcHelper.c signature not found`，详情页适配尚未完成。
- 空间音频 `0x0422`、低延迟 `0x0403/05`、查找耳机、自适应/多档降噪。
- 不同型号、其他地区固件、OriginOS 6 或未来版本。不要把连接中心磁贴通过与上述能力可用划等号。

## 2. 记录基线

```powershell
adb devices -l
adb shell getprop ro.build.version.release
adb shell getprop ro.build.version.incremental
adb shell getprop ro.vivo.os.version
adb shell dumpsys package com.android.bluetooth | Select-String 'versionName|versionCode'
adb shell dumpsys package com.vivo.connbase.connectcenter | Select-String 'versionName|versionCode'
adb shell dumpsys package com.android.vivo.tws.vivotws | Select-String 'versionName|versionCode'
adb shell dumpsys package com.android.settings | Select-String 'versionName|versionCode'
```

模块要求 Android 13+、已激活 LSPosed 与可用的 Root 环境。请先确认你拥有设备和 Root 权限。排障日志请自行脱敏 MAC、序列号和账号信息后再附到 issue。

## 3. 构建与 APK 检查

```powershell
$env:JAVA_HOME = '<JDK 17 路径>'
$env:ANDROID_HOME = '<Android SDK 路径>'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --console=plain

# 以下命令需把 build-tools 路径替换为本机 Android SDK 路径
apksigner verify --verbose app\build\outputs\apk\debug\app-debug.apk
aapt dump badging app\build\outputs\apk\debug\app-debug.apk
```

预期：36 项 JVM 测试通过，Lint 0 error，`BUILD SUCCESSFUL`，APK v2 签名 `Verifies`，包名 `dev.ecobridge.vivooppo`。`assets/xposed_init`、`xposedmodule`、`xposedscope` 与 `BridgeProvider` 应存在于 APK。

## 4. 安装、作用域与首次连接

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

- 若 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`：旧包签名不同；在确认没有需要保留的配置后卸载旧版再安装。
- LSPosed 启用模块，并勾选 `com.android.bluetooth`、`com.vivo.connbase.connectcenter`、`com.android.vivo.tws.vivotws`、`com.android.settings`。
- 重启手机并解锁一次，打开配置 App。确认没有崩溃，目标 MAC 可留空按名称匹配 `OPPO Enco X3`（排除 X3i/X3s）或填入自己的精确 MAC。
- 系统蓝牙中连接 Enco X3；等待 RFCOMM 连接和初始查询完成。若快捷区磁贴未出现，打开一次连接中心应用。

## 5. 状态与日志检查

配置面板约每 0.8 秒刷新，期望：

- `桥接：已连接（CONNECTED）`；
- 左右/盒电量与充电位来自真实回报（不在盒内或仅回报部分组件时显示 `--` 是正常的）；
- `降噪：降噪 / 关闭 / 通透 / 未读到`；初始 `未读到` 可能只是主动事件尚未到达；
- 蓝牙连接日志包含 `[BT] Bluetooth hook ready`、`[BT] OPPO RFCOMM connected <MAC>`；
- 绑定日志包含 `[BT-ConnectCenter] installed VivoBatteryHelper observer hooks` 与 `bindDevice requested`；
- 点击后应出现 `control accepted SET_NOISE`、`0x8404 [00]`、对应的 `0x0204 [03 01 01 …]` 事件。

调试构建可尝试读取日志环（部分 ROM 不允许 `run-as`）：

```powershell
adb exec-out run-as dev.ecobridge.vivooppo cat shared_prefs/bridge_runtime.xml
```

LSPosed 模块日志：

```powershell
adb logcat -d -v time | Select-String 'VivoOppoBridge|LSPosed-Bridge'
```

若没有 `OPPO RFCOMM connected`：确认蓝牙 Hook 已加载、耳机已配对并处于可连接状态、蓝牙未关闭。若出现 `currentApplication unavailable`，检查 LSPosed 权限/作用域并在解锁后重启。

## 6. 控制验收

| 操作 | 请求 / 事件 | 成功证据 | 失败时应看到 |
|---|---|---|---|
| 磁贴出现 | `bindDevice` + `reportDeviceStatus` / `propertyChange` | 快捷区与连接中心出现 Enco X3 与电量 | 检查 ConnectCenterObserver 签名；不要只看已有卡片注入 |
| 应用“降噪” | `0x0404 01 01 02` → `0x8404 [00]` 与/或事件 `0x0204 [03 01 01 10 00]`，随后 `0x810C` | 状态归一 ANC；主动事件或回读与目标一致 | 不匹配只显示真实旧状态，不伪造成功 |
| 应用“通透” | 写入 `01 01 04` → 事件掩码 `0x0100` 或回读归一 TRANSPARENCY | 高亮与硬件一致 | 同上 |
| 应用“关闭” | 写入 `01 01 01` → 事件掩码 `0x0008` 或回读归一 OFF | 高亮与硬件一致 | 同上 |
| 连接中心三态按钮 | `ConnectCenterObserver.onServiceDispatch` → `BridgeControl(SET_NOISE)` | 蓝牙日志 `control accepted SET_NOISE value=...` 后回读变化 | 若无日志，可能该 ROM 类签名未适配 |
| “重新查询” | `0x0106`、`0x010C`、`0x0200` | 电量、降噪、通知 ID 回包 | 无回包时保持旧状态 |
| 空间音频手动按钮（实验） | `0x0422 <mode>` | 若固件支持，Rx `0x0510` 回传 | 无回报则保持旧值，不当作支持 |
| 低延迟（实验） | `0x0403 05 <00/01>` + `0x010D` | 状态表 ID `05` 变化 | 是否支持/编码以本型号抓包为准 |
| 蓝牙断开 / 关闭模块 | `stopActive` | 应用状态清理；无残留会话 | 查 `[BT] RFCOMM session failed` |
| `VivoTws` 详情页 | 旧兼容 Hook | **1.4.4 尚未验证通过** | 当前目标机日志有 `VipcHelper.c signature not found` |
| 打开欢律后再点连接中心“连接” | ConnectCenter `event=Connect` → `BridgeControl(RECONNECT)` → RFCOMM 重开 | `manual reconnect succeeded`；电量/降噪恢复，后续模式不被覆盖 | 若 25 秒窗口全失败：查看 `[BT] RFCOMM session failed` 与 `reconnect dispatch` 是否出现；再次点“连接” |

## 7. 失败时如何采集协议证据

1. 开启系统“蓝牙 HCI 信息收集日志”，复现连接与切换。
2. 用 Root shell 拉取 `btsnoop_hci.log`（路径随 ROM 可能变化，常见于 `/data/misc/bluetooth/logs/`）；Wireshark 过滤 RFCOMM/通道 15/UUID `079a`。
3. 保存脱敏样本：初始 `0x0100/0x8100` 或 `0x0200/0x8200`、产品 ID `0x0103/0x8103`、电量 `0x0106/0x8106`、降噪 `0x010C/0x810C`、`0x0204` 主动事件、每次写入的 `0x8404` ACK。注明 ROM 版本、耳机固件、操作时间。
4. 对空间/低延迟样本单独记录；不要恢复无公开依据的 `0x28` 猜测或未证模式。

## 8. 回滚

- LSPosed → 模块 → 关闭 VivoOppoBridge 并取消四个作用域 → 重启手机。
- 或 `adb uninstall dev.ecobridge.vivooppo`。
- 模块不写系统分区、不修改 A2DP/HFP 路由；无需恢复临时 Root 以外的系统镜像。
