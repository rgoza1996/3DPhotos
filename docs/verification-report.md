# 3DPhotos Verification Report

## Current Release Verification (ffc1b48, 2026-12-03)

Fresh, first-hand results from this session on the release commit `ffc1b48` (the tip of `main` when the release tag was created). Toolchain: Gradle 9.6.0, AGP 8.9.1, Kotlin 2.2.20, JDK 25 in the shell (app `sourceCompatibility`/`jvmTarget` is Java 17). Commands run exactly as shown.

- `./gradlew testDebugUnitTest --rerun-tasks` — **108 tests, 0 failures, 0 skipped** (18 test suites; aggregated from `app/build/test-results/testDebugUnitTest/*.xml`). No failures, no skips.
- `./gradlew lintDebug` — **0 errors, 69 warnings** (plus 7 Info, 76 issues total). Top warning IDs: `GradleDependency` (30), `DefaultLocale` (7), `RequiresFeature` (7), `AutoboxingStateCreation` (7), `UseKtx` (5), `UseTomlInstead` (5), `ModifierParameter` (4), `AndroidGradlePluginVersion` (3), `MissingOnRenderProcessGone` (2), `StaticFieldLeak` (2). XML: `app/build/reports/lint-results-debug.xml`; HTML report in the same directory.
- `./gradlew connectedDebugAndroidTest` — **not run in this session — no device connected** (`adb devices` returned empty under `$ANDROID_HOME/platform-tools/adb`).

Last verified on-device result, **not re-run in this session**: `./gradlew connectedDebugAndroidTest` on **SM-F741U (R5CXB0NA7HH, Android 17 / API 37)**, commit **`2c93d8b`**, **2026-12-02** — **8/8 tests passed, 0 failures**. Do not treat that result as validating `ffc1b48` on device; the code delta is the addition of the seven `docs/trajectory-*.json` uploads (no source changes), but the on-device claim below is explicitly dated to the commit and date it was measured.

Source facts for this report were confirmed by reading the code in this session:

- Navigation (`ui/navigation/NavHost.kt`): five bottom tabs — Home, Snap, Pro, Assets, Settings — and nine routes: `home`, `snap`, `pro`, `assets`, `presets`, `settings`, `preview/{jobId}`, `asset_detail/{assetId}`, `agent_studio/{sessionId}`.
- Art styles (`core/prompts/Prompts.kt` → `BuiltInArtStyles.ALL`): Low Poly (`LOW_POLY`), Pixelated (`PIXELATED`), Voxel (`VOXEL`), Impressionistic (`IMPRESSIONISTIC`).
- Agent tools (`feature/agent/Agent.kt` → `AgentToolSchemas.tools`): `render_and_inspect_3d`, `ask_user`, `verify_glb_export`, `finalize_asset`. Loop renders 4 angles (front, three_quarter, side, top), self-critiques, and refines; steering messages queued while running are injected at step boundaries.
- Sandbox (`feature/renderer/Renderer.kt` → `SandboxUrlPolicy`, `SandboxWebViewClient`, `configureSandboxWebView`; `assets/threejs_sandbox/index.html`): `WebViewAssetLoader` on `https://appassets.androidplatform.net`, `403` for disallowed URLs, lockdown WebSettings, and CSP with `connect-src 'none'`.
- Security (`core/security/Security.kt`): Android Keystore master key with Tink `AES256_GCM` via `AndroidKeysetManager`; `AndroidManifest.xml` requests only `INTERNET` and `CAMERA` (no `RECORD_AUDIO`).

Trajectory files present at `ffc1b48` (sizes from `ls -l`, step counts from `sessions[0].step_count`):

| File | Size | Steps |
| --- | --- | --- |
| `docs/trajectory-2026-12-02-015322.json` | 20,546,928 B | 7,733 |
| `docs/trajectory-2026-12-02-050100.json` | 11,378,174 B | 5,090 |
| `docs/trajectory-2026-12-02-052704.json` | 4,600,006 B | 1,340 |
| `docs/trajectory-2026-12-02-054204.json` | 6,771,442 B | 2,871 |
| `docs/trajectory-2026-12-02-144000.json` | 2,191,480 B | 989 |
| `docs/trajectory-2026-12-02-144254.json` | 5,400,367 B | 2,309 |
| `docs/trajectory-2026-12-03-002958.json` | 2,643,057 B | 1,234 |

