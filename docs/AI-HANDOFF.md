# AI Handoff — GameBooster status & debugging notes

Living document for any AI agent (or human) picking this repo up. Read this before changing
frame generation or Shizuku code. Update it after every significant change.

**Last updated:** 2027-01-01 · version 1.1.0 (versionCode 2) · branch `main`

> Release policy: **every published build bumps `versionCode`/`versionName` and gets a NEW
> release tag** (v1.0.0 → v1.1.0 → …). Re-uploading to the same tag/asset name leaves the
> download URL unchanged, and browsers serve the cached old APK — the user then unknowingly
> runs the previous build (this happened once already).

---

## 1. What this app is

GameZ-style Android game booster, package `com.gamebooster.app`:

- **Shizuku shell tuning (no root)** — `cmd game set`, refresh-rate forcing with readback,
  HyperOS joyose per-game override, appops, ping, background cleanup, animation scales.
- **Frame generation** — MediaProjection → ImageReader capture → native Rust/Vulkan optical-flow
  interpolation → presented on a secure overlay `SurfaceView`, paced by Choreographer.
- Kotlin + Jetpack Compose Material 3, dark gaming UI. minSdk 26, target 34. On-device only:
  no accounts, ads, or analytics.

Key files:

| Area | File |
| --- | --- |
| Frame-gen service (capture, overlay, pacing, lifecycle) | `app/src/main/java/com/gamebooster/app/service/FrameGenService.kt` |
| Native Vulkan engine (JNI entry points) | `native/framegen/src/lib.rs` |
| Shizuku manager (exec + diagnostics) | `app/src/main/java/com/gamebooster/app/service/ShizukuManager.kt` |
| State + actions + diagnostic report | `app/src/main/java/com/gamebooster/app/MainViewModel.kt` |
| Shizuku provider declaration | `app/src/main/AndroidManifest.xml` |

## 2. Development environment constraints (important)

The app is developed **on-device in Termux** (Android). This changes how you debug:

- **No working `adb`** from Termux (Exec format error). You cannot inspect a device, take
  screenshots, or read logcat. All on-device verification is done through the app's own
  **diagnostics UI** and the user pasting results.
- `grep`/`glob` tools may fail with ripgrep execution errors in this repo — use `read` or
  plain `grep` in shell instead.
- Use `~/.cache/opencode/tmp/opencode/` instead of `/tmp` (Termux is single-user; `/tmp`
  may not be writable by other tools).
- Rust is available natively in Termux (`cargo`, `rustc` at `/data/data/com.termux/files/usr/bin`).
  The crate builds with `cargo build --release --target aarch64-linux-android` using the
  `.cargo/config.toml` in `native/framegen/` (linker = `clang`). No NDK needed.
- **Build the app:** `cd ~/gamebooster && ./gradlew assembleDebug` →
  `app/build/outputs/apk/debug/app-debug.apk` (AGP 8.5.2, Gradle 8.7, JDK 17, SDK at `~/android-sdk`).
  Termux needs `android.aapt2FromMavenOverride` in `gradle.properties` (already set).

## 3. Shizuku connection — status & debugging history

User symptom: "app not getting connected to Shizuku" (Shizuku app itself worked; device runs
Shizuku `v14.0.48-next (2485)`, newer than the bundled API 13.1.5 — API is forward compatible).

Root causes found and fixed:

1. **Wrong provider wiring in `GameBoosterApp.onCreate()`** —
   `ShizukuProvider.enableMultiProcessSupport(true)` was called there. This app is single-process;
   that call marks the (non-provider) process as multi-process and makes it skip the binder
   handshake. Removed.
2. **Manifest contract** (already correct, verify if connection breaks again):
   `rikka.shizuku.ShizukuProvider`, authority `${applicationId}.shizuku`
   (`com.gamebooster.app.shizuku`), `exported="true"`, `multiprocess="false"`,
   `android:permission="android.permission.INTERACT_ACROSS_USERS_FULL"`. Shizuku's server
   probes this provider; the merged manifest must show it with the V23 permission and
   V3-support meta-data.

**Diagnostics built into the app** (Home + Boost tabs, "Shizuku" cards):

- Live fields: installed Shizuku version, binder alive, permission, API version/uid, provider entry.
- `Test shell` / `Direct shell` — run `echo …; id; getprop/settings get …` through Shizuku and
  show exit code + stdout/stderr verbatim.
- `Generate diagnostic` → full report (device, app version, frame-gen state, tuning state,
  all Shizuku probes, shell results, refresh readback, activity log). `Copy report` puts it on
  the clipboard.

