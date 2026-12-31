# Changelog

## 1.6.0 — 2026-12-31

### Changed

- **Modular UI architecture refactor** (behavior preserved, zero new frameworks
  or dependency upgrades):
  - `ui/theme/`: centralized `UiTokens` (light/dark palettes, spacing, radii,
    typography, motion) and `UiViewFactory` (unified cards, `RippleDrawable`
    buttons, press-scale animation).
  - `ui/format/`: pure Kotlin `UiFormatters` (`UiLogEntry`, unified `"—"`
    unknown battery placeholder, MAC validation, mode labels, and compact log
    projection).
  - `ui/media/`: extracted `MediaFileClassifier`, `PopupPresetStore` (isolated
    `popup_presets/{model,images,video}/` folders with `active_preset.txt`),
    `VideoTransformMath`, and `SegmentedVideoPlayer`.
  - `ui/render/`: extracted `AgslTurntableShaders` and
    `FilamentTextureRenderer`.
  - `ui/popup/`: extracted `HorizontalBatteryView` and `PopupHeroBinder`.
  - `ui/main/`: extracted `MainUiState` (`MainPickerRequest` + diffable page
    snapshot), `MainViewController`, and `MainSections`.
- **Redesigned dashboard & UX polish**:
  - Card-based `MainActivity` with status badge, 3-column battery tiles,
    uniform `RippleDrawable` buttons, inset monospace MAC input, and compact
    single-line key-event log console (raw logs remain untouched in storage).
  - Added isolated 3-preset switcher (`1 模型` / `2 图片` / `3 视频`).
  - Removed duplicate system ActionBar title via `Theme.VivoOppoBridge.Main`.
  - Added original adaptive vector launcher icon (`ic_launcher`,
    `ic_launcher_round`, with Android 13+ `monochrome` layer).

### Fixed

- Light-mode status/navigation bar contrast (`APPEARANCE_LIGHT_STATUS_BARS`).
- `SlotMediaView` `autoCrop` center-pivot transform math (`VideoTransformMath`)
  and `LoopTo` post-seek position lag guard.
- `FilamentTextureRenderer` `SurfaceTexture` release ownership guard.
- `ConnectionPopupActivity` animation cancel before dismiss.
- Background-thread SAF imports, cached preset availability checks, state-diffed
  polling renders, and safe `onResume` settings refresh.

### Notes

- Neither the source repository nor the built APKs bundle any proprietary 3D
  models, videos, or rendered images. Users supply their own local files into
  app-private storage only.

### Verified

- 68 JVM unit tests (12 classes), 0 failures; Android Lint 0 errors (29
  warnings).
- Verified on vivo Android 17 / OriginOS 17.0 across all 3 local visual presets,
  single-title dashboard, compact log view, and adaptive icon in App Info.

## 1.5.1 — 2026-12-31

### Fixed

- **ConnectCenter disconnect state propagation**: fixed stale `OPPO Enco X3`
  pill / card remaining visible after the earbuds disconnected (e.g. putting
  them back into the case, turning Bluetooth off, or switching to another
  Bluetooth audio device).
  - `VivoBatteryHelperBridge.disconnect()` no longer silently returns when
    `mDeviceBatteryRecordMap` no longer contains the device record: it falls
    back to `adapter.getRemoteDevice(...)`, resets battery fields and `mIsBind`,
    ensures `mDeviceLastServiceId` defaults to `"connect_center_headset_using"`,
    and invokes `reportDeviceStatus(device, false)` before cleaning up maps.
  - Hooked `ConnectCenterObserver.onGetDeviceConnection` to force offline
    reporting for disconnected target devices (or confirmed bridge MACs with a
    stale record) so ConnectCenter stops re-reporting stale active connections.
  - Added `AudioProfileTracker` and updated `BluetoothBridgeHook` to handle
    A2DP/HFP `STATE_DISCONNECTED`, `STATE_TURNING_OFF` / `STATE_OFF`, and
    `ACL_DISCONNECTED`, scan connected profiles via `HeadsetService` /
    `A2dpService` with `BluetoothDevice.isConnected()` fallback, run an 800 ms
    disconnect verification check and 15 s watchdog reconcile, and guard session
    publishes with `publishIfActive`.
  - Cleared `ControlCenterBridgeHook` state cache on disconnect, switched
    `VivoTwsBridgeHook` `isConnected` checks to require an active bridge state,
    and cancelled pending connection popups in `BridgeProvider` when
    disconnected.

### Verified

- 56 JVM unit tests (8 classes), 0 failures; Android Lint 0 errors.
- Verified on vivo Android 17 / OriginOS 17.0: stale-state cleanup after
  process restart, Bluetooth off/on UI clearing and recovery, in-case RFCOMM/ACL
  disconnect while Bluetooth stays on (`reportDeviceStatus(false)` emitted
  within 10 ms even when `hadRecord=false`), and manual lid-close / switch to
  another Bluetooth device.

## 1.5.0 — 2026-12-27

### Added

