# GameBooster

A GameZ-style Android game booster: Shizuku shell tuning (no root) plus on-device Rust/Vulkan frame interpolation, with a native Kotlin + Jetpack Compose Material 3 dark UI.

Built for a 120 Hz Redmi Turbo 4 Pro (HyperOS / Android 17), but works on any Android 8.0+ (API 26+) device with Shizuku.

## Download

Grab the latest APK from the [Releases](../../releases/latest) page:

- `app-debug.apk` — signed debug build, install directly on your phone.

## Features

- **Shizuku toolkit (no root)** — game mode (`cmd game set`), refresh-rate forcing with readback, HyperOS joyose per-game FPS override, overlay/capture appops, ping, background cleanup, animation scales, fixed-performance mode, touch pass-through.
- **120 FPS preset** — force 120 Hz, joyose override for the active game, game mode PERFORMANCE + 120 fps, sustained performance, 0.5× animation scales, frame-gen defaults (120 Hz target, 2× 60→120).
- **Frame generation** — captures the screen via MediaProjection/ImageReader, blends and uploads frames in native Rust + Vulkan (ash), presents to an overlay SurfaceView paced by Choreographer to the target FPS. Modes: Off, 2×, 3×, 4×, custom (1.5×–4×).
- **Games** — per-game profiles.
- **One-tap reset** — restores refresh rate, joyose override, animation scales, fixed-performance mode, touch pass-through and overlay state.
- **HUD** — live source/output FPS, generated frame counter, engine version.
- On-device only: no accounts, no ads, no analytics.

## Requirements

- Android 8.0+ (minSdk 26), arm64-v8a.
- [Shizuku](https://shizuku.rikka.app/) installed and paired for the shell-tuning features.
- For HyperOS/Xiaomi: enable USB debugging **and** "USB debugging (Security settings)", set battery saver to "No restrictions", allow background pop-up windows, and turn off Xiaomi Game Turbo for the game if it fights the overlay.

## Install

1. Download `app-debug.apk` from Releases.
2. Allow "install unknown apps" for your browser/file manager and install it.
3. Open the app, grant Shizuku permission when asked.
4. Optional: enable the HyperOS permissions from the checklist card on the Boost tab.
5. To use Frame Gen, grant overlay permission and accept the MediaProjection screen-capture prompt.

## Build from source

Requirements: JDK 17, Android SDK (platform 34, build-tools 34.0.0), Rust toolchain with Android targets (`aarch64-linux-android`) and `cargo-ndk` or NDK for the native lib (the prebuilt `libframegen.so` is already in `app/src/main/jniLibs/arm64-v8a/`).

```bash
./gradlew assembleDebug
# APK -> app/build/outputs/apk/debug/app-debug.apk
```

The native Rust/Vulkan engine lives in `native/framegen/`. After changing it:

```bash
cd native/framegen && cargo build --release --target aarch64-linux-android
cp target/aarch64-linux-android/release/libframegen.so ../../app/src/main/jniLibs/arm64-v8a/
```

## For AI contributors

Read [docs/AI-HANDOFF.md](docs/AI-HANDOFF.md) before changing frame-generation or Shizuku code —
it documents the debugging history (Shizuku provider wiring, the landscape capture double-swap,
Vulkan pre-transform), the on-device diagnostics workflow, environment constraints (developed
in Termux, no adb), and the native rebuild steps.

## Honest limits

- No app can guarantee 120 FPS in every game. The panel max is 120 Hz.
- Frame generation improves smoothness when the game renders fewer frames than the refresh rate, but it adds latency, heat and battery use, and **may trigger anti-cheat** in some games.
- It cannot fix games that are CPU/GPU-bound at a low frame rate; the HUD's source FPS shows what the game actually renders.
- HyperOS aggressively manages power; joyose/refresh overrides can be dropped by the system. Use the checklist and Reset after gaming.

## Privacy

See [PRIVACY.md](PRIVACY.md). Short version: no analytics, no ads, no accounts, no tracking; network is used only for the user-triggered ping test.

## License

MIT — see [LICENSE](LICENSE).