## Historical Verification (pre-Agent-Studio)

## Offline Tests (Passed) - Post-Remediation
- `./gradlew testDebugUnitTest assembleDebug compileDebugAndroidTestKotlin lintDebug --rerun-tasks` — **70 tests, 0 failures, 0 skipped, 0 lint errors, 60 lint warnings** (warnings are non-blocking: ApplySharedPref, DefaultLocale, ExifInterface, MissingOnRenderProcessGone, AndroidGradlePluginVersion, GradleDependency)
- `./gradlew connectedDebugAndroidTest` on **SM-F741U (R5CXB0NA7HH, Android 17 / API 37)** — **7 tests, 0 failures, 0 skipped**: 4× `ThreeJsSandboxSecurityTest` (lockdown, 0 `@JavascriptInterface`, 0 TCP loopback, 403) + 3× `OnDeviceEndToEndTest` (real WebView `sandboxReady threeVersion="170"` -> `assetLoaded meshCount>0` -> valid binary GLB v2; Keystore+Tink round-trip on `_android_test_slot`; SQLite `PRAGMA foreign_keys=ON` upsert/rename/ON DELETE CASCADE)
- `adb install -r app-debug.apk` (77M) + `am start -n com.threedphotos.app/.MainActivity` on SM-F741U → PID 6157 alive after 3s; `logcat -d` shows **zero** `Uncaught TypeError`, zero `AndroidRuntime` exceptions, zero crashes (postMessage 1-arg fix, favicon banner suppression verified on device)
- `./gradlew assembleDebug` — APK 77M at `app/build/outputs/apk/debug/app-debug.apk`
- `./gradlew compileDebugAndroidTestKotlin` — passes (4 WebView security checks including `configureSandboxWebView` lockdown, zero `@JavascriptInterface`, 0 TCP loopback)
- `./gradlew lintDebug` — 0 errors, 60 warnings (see XML) — never claim 0 warnings if warnings exist

## Live Smoke (Bounded, 4 requests << $0.05)
- GET https://api.meta.ai/v1/models -> 200 (muse-ember-1.0 present)
- validateConnection (max_tokens 256, temp 0.0) -> 200 OK, usage prompt 15 completion 37 total 52 (cost ~ $0.00002)
- analyzeReference (1 synthetic JPEG 200x200, max_tokens 1024, temp 0.2) -> 200, finish stop, usage prompt 85 completion 841 (reasoning 683) total 926. Live returned {"AnalysisResult": {...}} wrapper (quirk documented below)
- generateAsset (max_tokens 4096, temp 0.4) -> 200, usage prompt 89 completion 1970 (reasoning 1782) total 2059, content len 690

Cost calculation: (15*0.10+37*0.50)/1e6 + (85*0.10+841*0.50)/1e6 + (89*0.10+1970*0.50)/1e6 ≈ $0.00047 total app spend, well under $0.50.

## Quirk Found
Live muse-ember-1.0 sometimes wraps AnalysisResult in {"AnalysisResult": {...}} or returns code JSON with extra markdown fences. Offline MockWebServer regression added to handle both wrapped and direct forms, and extractor already handles fenced fallback natively; provider will also unwrap {"AnalysisResult"} wrapper.

## Physical Device Checks (Unrun in Sandbox - require Android 30+ device)
- connectedDebugAndroidTest on real device (ThreeJsSandboxSecurityTest)
- Keystore TEE save/read ember_api_key in Settings + backup exclusion
- CameraX Snap EXIF 1536px/4MiB and Pro silent mp4 0 audio streams via ffprobe, 29.75s auto-stop
- WebView 10s load watchdog "Reload 3D Viewer" + GLB SAF/FileProvider share valid header externally
- In-app Settings telemetry persistence after process restart + Meta usage dashboard screenshot + /export trajectory

## Notes
- All live probes used in-memory key only, never logged or committed. Offline Gradle passes with no API key present.
- Trailer (P6) is deterministic local only, $0 API.
