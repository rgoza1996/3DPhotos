# 3DPhotos Verification Report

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
