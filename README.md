# 3DPhotos — Clean-Room Android App

`com.threedphotos.app` — offline-first Android app that turns everyday photos and silent walkarounds into stylized interactive 3D models using **Meta Muse Ember (`muse-ember-1.0`)** exclusively. No demo video; the developer records the 3-minute organizer demo separately. This repo ships only the app and the deterministic ~75-second trailer.

## Architecture
- `:app` single module, manual constructor DI (`AppContainer`/`DefaultAppContainer`), `CoroutineScope(SupervisorJob() + Dispatchers.Default)` appScope.
- Layers: `core/model` (pure DTOs), `core/provider` (sole `muse-ember` registry), `core/security` (Tink `AeadConfig` + `AndroidKeysetManager` `AES256_GCM`, fail-closed + 1 reset, DataStore slot-bound AAD), `core/prompts` (4 styles, 5 settings, 5-stage extractor, lexical `ScopeWalker` + obfuscation validator), `provider/ember` (`MetaModelApiClient` 4MiB/64KiB, HTTPS guard, polymorphic content, pre-validation usage capture, secret scrubbing, persistent `threedphotos_usage`), `core/storage` (atomic `fsync`+rename `MediaFileStore`, `PresetRepository` `.corrupt` backup, SQLite `threedphotos.db` v1 `PRAGMA foreign_keys=ON` `UPDATE`-then-`INSERT`), `feature/jobs` (`OutputPlan` 1–3 variations/multi-style, `BatchCostConfirmationDialog`, `Semaphore(2)`, 1 auto-retry 5xx/timeout max 4), `feature/renderer` (offline WebView sandbox with `WebViewAssetLoader`, 403 `SandboxWebViewClient`, `connect-src 'none'` CSP, `addWebMessageListener` origin `https://appassets.androidplatform.net`, 10s/15s watchdogs, `196608B` chunked GLB v2 ≤24MiB), `feature/capture` (Snap 1536px/4MiB EXIF 8-case, Pro silent video-only 800ms–30s, 7 frames/clip ≤1024px, ≤12 recency budget), `feature/assets`/`settings`/`home`, `ui/navigation` (8 routes, 6 bottom tabs) + `di`.
- Bundled `three@0.170.0` ESM (`691KB` `three.module.min.js`, `32KB` `OrbitControls`, `81KB` `GLTFExporter`, MIT in `THIRD_PARTY_LICENSES.txt`).

## Implemented Features
- Snap: CameraX Preview/ImageCapture `CAPTURE_MODE_MINIMIZE_LATENCY`, flash, gallery fallback (24MiB), `ImagePrepHelper` EXIF + compression, auto analysis, retake cleanup, style/variation/multi-style, batch dialog → `GenerationJobCoordinator` → Preview.
- Pro: silent `VideoCapture Recorder HD` (never `withAudioEnabled`, zero `RECORD_AUDIO`), 29.75s auto-stop, ON_STOP cleanup, frame extraction 7/12, missing-angle card (must not block generation), recency-weighted budget.
- Presets, Job coordinator (immediate sibling persistence, cooperative cancel preserving completed), WebView sandbox (real shadowed globals, resource/time watchdogs, GLB export), Asset library (newest-first, rename/delete/cached GLB, regenerate pre-flight), Settings (encrypted key + persistent USD telemetry with $5/$7/$8.50 banners, ping, reset dialog).
- Offline `MockWebServer` 5-tier E2E (70 tests, 0 failures, 0 skipped) + `ThreeJsSandboxSecurityTest` (configureSandboxWebView, 403, wrap, 0 TCP) + `OnDeviceEndToEndTest` (WebView bridge `sandboxReady threeVersion=170` -> `assetLoaded` -> binary GLB v2, Keystore Tink round-trip `_android_test_slot`, SQLite cascade) — **7/7 connected tests passed on SM-F741U (Android 17 / API 37)**. Live `muse-ember-1.0` smoke (4 req, <$0.05) in verification report.

## Build / Test
```bash
export JAVA_HOME=/home/roggoz/Disks/WDB/android-toolchain/jdk-25
export ANDROID_HOME=/home/roggoz/Disks/WDB/android-toolchain/android-sdk
export GRADLE_USER_HOME=/home/roggoz/Disks/WDB/android-toolchain/gradle-home
./gradlew testDebugUnitTest assembleDebug compileDebugAndroidTestKotlin lintDebug --console=plain
# Device:
./gradlew connectedDebugAndroidTest
```
Verification details (offline vs device checks honestly separated) → `docs/verification-report.md`. Licenses → `THIRD_PARTY_LICENSES.txt`.

## Trailer
`../3DPhotos_YouTube_Trailer.mp4` (`1920×1080`, `30fps`, `H.264/yuv420p`, `AAC 48kHz stereo`, `75.60s`) deterministic local only (Blender EEVEE studio, Playwright SwiftShader WebGL over `127.0.0.1`, Pillow UI plates, `numpy/scipy` chord bed). Kept untracked outside git (`trailer_work/`).

## License

Copyright 2026 rgoza1996

Licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE).
Bundled third-party components (three.js, OrbitControls, GLTFExporter) remain under their own licenses; see [THIRD_PARTY_LICENSES.txt](THIRD_PARTY_LICENSES.txt).
