# Security policy

VivoOppoBridge is a privileged LSPosed module that runs code in system packages
and communicates with a Bluetooth headset. Treat security reports seriously.

## Reporting

Use the repository's **Security → Report a vulnerability** GitHub Security
Advisory flow and avoid opening a public issue for an exploitable problem.
Include the affected module version, ROM/ConnectCenter versions and a minimal
reproduction. Do not send passwords, account tokens, private keys or real
device identifiers.

## Scope and hardening baseline

- `BridgeProvider` is exported with an explicit callers-UID check for module,
  root/system, Bluetooth, Settings, `com.vivo.connbase*` and
  `com.android.vivo.tws*` packages. Reports that bypass this check are in scope.
- The module is intended for devices the user owns or is authorized to debug.
  Root bypasses or system-integrity evasion are out of scope.
- `android.permission.KILL_BACKGROUND_PROCESSES` is a normal permission used
  only after an explicit ConnectCenter/app reconnect action, as a best-effort
  request to stop the competing background `com.heytap.headset` process. It is
  not used for normal battery or noise-control operations.
- Never commit secrets, debug keystores, `local.properties`, real MACs,
  proprietary APKs, device dumps or raw personal screenshots. `.gitignore`
  excludes the common local artifacts; review `git status` before committing.
- Release APKs should be signed by the project maintainer with a dedicated
  release key. Debug builds are test artifacts only.

## Operational risk

System-version-specific reflection can break after an OriginOS/ConnectCenter
update. Keep a recovery path (disable the module in LSPosed, reboot or
uninstall) and avoid relying on this module during emergency calling.
