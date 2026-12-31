# OVBridge (VivoOppoBridge)

把 **OPPO Enco X3** 接入 vivo **OriginOS 连接中心** 与独立伴侣界面的 LSPosed 模块：在系统蓝牙进程维护 OPPO RFCOMM 控制会话，并原生接入连接中心磁贴、三态降噪、空间音频、Hi-Res 互斥联动、A2DP 编码/采样率/位深调节、查找播放声音以及连接弹窗。

> **当前版本：1.6.1（应用名 `OVBridge`）**
> 已在 Android 17 / OriginOS 17.0 / ConnectCenter `1.7.6.0` 与 `1.7.8.0` 真机完成验证。其他 ROM、机型或耳机固件可能存在混淆类名或协议差异，请先阅读[验证边界与已知限制](#验证边界与已知限制)。
>
> 本项目是非官方第三方软件，与 vivo、OPPO 无任何关联。仅面向你自己拥有且已授权调试/Root 的设备；仓库与公开 APK **不包含任何厂商 3D 模型、视频或渲染图**。

## 功能总览

| 能力 | 状态 | 说明 |
|---|---|---|
| 连接中心设备磁贴与状态同步 | ✅ 真机验证 | 经 vivo `VivoBatteryHelper` 绑定设备并上报 `propertyChange`，支持断链/入仓/关蓝牙即时离线清理 |
| 左 / 右 / 充电盒电量与充电位 | ✅ 真机验证 | 合并 OPPO `0x8106` 与 `0x0204` 增量电量；未上报部件保持未知（`—`） |
| 三态降噪切换（连接中心 + App） | ✅ 真机验证 | 降噪 / 关闭 / 通透；写 `0x0404` 后等待 `0x8404 [00]` 与主动事件/按需回读 `0x010C`，高亮随真实回报更新 |
| 空间音频 `0x0422` + Hi-Res `0x0403 [0x18]` | ✅ 真机验证 | 支持关闭 / 固定 / 头动（连接中心选项顺序 `关闭 \| 开启`）。开空间音频自动关 Hi-Res 并重连确认 `AAC 44.1k/16bit`（蓝牙重启自动补发空间指令）；关空间音频自动开 Hi-Res（含 `0x8403 [02]` 忙态重试）并等待上线检查状态，默认保持 `LHDC V5 48k/24bit` 不自动改采样率 |
| Hi-Res 独立手动开关 | ✅ 真机验证 | 主界面独立一行（左 `Hi-Res`，右半透明玻璃按钮），点击弹出居中毛玻璃确认框（白色椭圆取消 + 红色椭圆确认） |
| A2DP 编码 / 采样率 / 位深调节 | ✅ 真机验证 | 二级菜单实时读取蓝牙协商能力（`LHDC V5` / `AAC` / `SBC`、采样率 `44.1k / 48k / 96k / 192k`、位深 `16 / 24 / 32 bit`），不支持的档位灰显禁用，并支持手动 `重连 A2DP` |
| 查找 / 播放声音（`vdfs_find_earphone`） | ✅ 真机验证 | 连接中心卡片拦截 `InvokeToPackage` 后由蓝牙宿主进程经 A2DP 播放 2.4/3.0 kHz 渐强双音信标（25%→85%，60 s 自动停止，支持 `播放声音 ↔ 停止播放` 状态同步） |
| 欢律抢占后的控制权回收 | ✅ 真机验证 | 打开欢律抢占 `079a` 后，在连接中心点“连接”或 App 点“重连抢控”，请求停止后台欢律并在重试窗口内重开 RFCOMM 恢复控制 |
| 连接弹窗与本地素材预设 | ✅ 真机验证 | 半透明底部卡片（悬浮窗 + 通知降级）、AGSL 兜底；支持在私有目录隔离管理三套预设（`1 模型` / `2 图片` / `3 视频`）、JSON 分段配置与即时开关 |
| 无盒仅双耳居中弹窗 | ✅ 真机验证 | 充电盒无电量且至少一耳有电量时，自动隐藏充电盒电量与模型并将双耳居中展示（静态图附轻微浮动动画） |
| 本地 3D 模型渲染（Filament） | ✅ 真机验证 | 基于 `pzcn/OPods`（GPL-3.0-only）与 Google Filament `1.74.0` 透明渲染用户自备 `.glb` / `.vfxms` 模型，支持自动旋转与拖动环视 |
| 玻璃材质主界面与二级菜单整合 | ✅ 真机验证 | 居中简写标题 `Enco X3`、只读 3D 模型展示、毛玻璃长椭圆降噪三态 Q 弹弹簧切换器、全局半透明玻璃椭圆胶囊按钮、素材/设置整合进二级弹窗、日志默认折叠并精简为单行关键事件 |
| 游戏低延迟 `0x0403 [0x05]` | 🧪 实验性 | 协议映射与状态表读回已保留；UI 按钮暂已屏蔽 |
| `VivoTws` 详情页接口 | ⚠️ 未完成 | 旧版 `VipcHelper.c` Hook 在新款 OriginOS 上签名不匹配，待后续适配 |
| EQ / 自适应与多档降噪 / 固件升级 | ❌ 未实现 | 暂无公开可靠协议依据 |

## 工作原理

```text
com.android.bluetooth
  ├─ 发现已连接的 OPPO Enco X3（精确 MAC 或名称，排除 X3i/X3s）
  ├─ RFCOMM 0000079a-d102-11e1-9b23-00025b00a5a5
  │   └─ BridgeSession
  │       ├─ OPO 流式分帧、电量增量合并、降噪/空间音频/Hi-Res 状态机
  │       └─ BluetoothA2dpController（A2DP 编码/采样率/位深读写与重连协商）
  ├─ FindEarphoneRinger（宿主侧 A2DP 渐强双音查找信标）
  └─ BridgeProvider（ContentProvider，调用方 UID 白名单）
      ├─ VivoBatteryHelperBridge（bindDevice / reportDeviceStatus / 支持服务与回调）
      ├─ ControlCenterBridgeHook
      │   ├─ ConnectCenter 1.7.6.0: r3.z.t / q0 / control.t.h
      │   └─ ConnectCenter 1.7.8.0: r3.y.t / s0 / control.u.h（含查找状态同步）
      ├─ ConnectionPopupController（悬浮窗 / 通知降级 / 仅双耳居中）
      └─ OVBridge 伴侣 App（GlassNoiseSegmentView / AudioCodecSheet / MainDialogs / Filament 3D）
```

- 正常播放音频、通话均保持系统原生 A2DP / HFP 路由，模块不修改系统分区。
- 耳机控制会话由 `com.android.bluetooth` 独占维护，其他进程只通过带 UID 校验的 `BridgeProvider` 读取状态或提交强类型控制指令。
- 详细字节帧、闭环时序、Hi-Res 互斥与混淆版本对照见 [docs/PROTOCOL.md](docs/PROTOCOL.md)。

## 环境要求

- vivo / iQOO 设备，**Android 13+**（当前真机验证环境：**Android 17 / OriginOS 17.0 / ConnectCenter `1.7.6.0` & `1.7.8.0`**）。
- 已激活的 **LSPosed**（Xposed API 82，兼容 LSPosed 1.9/2.x 加载器）与 **Root**（仅用于安装模块与重启目标进程）。
- 已配对连接的 OPPO Enco X3。
- 源码构建：JDK 17、Android SDK Platform 35、Build Tools 35、Gradle Wrapper 8.14.7、Google Filament `1.74.0`（`arm64-v8a`）。

## 安装与使用

1. 从 [GitHub Releases](https://github.com/Art-Cherish/VivoOppoBridge/releases) 下载 `app-debug.apk` 或 `app-release.apk`（均不含任何厂商官方模型、视频或渲染图）。
2. 执行 `adb install -r app-debug.apk`（或直接安装 APK）。
3. 在 LSPosed 中启用模块并勾选四个作用域：
   - `com.android.bluetooth`
   - `com.vivo.connbase.connectcenter`
   - `com.android.vivo.tws.vivotws`
   - `com.android.settings`
4. 重启手机并解锁一次，然后打开 **`OVBridge`**（包名 `dev.ecobridge.vivooppo`）：
   - MAC 可留空自动匹配 `OPPO Enco X3`（排除 X3i/X3s），也可填入精确 MAC；
   - 点击 **音频编码与采样率** 可在二级菜单调节编解码器 / 采样率 / 位深；
   - 点击 **弹窗视觉与素材** 可切换 `1 模型 / 2 图片 / 3 视频` 方案或导入本地自备素材与权限设置。
5. 若磁贴未出现，打开一次系统 **连接中心** 再返回下拉控制中心即可触发绑定。
6. 打开欢律抢占控制通道后，在连接中心卡片点 **连接** 或在 App 点 **重连抢控** 即可回收会话。

## 构建

```powershell
$env:JAVA_HOME = '<JDK 17 路径>'
$env:ANDROID_HOME = '<Android SDK 路径>'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease --console=plain
```

产物位于 `app/build/outputs/apk/debug/app-debug.apk` 与 `app/build/outputs/apk/release/app-release.apk`（当前均使用 Android Debug 证书签名，仅适合个人安装/调试）。`local.properties`、`app/build/`、`.gradle/`、`.kotlin/` 与签名文件均已被 `.gitignore` 排除。

## 验证

- **JVM 单元测试**：**13 个测试类、73 项测试通过**（OPPO/vivo 帧编解码、拆包/坏包恢复、电量增量合并、降噪 ACK/事件/回读、Hi-Res `0x0403/0x18` 与 `0x810D` 回读、A2DP 编码/采样率/位深掩码与 JSON 契约、ConnectCenter 上报与 `FIND_EARPHONE` / 空间音频选项顺序、`RECONNECT` 分发、连接弹窗与仅双耳居中策略、视频分段配置、`.glb`/`.vfxms` 容器校验、A2DP/HFP 断开匹配、UI 格式化与日志精简、媒体分类、预设隔离与视频裁剪矩阵）。
- **Android Lint**：0 error。
- **真机验证（1.6.1，Android 17 / OriginOS 17.0 / ConnectCenter `1.7.8.0`）**：
  - `OVBridge` 居中 `Enco X3` 标题、3D 模型展示、毛玻璃长椭圆降噪 Q 弹切换器、全局半透明玻璃胶囊按钮、独立 Hi-Res 开关及居中红/白确认弹窗；
  - 空间音频 ↔ Hi-Res 互斥闭环：开启空间音频实测 `0x8403 [00]` → `0x810D [18=00]` → `0x0510 [02]` + `0x8422 [00]` → 重连补发并确认 `AAC · 44.1k · 16bit`；关闭空间音频实测 `0x0510 [00]` → `0x8403 [00]` → `0x810D [18=01]` → 上线保持默认 `LHDC V5 · 48k · 24bit`（不自动改采样率）；
  - 二级编码菜单正确读取 `LHDC V5`（`44.1k/48k/96k/192k`，`16/24 bit`）、`AAC`（`44.1k`，`16 bit`）与 `SBC`，不支持档位灰显禁用；
  - ConnectCenter 空间音频（`关闭 | 开启`）、查找耳机（`播放声音 ↔ 停止播放` 与 A2DP 信标）、无盒仅双耳居中弹窗、断链/关蓝牙离线同步与欢律抢占回收均已实测通过。

完整回归步骤见 [docs/DEVICE_TEST.md](docs/DEVICE_TEST.md)。

## 验证边界与已知限制

- **系统版本敏感**：已适配 ConnectCenter `1.7.6.0`（`r3.z.t` / `q0` / `control.t.h`）与 `1.7.8.0`（`r3.y.t` / `s0` / `control.u.h`）。其他版本如类名变更，Hook 会记录签名未命中而不会崩溃宿主，需在 `ControlCenterBridgeHook.kt` 补充适配。
- **查找耳机实现方式**：因暂无公开验证的 Enco X3 私有查找 RFCOMM opcode，当前通过蓝牙宿主进程经 A2DP 播放渐强双音信标实现。
- **欢律协同**：重连时仅对抢占控制的后台欢律发起一次 `killBackgroundProcesses` 请求并重试 RFCOMM；若欢律保持前台服务，仍需在连接中心手动点 **连接** 回收。
- **`VivoTws` 详情页**：旧版 `VipcHelper.c` 签名在新款 OriginOS 上不匹配，暂未完成适配。
- **低延迟与未证特性**：`0x0403 [0x05]` 仅保留底层协议与测试，UI 已暂屏蔽；不支持 EQ、自适应/多档降噪与固件升级。
- 与 OriginPods / HyperEars / OPods 的关系和许可证见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

## 项目结构

```text
app/
  src/main/java/dev/ecobridge/vivooppo/
    config/     目标匹配与协议常量
    protocol/   GaiaOppoCodec、StreamDecoders、BridgeSession
    ipc/        A2dpCodecModels、BridgeModels、BridgeProvider、BridgeClient、OriginConnectCenterPayloads
    hook/       BluetoothBridgeHook、BluetoothA2dpController、FindEarphoneRinger、
                VivoBatteryHelperBridge、ControlCenterBridgeHook 等
    ui/
      main/     MainSections、MainViewController、MainUiState、MainDialogs、
                GlassNoiseSegmentView、AudioCodecSheet
      media/    MediaFileClassifier、PopupPresetStore、SegmentedVideoPlayer、VideoTransformMath
      popup/    PopupHeroBinder、HorizontalBatteryView
      format/   UiFormatters（精简日志与格式化）
      render/   AgslTurntableShaders、FilamentTextureRenderer
      theme/    UiTokens、UiViewFactory（全局半透明玻璃胶囊样式）
      MainActivity、ConnectionPopupActivity、PopupHeroMediaStore 等
  src/test/     13 个测试类、73 项 JVM 单元测试
docs/
  PROTOCOL.md     协议矩阵、实测抓包与参考依据
  DEVICE_TEST.md  真机验证与回归清单
```

## 许可证与致谢

本项目采用 **GNU General Public License v3.0 only (GPL-3.0-only)**，详见 [LICENSE](LICENSE) 与 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

特别感谢下列开源研究（仅列代码/协议参考，不代表其作者为本项目背书）：

- [silverpoetry/HyperEars](https://github.com/silverpoetry/HyperEars)（GPL-3.0-only）：OPPO Enco 协议边界与分层架构；
- [Syuuieo/OriginPods](https://github.com/Syuuieo/OriginPods)（GPL-3.0）：OriginOS ConnectCenter/TWS 接口与 Hook 思路；
- [lingyired/status-trio](https://github.com/lingyired/status-trio)：Enco X3 产品 ID、降噪掩码写入与子索引归一实测记录；
- [pzcn/OPods](https://github.com/pzcn/OPods)（GPL-3.0-only）：本地 `.glb` / `.vfxms` 3D 容器校验、Filament 透明渲染与交互组件参考；
- [Google Filament](https://github.com/google/filament) `1.74.0`（Apache-2.0）、Xposed API 82（Apache-2.0）及 LSPosed 社区。

贡献前请阅读 [CONTRIBUTING.md](CONTRIBUTING.md)；安全与隐私问题请按 [SECURITY.md](SECURITY.md) 处理。提交日志、抓包或截图前请先移除蓝牙 MAC、设备序列号、账号和位置等隐私信息。
