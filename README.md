# VivoOppoBridge

把 **OPPO Enco X3** 接入 vivo **OriginOS 连接中心** 的 LSPosed 模块：在系统蓝牙进程维护 OPPO RFCOMM 控制会话，把电量与三态降噪变成 OriginOS 原生磁贴和卡片控件。

> **状态：1.6.1（实验性项目，应用显示名 `OVBridge`）**
> 已在 Android 17 / OriginOS 17.0 / ConnectCenter 1.7.6.0 与 1.7.8.0 的 vivo 真机上验证：快捷区磁贴、左右与充电盒电量、降噪/通透/关闭三态切换及高亮同步、空间音频（`0x0422`）↔ Hi-Res（`0x0403/0x18`）互斥联动与 A2DP 编码切换（`LHDC V5` / `AAC` / `SBC`、采样率与位深）、宿主侧查找播放声音（`vdfs_find_earphone`）、无盒仅双耳居中弹窗；打开欢律抢占 `079a` 后可在连接中心点击“连接”重占会话并恢复卡片。其他 ROM、机型、耳机固件可能使用不同的混淆类名或协议变体，请先阅读[验证边界](#验证边界与已知限制)。
>
> 本项目是非官方第三方软件，与 vivo、OPPO 无任何关联。仅面向你自己拥有且已获得调试/Root 授权的设备；修改系统进程 Hook 有导致系统功能异常的风险，请先准备回滚手段。

## 功能

| 能力 | 状态 | 说明 |
|---|---|---|
| 连接中心设备磁贴 | ✅ 真机验证 | 通过 vivo `VivoBatteryHelper` 绑定设备并上报 `propertyChange`，不只是修改已有卡片的解析结果 |
| 左/右/盒电量与充电状态 | ✅ 真机验证 | 合并 OPPO `0x8106` 与 `0x0204` 增量电量；不存在的部件保持未知 |
| 三态降噪切换 | ✅ 真机验证 | 降噪 / 通透 / 关闭；写入 `0x0404` 后等待 `0x8404 [00]` 与主动状态事件，再按需回读 `0x010C` |
| 连接中心选中态同步 | ✅ 真机验证 | 根据真实设备回报更新，不把点击当成硬件成功 |
| 欢律抢占后的控制权回收 | ✅ 真机验证 | 打开欢律导致 `EOF / ERROR` 后，在连接中心点“连接”；`RECONNECT` 控制会请求停止后台欢律并重开 `079a`，首次失败会在短窗口内重试 |
| 配置面板与诊断日志 | ✅ | 状态查看、目标 MAC/名称匹配、手动刷新和降噪控制、最近协议日志、连接弹窗即时开关 |
| 连接弹窗与本地素材 | ✅ 真机验证 | 半透明底部卡片（可选悬浮窗 + 通知降级）、AGSL 兜底；支持在应用私有目录导入图片/动图、MP4/WebM 视频及 JSON 分段配置 |
| 本地 3D 模型渲染（Filament） | ✅ 真机验证 | 基于 `pzcn/OPods`（GPL-3.0-only）与 Google Filament `1.74.0` 透明渲染用户自备 `.glb` / `.vfxms` 模型，支持自动旋转与拖动环视（仓库与 APK 不内置任何厂商资产） |
| 空间音频 `0x0422` + Hi-Res `0x0403/18` | ✅ 真机验证 | 连接中心与主界面支持关闭/固定/头动；开空间自动关 Hi-Res 并重连确认 AAC，关空间自动开 Hi-Res 并保持默认 `LHDC V5 48k/24bit`（不改采样率）；主界面含独立 Hi-Res 开关与居中红/白确认弹窗 |
| A2DP 编码 / 采样率 / 位深调节 | ✅ 真机验证 | 二级菜单读取协商能力（`LHDC V5` / `AAC` / `SBC`、采样率 `44.1k/48k/96k/192k`、位深 `16/24/32bit`），不支持档位灰显禁用 |
| 查找 / 播放声音（`vdfs_find_earphone`） | ✅ 真机验证 | 连接中心卡片拦截后由蓝牙宿主进程经 A2DP 播放渐强双音信标，支持 `播放声音 ↔ 停止播放` 状态同步 |
| 无盒仅双耳居中弹窗 | ✅ 真机验证 | 充电盒无电量且至少一耳有电量时隐藏充电盒电量与模型，双耳居中展示 |
| 主界面玻璃胶囊 UI | ✅ 真机验证 | 居中简写标题 `Enco X3`、只读 3D 模型展示、毛玻璃长椭圆降噪三态 Q 弹切换器、全局半透明玻璃胶囊按钮、二级设置整合；低延迟按钮暂已屏蔽 |
| 游戏低延迟 `0x0403/05` | 🧪 实验性 | 参考映射与状态表读回；UI 按钮已暂屏蔽 |
| `VivoTws` 详情页接口 | ⚠️ 未完成 | 旧版兼容 Hook 在新款 OriginOS 上签名不匹配，不在当前已验证范围 |

## 工作原理

```text
com.android.bluetooth
  └─ 发现已连接的 OPPO Enco X3（精确 MAC 或名称）
      └─ RFCOMM 0000079a-d102-11e1-9b23-00025b00a5a5
          └─ BridgeSession
              ├─ OPO 流式分帧、电量增量合并、ACK/事件/回读状态机
              └─ BridgeProvider（ContentProvider，UID 白名单）
                  ├─ VivoBatteryHelperBridge
                  │   ├─ DeviceBatteryRecord
                  │   ├─ bindDevice()
                  │   ├─ reportDeviceStatus(true)
                  │   └─ ConnectCenterObserver 支持列表 / 属性 / 点击分发
                  ├─ ControlCenterBridgeHook
                  │   ├─ r3.z：TwsControlParse.t(ControlDeviceInfo)
                  │   └─ q0 / DOConverter：降噪选项、标签与选中态
                  ├─ RECONNECT：连接中心“连接” → 停止后台欢律 → 重开 RFCOMM
                  └─ 配置 App / 日志 / 通知
```

- 模块**不接管 A2DP/HFP 音频**，也不修改系统分区。
- 耳机状态由 `com.android.bluetooth` 中的一个会话独占维护，其他进程只通过带调用方 UID 校验的 `BridgeProvider` 读取状态或提交带类型的控制。
- `BridgeProvider` 会持久化最后一次状态、设置、待执行控制（15 秒 TTL）和 300 行诊断日志；不保存音频或账号信息。
- 详细协议、字节帧与参考依据见 [docs/PROTOCOL.md](docs/PROTOCOL.md)。

## 环境要求

- vivo / iQOO 设备，**Android 13+**；1.4.4 的真机验证环境为 **Android 17 / OriginOS 17.0**。
- 已安装并激活的 **LSPosed**（模块使用经典 Xposed API 82，支持 LSPosed 1.9/2.x 加载器）。
- **Root**（仅用于安装并启用 LSPosed 及重启目标进程；模块本身不写 `/system`）。
- OPPO Enco X3 已在系统蓝牙中配对并连接。
- 源码构建：JDK 17、Android SDK Platform 35、Build Tools 35；仓库自带 Gradle Wrapper 8.14.7；1.5.0 起依赖 Google Filament `1.74.0`（`arm64-v8a`，`android.useAndroidX=true`）。

> 这是需要 Root/LSPosed 的模块，不是普通应用，不能直接安装后独立运行。

## 安装

1. 从 [GitHub Releases](https://github.com/Art-Cherish/VivoOppoBridge/releases) 下载 `app-debug.apk` 或 `app-release.apk`（1.6.1）。两个 APK 均不包含任何厂商官方 3D 模型、视频或渲染图。
2. 安装：`adb install -r app-debug.apk`。若旧版签名不同，先备份必要配置再卸载旧版。
3. 打开 LSPosed，启用 **VivoOppoBridge**，勾选以下四个作用域：
   - `com.android.bluetooth`
   - `com.vivo.connbase.connectcenter`
   - `com.android.vivo.tws.vivotws`
   - `com.android.settings`
4. 重启手机并解锁一次。
5. 打开 **`OVBridge`**（包名 `dev.ecobridge.vivooppo`）：
   - MAC 可留空，按名称匹配 `OPPO Enco X3`（明确排除 X3i/X3s）；
   - 也可以填入精确蓝牙 MAC 强制匹配；
   - 确认应用显示 `桥接：已连接（CONNECTED）`。
6. 若磁贴未立即出现，打开一次系统 **连接中心** 应用，再回到桌面下拉控制中心；绑定设备查询会触发原生磁贴与三态控件创建。
7. 若曾覆盖安装并只重启了蓝牙进程，请重新打开一次连接中心。系统蓝牙掉电/重启后，原厂 `ConnectCenter` 需要重新收到设备绑定和首次属性上报。
8. 打开欢律把控制会话顶掉后，连接中心会显示“未连接”。点卡片下方 **连接** 即可发起 `RECONNECT`：模块请求系统停止后台欢律，蓝牙进程关闭旧会话并在短暂重试窗口内重新占用 `079a`，随后重新绑定并恢复电量/降噪。应用页也提供“重新连接并抢回耳机控制”按钮。

## 构建

```powershell
$env:JAVA_HOME = '<JDK 17 路径>'
$env:ANDROID_HOME = '<Android SDK 路径>'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --console=plain
```

Linux/macOS：

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --console=plain
```

产物：`app/build/outputs/apk/debug/app-debug.apk`。默认产物使用 Android Debug 证书签名，仅适合个人安装/调试，**不要把它当作生产发布签名**。`local.properties`、`app/build/`、`.gradle/`、`.kotlin/` 和签名文件均已被 `.gitignore` 排除。

## 验证

- **JVM 单元测试**：13 个测试类、73 项测试，覆盖 OPPO/vivo 帧编解码、拆包与坏包恢复、电量增量合并、降噪 ACK/事件/回读、Hi-Res `0x0403/0x18` 与 `0x810D` 回读、真实 Enco X3 抓包样本、A2DP 编码/采样率/位深掩码与 JSON 契约、JSON 设置、ConnectCenter 上报契约（含 `spatial` 选项顺序与 `FIND_EARPHONE`）、`Connect/RECONNECT` 分发、连接弹窗策略（含仅双耳居中）、视频分段 JSON 配置、`.glb`/`.vfxms` 容器校验、A2DP/HFP 断开状态匹配、UI 格式化/日志精简、媒体分类、预设隔离与视频裁剪矩阵。
- **Android Lint**：0 error。
- **APK**：1.6.1 (161)，应用名 `OVBridge`，minSdk 33，targetSdk 34，仅打包 `arm64-v8a`（含 Filament `1.74.0` 原生库），提供 `app-debug.apk` 与 `app-release.apk`（使用 Android Debug 证书签名，APK Signature Scheme v2 校验通过；不内置任何官方模型/视频/图片）。
- **真机 1.6.1 验证**：已验证 `OVBridge` 居中 `Enco X3` 标题、毛玻璃长椭圆降噪 Q 弹切换器、全局半透明玻璃胶囊按钮、独立 Hi-Res 开关与居中红/白确认弹窗、二级编码/采样率/位深调节菜单、空间音频 ↔ Hi-Res 互斥与重连闭环（开空间关 Hi-Res 并确认 `AAC 44.1k/16bit`；关空间开 Hi-Res 并保持默认 `LHDC V5 48k/24bit`）、ConnectCenter 空间音频 + 查找耳机与无盒仅双耳居中弹窗。
- **真机 1.6.0 UI 重构**：单标题卡片化主界面、浅色状态栏对比度、简洁单行关键事件日志、自适应矢量图标、三套隔离预设（`1 模型` / `2 图片` / `3 视频`）与 `autoCrop` 视频居中缩放均已在 vivo Android 17 / OriginOS 17.0 真机验证通过。
- **真机 1.5.1 断链状态同步**：已验证进程重启残留清理、关闭蓝牙后连接中心清空、重开蓝牙恢复、蓝牙保持开启时入仓 RFCOMM/ACL 断开即时上报离线（含 `hadRecord=false` 场景），以及手动关盖切换其他蓝牙设备。
- **真机**：Android 17 / OriginOS 17.0 / ConnectCenter 1.7.6.0；蓝牙 `bindDevice` 成功，快捷区磁贴显示 `OPPO Enco X3` 与左右耳电量，展开显示三态降噪，三个模式写入均收到 `0x8404 [00]` 和对应的主动事件，界面高亮随真实回读更新。
- **真机 1.5.0 弹窗与 3D**：连接弹窗开关实时落盘并取消待触发弹窗；视频/JSON 配置入口与本地 `.glb`/`.vfxms` Filament GPU 透明渲染、自动旋转及触摸拖转均在真机验证通过。
- **真机 1.4.5 抢占恢复**：先正常连接，再打开欢律 `17.6.5`；模块日志出现 `bt socket closed, read return: -1` 与 `reportDeviceStatus(false)`，卡片变“未连接”。切回连接中心点“连接”后：`reconnect dispatch accepted=true → manual reconnect requested → manual reconnect succeeded`；卡片恢复 L/R 100% 与三态按钮，随后切换降噪/通透仍持续生效。首次连接因旧会话尚未完全释放失败时，会在 800 ms 后自动重试成功。

完整回归步骤、预期日志和失败排查见 [docs/DEVICE_TEST.md](docs/DEVICE_TEST.md)。

## 验证边界与已知限制

- **系统版本敏感**：连接中心/蓝牙/设置都属于私有接口。目标机 OriginOS 17.0 / ConnectCenter 1.7.6.0 上验证了 `r3.z` 与 `q0` 签名，其他版本如果类名变化，Hook 会记录签名未命中而不会崩溃宿主；需要在 `ControlCenterBridgeHook.kt` 中补充版本适配。
- **欢律协同**：重连时模块只对正在抢占控制的后台欢律做一次系统 `killBackgroundProcesses` 请求（普通 `KILL_BACKGROUND_PROCESSES` 权限），随后依赖原生 `connectAllEnabledProfiles` 与 RFCOMM 重试。实测进程号可能仍存在，但控制会话已释放，后续状态不再被覆盖；若厂商让欢律保持前台服务或更新后重新抢占，仍以连接中心点“连接”重试为准。
- **`VivoTws` 详情页未完成本次验证**：日志显示旧 `VipcHelper.c` 签名找不到，不能把连接中心已通过理解为详情页接口全部通过。
- **实验性能力**：`0x0422` 空间音频、`0x0403/feature 0x05` 低延迟目前只有参考映射，缺少 Enco X3 当前固件的独立字节级确认；不作为已验证卖点。
- 不支持查找耳机、EQ、自适应/多档降噪或厂商固件升级接口；不读取 BTSnoop 或 HCI 原始音频。
- OPPO 名称/PID 可能被不同固件或区域版本修改；若状态异常，请按验证文档导出日志和协议样本后再扩展白名单，不要根据猜测写入字节。
- 与 OriginPods/HyperEars 的关系和许可证见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

## 项目结构

```text
app/
  src/main/java/dev/ecobridge/vivooppo/
    config/     目标匹配与协议常量
    protocol/   GaiaOppoCodec、StreamDecoders、BridgeSession
    ipc/        BridgeModels、BridgeProvider、BridgeClient、OriginConnectCenterPayloads
    hook/       BluetoothBridgeHook、VivoBatteryHelperBridge、ControlCenterBridgeHook 等
    ui/         MainActivity 配置界面、连接弹窗、本地素材/视频配置与 Filament 3D 渲染
  src/test/     53 项 JVM 单元测试
docs/
  PROTOCOL.md   协议矩阵与参考依据
  DEVICE_TEST.md 真机验证与回归清单
```

## 许可证与致谢

本项目采用 **GNU General Public License v3.0 only (GPL-3.0-only)**。详见 [LICENSE](LICENSE) 和 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

特别感谢下列开源研究（仅列代码/协议参考，不代表其作者为本项目背书）：

- [silverpoetry/HyperEars](https://github.com/silverpoetry/HyperEars)：OPPO Enco 协议边界、vivo 协议记录、模块分层架构；
- [Syuuieo/OriginPods](https://github.com/Syuuieo/OriginPods)：OriginOS 6/7 的 ConnectCenter/TWS 接口与 Hook 思路（GPL-3.0）；
- [lingyired/status-trio](https://github.com/lingyired/status-trio) 的 2026-11-11 OPPO Enco X3 聆听模式实测记录：产品 ID、写入掩码与子索引归一；
- [pzcn/OPods](https://github.com/pzcn/OPods)（GPL-3.0-only）：本地 `.glb` / `.vfxms` 3D 模型容器校验、Filament 透明渲染与手势交互组件参考/移植；
- [Google Filament](https://github.com/google/filament) `1.74.0`（Apache-2.0）；
- Xposed API 82（Apache-2.0）及 LSPosed 社区。

贡献前请阅读 [CONTRIBUTING.md](CONTRIBUTING.md)；安全与隐私问题请按 [SECURITY.md](SECURITY.md) 处理。提交日志、btsnoop 或截图前请移除蓝牙 MAC、设备序列号、账号和位置等隐私。