- **Connection popup dialog**: translucent bottom-sheet `ConnectionPopupActivity`
  (`singleInstance`, optional `SYSTEM_ALERT_WINDOW` with `POST_NOTIFICATIONS`
  fallback), `ConnectionPopupController`, `ConnectionPopupPolicy`, and built-in
  `AgslTurntableView` fallback.
- **Instant-save popup toggle**: prominent top switch in `MainActivity` saves
  `connectionPopupEnabled` immediately via `BridgeProvider` and cancels any
  pending delayed popup when disabled.
- **App-private hero media import** (`PopupHeroMediaStore` + `SlotMediaView`):
  independent `FULL`, `EARBUDS`, and `CASE` slots stored strictly under
  `filesDir` (PNG / WebP / GIF up to 12 MB; MP4 / WebM / 3D models up to 24 MB).
  No proprietary product assets are bundled in the repository or APK.
- **Segmented video & JSON config** (`PopupVideoConfig`): imports flat or
  HeyMelody-compatible JSON configs (up to 256 KB) supporting `startTime`,
  `loopTime`, `endTime`, `autoCrop`, background color override, silent no-focus
  audio, and lifecycle pause/resume recovery.
- **Google Filament `1.74.0` 3D renderer** (`PopupModelDocument`,
  `PopupFilamentModel`, `PopupModelTextureView`), adapted from `pzcn/OPods`
  (`GPL-3.0-only`), validating and transparently rendering self-contained local
  `.glb` / `.vfxms` 3D models with auto-spin and touch-orbit.
- Enabled `android.useAndroidX=true` and `abiFilters += "arm64-v8a"` for Filament
  `1.74.0`. Updated `THIRD_PARTY_NOTICES.md`.

### Verified

- Verified on vivo Android 17 / OriginOS 17.0: popup toggle persistence,
  preview sheet, config slot picker dialog, and real-device Filament GPU
  rendering (transparent overlay, auto-spin, drag-orbit, zero Filament/gltfio
  or crash errors).
- 53 JVM unit tests, 0 failures; Android Lint 0 errors; debug APK built cleanly
  with `arm64-v8a` Filament native libraries.

## 1.4.5 — 2026-12-27

### Added

- Reclaim control after HeyMelody steals the OPPO RFCOMM channel: hook the
  ConnectCenter `event="Connect"` dispatch and enqueue a `RECONNECT` control.
- `BluetoothBridgeHook` now performs a manual reclaim window (25 s) with
  800 ms retries, restarts the RFCOMM session even though A2DP/HFP stayed
  connected, and re-binds/reports the device after recovery.
- Provider requests a best-effort stop of the background HeyMelody process
  (`android.permission.KILL_BACKGROUND_PROCESSES`, normal permission) only
  when the user explicitly reconnects. No extra LSPosed scope required.
- Config app adds a manual **重新连接并抢回耳机控制** button.

### Verified

- On the vivo Android 17 / OriginOS 17.0 validation device, opening HeyMelody
  17.6.5 produced `bt socket closed` and `reportDeviceStatus(false)`.
- Tapping **连接** in ConnectCenter produced `reconnect dispatch accepted`,
  `manual reconnect requested`, one failed attempt, then
  `manual reconnect succeeded` on the 800 ms retry; battery, three controls,
  quick tile and subsequent mode changes remained restored.
- 36 JVM unit tests, 0 failures; Android Lint 0 errors.

## 1.4.4 — 2026-12-27

### Fixed

- **ConnectCenter tile creation**: added `VivoBatteryHelperBridge` to populate a
  `DeviceBatteryRecord`, call `ConnbaseConnector.bindDevice`, report battery
  through `reportDeviceStatus` and expose `ConnectCenterObserver` support,
  property and dispatch callbacks. Merely injecting `ControlDeviceInfo` did
  not create a tile.
- **OriginOS 17 compatibility**: recognize ConnectCenter 1.7.6.0 signatures
  `r3.z` (TwsControlParse) and `q0` (option manager/holder) while retaining
  older fallbacks.
- **Enco X3 protocol**: accept real `00 count` prefixes for `0x8106`/`0x810D`;
  query product ID `0x0103` (`0x067410` on X3); wait for `0x8404 [00]` and/or
  an active `0x0204` event before readback instead of sending readback in the
  write batch (which returned `0x8404 [0E]`).
- **Live mode highlight**: send the Bluetooth `reportBusinessInfo` payload with
  only `propertyChange` and rewrite SoundItem checked state from observed
  state so the control center selection matches the earbud.

### Verified

- 34 JVM unit tests, 0 failures; Android Lint 0 errors.
- vivo Android 17 / OriginOS 17.0 / ConnectCenter 1.7.6.0, OPPO Enco X3:
  quick-tile + expanded tile displayed; ANC, transparency and off each
  produced `0x8404 [00]` plus the expected active event and matching highlight.

### Known limitations

- `VivoTws` detail-page hook signatures on this newer system are not adapted.
- Spatial audio `0x0422`, low-latency `0x0403/05` and find-buds remain
  experimental/unimplemented.
