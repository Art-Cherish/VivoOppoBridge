# Contributing

Thanks for helping improve VivoOppoBridge. This is a privileged LSPosed module;
changes must be narrowly scoped, testable and safe to roll back.

## Before opening an issue or pull request

1. Read [docs/DEVICE_TEST.md](docs/DEVICE_TEST.md) and identify your Android,
   OriginOS, ConnectCenter and module versions.
2. Remove personal data before posting logs: Bluetooth MAC addresses, device
   serial numbers, account names, screenshots with notifications and any
   location data.
3. Never attach proprietary APKs/DEX dumps pulled from a phone. If a signature
   must be documented, provide the minimum class/method signature and the
   observed protocol bytes.
4. Security issues go through [SECURITY.md](SECURITY.md), not a public issue.

## Building and checks

Use JDK 17 and Android SDK Platform 35.

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --console=plain
```

Windows: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --console=plain`.
Before a pull request, add JVM unit tests for every pure protocol/state-machine
change. Hardware-dependent changes need the exact device/ROM/firmware and
observed bytes in the PR description; state clearly what was not verified.

## Code and commit guidelines

- Keep Android/Framework dependencies out of `protocol/` and
  `OriginConnectCenterPayloads`; these must stay pure JVM testable.
- Never fabricate a hardware ACK or state transition from a write request.
  Publish only a valid response or a observed active event/readback.
- Runtime reflection into system/ConnectCenter classes must be version-gated,
  wrapped in error isolation and logged without crashing the host process.
- Do not broaden always-on spoofing to other brands/models. Match Enco X3 (and
  deliberate future model adapters) explicitly.
- Keep provider IPC allow-list checks; do not move state/control data into
  unauthenticated broadcasts or world-readable preferences.
- Prefer small commits with imperative summaries, e.g. `fix(bt): handle X3
  failed ANC ack`. Do not commit local properties, APKs, proprietary dumps or
  captured personal logs.
- By contributing you agree your contribution is licensed under GPL-3.0-only,
  matching the project.

## Protocol changes

Include before/after byte captures, the test added and the ROM/earbud firmware.
For OPPO Enco X3, keep the per-model mask/sub-index distinction documented in
[docs/PROTOCOL.md](docs/PROTOCOL.md). Unsupported/unknown modes must remain
unknown rather than being guessed.
