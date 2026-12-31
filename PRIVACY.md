# Privacy Policy

GameBooster is an on-device utility.

- **No accounts, no ads, no analytics, no tracking.**
- **No data leaves your device.** The app has no servers and does not upload your screen, usage, or device data.
- **Network:** only used for the explicit ping test you trigger (ICMP ping to the host you choose, default `1.1.1.1`).
- **Screen capture:** Frame Gen uses Android's MediaProjection API. Captured frames are processed locally in memory (Rust/Vulkan) and presented to the overlay; nothing is recorded or stored.
- **Local storage:** settings (target FPS, interpolation mode, profiles, HUD options) and tuning state (whether the 120 FPS preset / joyose override is active) are stored only on your device.
- **Permissions:** Usage Access (to detect the foreground game), Display over other apps (overlay + HUD), and Shizuku (for shell-level tuning commands). Shizuku commands run only when you tap actions in the app.

You can uninstall the app at any time to remove all local data. If you reset the 120 FPS preset before uninstalling, your display/joyose settings are restored.
