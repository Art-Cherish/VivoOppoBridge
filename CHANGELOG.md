# Changelog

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
