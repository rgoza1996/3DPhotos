# 3DPhotos

Snap a photo or a walkaround video, and Meta Muse Ember builds an interactive, exportable 3D model on your phone.

An offline-first Android app (`com.threedphotos.app`) that turns a single photo or a short silent walkaround into a stylized Three.js asset with vision-first generation, visual self-critique, and verified GLB export — entirely on-device rendering with the cloud used only for Muse Ember inference.

## Download

**[3DPhotos — release build (APK)](https://github.com/rgoza1996/3DPhotos/releases/tag/release)**

This is a debug-signed APK for evaluation.

Install:

1. Enable _Install unknown apps_ for your browser or file manager.
2. Install `app-debug.apk` from the release page above.
3. Open **3DPhotos → Settings → API Key** and paste your Meta Muse Ember API key.

## Features

- **Snap & Pro capture** — Snap (still photo) and Pro (silent walkaround video) with CameraX, gallery fallback, and framing guidance. No microphone is ever requested.
- **Agent Studio** — a closed loop of *render → 4-angle self-critique → refine*: Ember renders the current `createAsset(THREE)` draft in a sandboxed WebView, inspects four snapshots (front, 3/4, side, top) against the reference, and revises the code. Live steering messages are folded in while the build is running; after the first save, follow-up chat continues in the same Studio with an **Agent / Trace / Details** layout.
- **Four art styles** — Low Poly, Pixelated, Voxel, and Impressionistic (`core/prompts/Prompts.kt` → `BuiltInArtStyles.ALL`).
- **Verified GLB export** — `verify_glb_export` validates the binary glTF 2.0 header, byte length and chunk assembly before any file is shared or saved.
- **Asset library** — newest-first list with rename, refine (re-open in Agent Studio with the saved `asset.js` as context), and delete behind a confirmation dialog.
- **Per-step cost transparency** — every agent trace entry shows prompt + completion tokens with a USD estimate; the Studio header and Details tab show session totals.

App navigation (`ui/navigation/NavHost.kt`): five bottom tabs — Home, Snap, Pro, Assets, Settings — plus Presets, Preview, Asset Detail, and Agent Studio as full-screen destinations (9 routes in total).

## How it works

Meta Muse Ember plans in natural language and drives four tools via function calling:

- `render_and_inspect_3d` — validates the draft, loads it in the WebView sandbox, and returns mesh/triangle stats plus four JPEG snapshots.
- `ask_user` — asks a clarifying question (optionally requesting a photo or video) when the reference or goal is ambiguous; the agent pauses in a Waiting-for-user state.
- `verify_glb_export` — exports the current draft and checks that the bytes form a valid GLB v2 container.
- `finalize_asset` — persists the approved `asset.js` and writes a SQLite record so the model appears in the asset library and is available for Refine.

The loop runs up to six steps; user steering queued mid-build is injected on the next step boundary. After `finalize_asset` succeeds the Studio stays open for conversational follow-up — questions are answered directly, geometry requests trigger a fresh render → critique → verify → finalize cycle.

```mermaid
flowchart LR
    A[Reference photo or walkaround frames] --> B[Ember chatWithTools]
    B --> C{Tool called}
    C -->|render_and_inspect_3d| D[Sandbox WebView: render + 4-angle snapshots]
    D --> E[Self-critique vs reference + refine]
    E --> B
    C -->|ask_user| F[Waiting for user]
    F --> B
    C -->|verify_glb_export| G[GLB validation]
    C -->|finalize_asset| H[Saved to asset library]
```

## Built with Meta

The app’s **only** model is **`muse-ember-1.0`** (`provider/ember/Ember.kt` → `MetaEmberConstants.MODEL_ID`), reached via the Meta API at `https://api.meta.ai/v1`. Ember is used for:

- reference analysis (`analyzeReference`),
- tool-calling 3D code generation (`chatWithTools` → `render_and_inspect_3d` / `verify_glb_export` / `finalize_asset`),
- visual self-critique from the four sandbox snapshots, and
- conversational edits and steering in follow-up chat.

3DPhotos was built with **Muse Code across 7 sessions**; the full Muse Code trajectories are shipped in `docs/`:

| Trajectory | Size | Steps |
| --- | --- | --- |
| [trajectory-2026-12-02-015322.json](docs/trajectory-2026-12-02-015322.json) | 19.6 MB | 7,733 |
| [trajectory-2026-12-02-050100.json](docs/trajectory-2026-12-02-050100.json) | 10.9 MB | 5,090 |
| [trajectory-2026-12-02-052704.json](docs/trajectory-2026-12-02-052704.json) | 4.4 MB | 1,340 |
| [trajectory-2026-12-02-054204.json](docs/trajectory-2026-12-02-054204.json) | 6.5 MB | 2,871 |
| [trajectory-2026-12-02-144000.json](docs/trajectory-2026-12-02-144000.json) | 2.1 MB | 989 |
| [trajectory-2026-12-02-144254.json](docs/trajectory-2026-12-02-144254.json) | 5.2 MB | 2,309 |
| [trajectory-2026-12-03-002958.json](docs/trajectory-2026-12-03-002958.json) | 2.5 MB | 1,234 |

*Size from `ls -l` and `sessions[0].step_count` from each file at commit `ffc1b48`.*

Bundled render runtime is `three@0.170.0` (MIT, see `THIRD_PARTY_LICENSES.txt`).

## Security and privacy

Generated JavaScript is treated as **untrusted**. It runs only inside an offline WebView sandbox:

- `WebViewAssetLoader` serves the bundled `threejs_sandbox/` from `https://appassets.androidplatform.net`; a request allowlist (`SandboxUrlPolicy`) permits only `https` URLs on that host under `/assets/threejs_sandbox/` and rejects everything else with HTTP 403.
- `configureSandboxWebView` lockdown: file/content access off, DOM storage and database off, no-cache, no multiple windows, geolocation and `allowFileAccessFromFileURLs` / `allowUniversalAccessFromFileURLs` disabled, mixed content never allowed.
- Strict Content-Security-Policy in `assets/threejs_sandbox/index.html`:

  ```html
  default-src 'none'; script-src 'self' 'unsafe-eval' 'sha256-…'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; connect-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none';
  ```

- A static validator (`core/prompts/Prompts.kt` → `ThreeJsStaticValidator`) rejects `fetch`, `eval`, `WebGLRenderer` / `OrbitControls` overrides, HTML/SVG tags, `postMessage` smuggling, prototype/constructor chains and undeclared `window` / `parent` / `top` / `location` globals, among other patterns.
- Resource and time limits: 3 s execution budget, 10 s load watchdog, 15 s export timeout, GLB cap of ~24 MiB, and mesh/triangle ceilings (500 meshes / 200k triangles).

The Meta API key is encrypted at rest with **Android Keystore + Google Tink AES-256-GCM** (`core/security/Security.kt` → `KeystoreAeadProvider`, `EncryptedSecretStore`), slot-bound with DataStore. Camera access requires an explicit user grant (`AndroidManifest.xml` requests only `INTERNET` and `CAMERA`); Pro walkaround video is captured with `VideoCapture` and never enables audio — there is no `RECORD_AUDIO` permission.

## Architecture

```
:app
├── core/
│   ├── model/        # pure DTOs: ArtStyleId, SavedAssetRecord, GenerationSettings
│   ├── prompts/      # BuiltInArtStyles, PromptAssembler, ThreeJsCodeExtractor, ThreeJsStaticValidator
│   ├── provider/     # AiProvider interface + ProviderRegistry (sole muse-ember)
│   ├── security/     # Keystore + Tink AES-256-GCM secret store
│   └── storage/      # MediaFileStore (atomic fsync+rename), ProjectRepository (SQLite), PresetRepository
├── provider/ember/   # MetaEmberProvider (Meta API client), MetaUsageTracker, cost calculator
├── feature/
│   ├── agent/        # AgentSessionController (tool loop), AgentStudioScreen (Agent/Trace/Details)
│   ├── capture/      # SnapViewModel + ProVideoViewModel (CameraX), VideoFrameExtractor
│   ├── renderer/     # WebViewSandboxBridge, SandboxWebViewClient, GlbExportController
│   ├── jobs/         # GenerationJobCoordinator (batch variations, semaphore, cancel/retry)
│   ├── assets/ home/ presets/ settings/
└── ui/
    ├── navigation/   # NavHost: 5 tabs, 9 routes, Agent Studio full-screen
    └── theme/        # Material 3 theme
di/                   # AppContainer / DefaultAppContainer: manual constructor DI, appScope (SupervisorJob + Dispatchers.Default)
```

The app is offline-capable for rendering and storage; network is used only to call the Meta API.

## Build from source

Prerequisites (from Gradle config — `app/build.gradle`, `build.gradle`):

- **JDK 17** for the app (`compileOptions sourceCompatibility/targetCompatibility = JavaVersion.VERSION_17`, `kotlinOptions.jvmTarget = '17'`); a newer LTS (21/25) works as well.
- **Android SDK** with compile/target SDK 36 and min SDK 30.
- **Gradle 9.6.0** via the wrapper, **Android Gradle Plugin 8.9.1**, **Kotlin 2.2.20**.

```bash
export JAVA_HOME="<path-to-jdk-17-or-later>"
export ANDROID_HOME="<path-to-android-sdk>"
# optional: export GRADLE_USER_HOME="<path-to-gradle-home>"

./gradlew assembleDebug --console=plain
./gradlew testDebugUnitTest --console=plain
./gradlew lintDebug --console=plain
./gradlew connectedDebugAndroidTest --console=plain   # requires a connected device/emulator
```

## Verification

Results below are from this repo at commit **`ffc1b48`**, run on **2026-12-03** (Gradle 9.6.0, JDK 25, `testDebugUnitTest` with `--rerun-tasks`, `lintDebug` fresh).

| Check | Result |
| --- | --- |
| `./gradlew testDebugUnitTest` | **108 tests, 0 failures, 0 skipped** (18 suites, XML in `app/build/test-results/testDebugUnitTest`) |
| `./gradlew lintDebug` | **0 errors, 69 warnings** (7 Info, 76 issues total; see `app/build/reports/lint-results-debug.xml`) |
| `./gradlew connectedDebugAndroidTest` | **Not run — no device connected** in this session (`adb devices` empty) |

Connected tests were last verified on **2026-12-02** at commit `2c93d8b` on **SM-F741U (R5CXB0NA7HH, Android 17 / API 37)** with **8/8 passed, 0 failures** — cited here for context, not re-claimed for `ffc1b48` from this session. See the full record, including the pre-Agent-Studio offline history and the bounded live `muse-ember-1.0` smoke test, in [docs/verification-report.md](docs/verification-report.md).

## License

Copyright 2026 rgoza1996

Licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE).
Bundled third-party components (three.js, OrbitControls, GLTFExporter) remain under their own licenses; see [THIRD_PARTY_LICENSES.txt](THIRD_PARTY_LICENSES.txt).