**Workflow when the user reports Shizuku issues:** ask them to run
`Generate diagnostic` → `Copy report` → paste the output back. The report distinguishes
binder-offline vs permission-denied vs provider-missing vs shell-failure.

`ShizukuManager.exec()` runs `Shizuku.newProcess` via reflection, reads stdout/stderr on helper
threads (no pipe deadlock), times out with exit `-2`, and unwraps
`InvocationTargetException` causes into the error string.

## 4. Frame generation — status & debugging history

Architecture: `FrameGenService` (Kotlin) captures via `MediaProjection` + `ImageReader`
(RGBA_8888), copies into a direct `ByteBuffer`, pushes to the native engine; `lib.rs` creates a
Vulkan swapchain on the overlay SurfaceView's `ANativeWindow`, uploads the frame as a texture,
and renders interpolated frames. Presentation is paced by Choreographer to the target FPS
(FIFO present mode). JNI: `nativeInit/PushFrame/Render/Destroy/Stats/LastError/Version`.

### Bug 1 — landscape games rendered vertically (FIXED 2027-01-01)

Symptom: starting Frame Gen inside a landscape game (e.g. CoD Mobile) produced vertical/portrait
output on the landscape overlay.

Root cause (two contributing bugs, both fixed):

1. **`computeCaptureSize()` double-swapped dimensions.** `Display.getRealMetrics()` already
   returns rotation-adjusted logical dimensions (AOSP: `DisplayInfo.logicalWidth/Height` are
   rotation-adjusted) — in landscape it returns 2772×1280 on this device. The code then
   swapped width/height again for rotation 90/270 → captured 1280×2772 (portrait) while the
   game rendered landscape. **Fix: never swap; trust getRealMetrics() as-is.**
2. **Swapchain `pre_transform` used `caps.current_transform` without pre-rotating the shader
   output.** With `preTransform = ROTATE_90` the compositor does not rotate; the app must
   render pre-rotated. Our fullscreen quad renders unrotated. **Fix: prefer
   `IDENTITY` when `supportedTransforms` allows it** (the SurfaceView is already sized to the
   current orientation, so unrotated rendering is correct).

After any `lib.rs` change: rebuild and copy the library, then rebuild the APK:

```bash
cd ~/gamebooster/native/framegen && cargo build --release --target aarch64-linux-android
cp target/aarch64-linux-android/release/libframegen.so \
   ../../app/src/main/jniLibs/arm64-v8a/libframegen.so
cd ~/gamebooster && ./gradlew assembleDebug
```

### Bug 2 — capture-buffer races (FIXED 2027-01-01)

`onFrameAvailable()` read `frameBuffer`, `captureW`, `captureH` as three separate volatile
fields while `allocateBuffers()`/`cleanup()`/`handleDisplayChange()` replaced them on the main
thread → possible new-buffer-with-old-dimensions. **Fix:** an immutable `CaptureBuffer(buffer,
width, height)` snapshot replaced atomically under `bufferLock`; the frame thread snapshots it
once and validates `image.width/height` against it before copying (stale ImageReader frames
after a rotation rebuild are skipped).

### Bug 3 — pace-state races (FIXED 2027-01-01)

`presentFrame()` read/wrote `lastPresentNs`, `lastRenderedSeq`, `lastRenderedRaw` outside
`paceLock`. **Fix:** gate-check and commit under `paceLock`. `handleDisplayChange()` now also
resets all pace state (frameSeq, lastSourceNs, rendered-seq, present time) after a rebuild.

### Update 2027-01-01, build 2 — three more fixes from on-device testing

1. **`Rotation rebuild failed: … createVirtualDisplay multiple times on the same instance`**
   Android 14+ (this HyperOS/Android 17 build) throws if `MediaProjection.createVirtualDisplay()`
   is called twice on one projection. Rotation rebuild now uses
   `VirtualDisplay.resize(w, h, dpi)` + `setSurface()` with a fresh `ImageReader`
   (`rebuildCapturePipeline()`); `createVirtualDisplay` happens exactly once per session.
   If the rebuild throws, the service `fail()`s cleanly (capture pipeline would be dead anyway).
