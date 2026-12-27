# Third-party notices

VivoOppoBridge is licensed under **GPL-3.0-only** (see [LICENSE](LICENSE)).
This file records upstream research and bundled components. Links do not imply
endorsement by the upstream authors.

## Protocol and system-integration research

- **[silverpoetry/HyperEars](https://github.com/silverpoetry/HyperEars)** —
  GPL-3.0-only. Its OPPO Enco protocol notes, vivo protocol captures, adapter
  architecture and conservative capability boundary informed the protocol and
  data-model design. The module is an independent Android/Kotlin implementation,
  not a copy of the HyperEars application.
- **[Syuuieo/OriginPods](https://github.com/Syuuieo/OriginPods)** — GPL-3.0.
  Its OriginOS 6/7 ConnectCenter/TWS interface research informed the
  `ControlCenterBridgeHook`, `VivoTwsBridgeHook`, serialized property shapes
  and the `VivoBatteryHelper` device-binding path. Those integration files are
  GPL-compatible adaptations for this project.
- **[lingyired/status-trio](https://github.com/lingyired/status-trio)** —
  protocol research reference only; no source files were copied. Its
  2026-11-11 OPPO Enco X3 listening-mode notes document product ID `0x067410`,
  top-level write masks and sub-index normalization. The same byte facts were
  independently re-observed on the Enco X3 used to validate VivoOppoBridge 1.4.4.
- **[pzcn/OPods](https://github.com/pzcn/OPods)** (`v1.0.0-rc3`) — GPL-3.0-only.
  Its `ModelDocument`, `FilamentModel` and `ModelTexture` components informed
  and were adapted for `PopupModelDocument`, `PopupFilamentModel` and
  `PopupModelTextureView` to render user-imported local `.glb` / `.vfxms` 3D
  models. No proprietary product photos, models or CDN-fetched assets are
  bundled in this repository or APK.
- Earlier community references acknowledged by the original project:
  **Leaf-lsgtky/OppoPods**, **1812z/OppoPods**, **HyperPods** and the
  **OppoPodsManager** protocol notes. Only protocol facts and independently
  written code are included here.

## Bundled build-time components

- **Xposed Framework API 82** (`app/libs/api-82.jar`) — Copyright (C) 2012-2014
  rovo89 and contributors, licensed under the Apache License 2.0. It is bundled
  as a `compileOnly` dependency; the Xposed/LSPosed framework is provided by
  the user's device and is not redistributed in the APK. Full text:
  [licenses/Apache-2.0.txt](licenses/Apache-2.0.txt).
- **Gradle Wrapper** (`gradlew`, `gradlew.bat`, `gradle/wrapper/`) — Gradle,
  Inc., licensed under the Apache License 2.0. The Gradle distribution itself
  is not bundled; `gradle-wrapper.properties` downloads the official 8.14.7
  distribution from `services.gradle.org`.

## Build-time dependencies

Gradle resolves Android Gradle Plugin 8.7.3, Kotlin 2.0.21, Google Filament
1.74.0 (`filament-android`, `gltfio-android`, `filament-utils-android`, Apache
License 2.0), JUnit 4.13.2 and org.json:json:20231013 from their normal
repositories. Their license files are included in the resolved artifacts and
they are not vendored in this repository except for the Xposed API jar noted
above.

## Trademarks

vivo, OriginOS, OPPO and Enco are trademarks of their respective owners.
This is an unofficial community project with no affiliation, sponsorship or
endorsement from vivo, iQOO or OPPO.
