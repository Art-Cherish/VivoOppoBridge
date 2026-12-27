# Changelog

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