2. **Shizuku shell always failed fast with exit `-2` and empty streams.**
   Root cause: `ShizukuRemoteProcess` (Shizuku-API) only implements **blocking** `waitFor()`.
   Our code called `process.waitFor(timeout, unit)` — the `java.lang.Process` default —
   which **polls `exitValue()`** in a loop, and that throws across the binder for a
   still-running child. Every command failed within milliseconds and we destroyed the child
   before it flushed output → `-2`, empty stdout/stderr. Fix: run blocking `waitFor()` on a
   single-thread executor with `Future.get(timeout)`; exit `-2` = timeout, `-3` = wait error
   (cause surfaced into stderr); destroy the child on timeout. Device report before the fix:
   binder/permission/provider all healthy (`pingBinder=true`, `checkSelfPermission=0`,
   `getUid=2000`) but every shell call `-2` in ~1s intervals.
3. **Overlay blocked touches + blurry output.** The fullscreen opaque overlay trips HyperOS's
   touch-obscuring cap (`maximum_obscuring_opacity_for_touch`, default 0.8). Frame Gen start
   now applies `setOverlayTouchPassThrough(true)` via Shizuku (best-effort, logged) and resets
   it on stop. Capture resolution default raised 1280 → 1920 (chips 1280/1600/1920/2400,
   long-side pixels, not "p" values) — 1280 upscaled to a 2772-wide panel was the blur.

`VirtualDisplay.resize()` is API 21+ and documented as the way to adapt without recreating;
`MediaProjection#setRotation` (API 36+) is an alternative not used here.

### Remaining known risks / next steps

- **No on-device verification yet of the landscape fix** — needs the user to install the new
  APK and test CoD Mobile in landscape. If still wrong, the next suspects (in order) are:
  capture VirtualDisplay buffer orientation (check the HUD `source→output` fps and capture
  WxH in the status line), and texture-vs-swapchain aspect handling in `lib.rs` (extent comes
  from `caps.current_extent`, texture from the Java capture dims).
- `nativeStats()` returns `[generated, uploaded, tex_w, tex_h]`; Kotlin only reads index 0.
  Surfacing tex_w/tex_h in diagnostics would make capture/texture mismatches visible.
- Frame-gen adds ~1 frame latency; expect this. Anti-cheat may flag overlay+capture — the UI
  already warns.
- Shizuku API bundled is 13.1.5 vs device Shizuku 14.0.48-next; works, but consider bumping
  the Shizuku artifacts when updating dependencies.

## 5. Publishing workflow

1. Commit with a clear message, push to `origin main`.
2. Update the `v1.0.0` release asset (GitHub release ID `505407628`) by uploading the new
   APK, or create a new release tag per version bump. Record the SHA-256 in the release notes.
3. Update this handoff doc + `README.md` feature list when behavior changes.

## 6. Conventions

- Kotlin official style, Jetpack Compose Material 3. Package `com.gamebooster.app.*`.
- Stay honest in UI copy: no guaranteed 120 FPS, latency/heat/anti-cheat caveats are already
  written into the screens — keep them.
- Cache cleaning only touches safely recoverable paths. No analytics/ads/tracking deps.
- Don't commit `local.properties`, APKs, or keystores.

### Update 2027-01-01, v1.1.2 — deep-scan fixes (black overlay)

Deep scan of all ~7.6k lines found three engine defects behind the persistent black
overlay ("2 layers, only black"):

1. **No swapchain recreation on `ERROR_OUT_OF_DATE`.** If the overlay window was
   resized by the system outside our rotation path, every `render()` failed forever
   and the overlay stayed on the cleared black frame. Native now returns `-5` for
   out-of-date; Kotlin `rebuildNativeEngine()` re-inits the engine on the current
   surface (proven path) instead of retrying a dead swapchain.
2. **Static-only viewport.** The pipeline's dynamic VIEWPORT state was created and
   discarded (`let _ = dynamic_state;`). Any extent change without full re-init left
   a stale viewport. Pipeline now declares dynamic VIEWPORT+SCISSOR and render sets
   both after `cmd_bind_pipeline` (binding resets dynamic state — order matters).
3. **First-frame barrier old-layout** claimed `SHADER_READ_ONLY` for textures created
   `UNDEFINED`; now `UNDEFINED`/`TOP_OF_PIPE`/empty access (correct per spec).

Also confirmed sound: staging copy sizes, fence ordering (upload waits render+upload,
render waits render+upload), per-image descriptor sets pointing at prev/curr views,
CLAMP_TO_EDGE linear sampler, fullscreen triangle winding (cull off), shader `.spv`
blobs present and current, Gradle auto-copies the Rust `.so` from `target/` at preBuild.
Known cosmetic leftovers: first-frame transition claims fixed; `stamp_buffer` unused;
release build minifies (we ship debug).
