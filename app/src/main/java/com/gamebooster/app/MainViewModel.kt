package com.gamebooster.app

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.gamebooster.app.data.AppPrefs
import com.gamebooster.app.data.AppSettings
import com.gamebooster.app.data.DeviceSnapshot
import com.gamebooster.app.data.GameMode
import com.gamebooster.app.data.GameProfile
import com.gamebooster.app.data.GameRepository
import com.gamebooster.app.data.InstalledApp
import com.gamebooster.app.data.InterpolationMode
import com.gamebooster.app.data.ShellResult
import com.gamebooster.app.data.SystemMonitor
import com.gamebooster.app.data.effectiveMultiplier
import com.gamebooster.app.data.formatMultiplier
import com.gamebooster.app.framegen.NativeFrameGen
import com.gamebooster.app.service.FrameGenService
import com.gamebooster.app.service.FrameGenState
import com.gamebooster.app.service.ShizukuManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

data class UiState(
    val shizukuInstalled: Boolean = false,
    val shizukuBinderAlive: Boolean = false,
    val shizukuGranted: Boolean = false,
    val shizukuVersion: String = "—",
    val shizukuUid: Int = -1,
    val settings: AppSettings = AppSettings(),
    val profiles: List<GameProfile> = emptyList(),
    val apps: List<InstalledApp> = emptyList(),
    val device: DeviceSnapshot = DeviceSnapshot(),
    val activePackage: String? = null,
    val activeLabel: String = "",
    val boostActive: Boolean = false,
    val pingText: String = "Not tested",
    val log: List<String> = emptyList(),
    val busy: Boolean = false,
    val frameGenRunning: Boolean = false,
    val frameGenStatus: String = "Stopped",
    val frameGenSourceFps: Int = 0,
    val frameGenOutputFps: Int = 0,
    val frameGenGenerated: Long = 0L,
    val frameGenError: String? = null,
    val frameGenVersion: String = "not loaded",
    val frameGenMultiplier: Float = 2f,
    val preset120Active: Boolean = false,
    val shizukuInstalledVersion: String = "—",
    val shizukuApiDiag: String = "—",
    val shizukuBinderDiag: String = "—",
    val shizukuPermissionDiag: String = "—",
    val shizukuProviderDiag: String = "—",
    val shizukuPermissionError: String? = null,
    val shellTestResult: String? = null,
    val directShellResult: String? = null,
    val diagnosticReport: String = "",
    val diagnosticBusy: Boolean = false
)

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val appContext = app.applicationContext
    private val prefs = AppPrefs(appContext)
    val shizuku = ShizukuManager(appContext)
    private val tuningPrefs = appContext.getSharedPreferences(ShizukuManager.PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(
        UiState(
            preset120Active = tuningPrefs.getBoolean(KEY_PRESET_ACTIVE, false)
        )
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    init {
        // Probe the native library at startup so the Frame Gen tab shows the
        // real engine version instead of "not loaded" before the first run.
        FrameGenState.engineVersion.value = nativeLibraryVersion()

        shizuku.registerListeners(
            onReady = {
                refreshShizuku(requestIfMissing = true)
                appendLog("Shizuku binder connected")
            },
            onDead = {
                _state.update {
                    it.copy(
                        shizukuBinderAlive = false,
                        shizukuGranted = false,
                        shizukuVersion = "—",
                        shizukuUid = -1
                    )
                }
                appendLog("Shizuku binder disconnected")
            },
            onPermissionResult = { granted ->
                appendLog(if (granted) "Shizuku permission granted" else "Shizuku permission denied")
                refreshShizuku(requestIfMissing = false)
            }
        )

        viewModelScope.launch {
            prefs.settings.collect { s ->
                val before = _state.value.settings
                _state.update { it.copy(settings = s) }
                if (before.showAllApps != s.showAllApps && _state.value.apps.isNotEmpty()) {
                    reloadApps()
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            val loaded = prefs.loadProfiles()
            withContext(Dispatchers.Main) {
                _state.update { it.copy(profiles = loaded) }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            refreshShizuku(requestIfMissing = true)
            reloadApps()
            _state.update {
                it.copy(
                    device = SystemMonitor.snapshot(appContext),
                    shizukuInstalled = isShizukuInstalled()
                )
            }
            while (isActive) {
                delay(1000)
                val snap = SystemMonitor.snapshot(appContext)
                withContext(Dispatchers.Main) {
                    _state.update { it.copy(device = snap) }
                }
            }
        }
        viewModelScope.launch {
            FrameGenState.running.collect { r -> _state.update { it.copy(frameGenRunning = r) } }
        }
        viewModelScope.launch {
            FrameGenState.status.collect { s -> _state.update { it.copy(frameGenStatus = s) } }
        }
        viewModelScope.launch {
            FrameGenState.sourceFps.collect { v -> _state.update { it.copy(frameGenSourceFps = v) } }
        }
        viewModelScope.launch {
            FrameGenState.outputFps.collect { v -> _state.update { it.copy(frameGenOutputFps = v) } }
        }
        viewModelScope.launch {
            FrameGenState.presentedFrames.collect { v -> _state.update { it.copy(frameGenGenerated = v) } }
        }
        viewModelScope.launch {
            FrameGenState.error.collect { v -> _state.update { it.copy(frameGenError = v) } }
        }
        viewModelScope.launch {
            FrameGenState.engineVersion.collect { v -> _state.update { it.copy(frameGenVersion = v) } }
        }
        viewModelScope.launch {
            FrameGenState.multiplier.collect { v -> _state.update { it.copy(frameGenMultiplier = v) } }
        }
    }

    private fun isShizukuInstalled(): Boolean {
        return try {
            val pm = appContext.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(SHIZUKU_PKG, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(SHIZUKU_PKG, 0)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun refreshShizuku(requestIfMissing: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val installed = isShizukuInstalled()
            val alive = shizuku.isBinderAlive()
            val granted = alive && shizuku.hasPermission()
            val version = if (alive) shizuku.version() else "—"
            val uid = if (alive) shizuku.uid() else -1
            val installedVersion = shizuku.installedVersion()
            val binderDiag = shizuku.binderDiagnostic()
            val permissionDiag = shizuku.permissionDiagnostic()
            val apiDiag = shizuku.apiDiagnostic()
            val providerDiag = shizuku.providerDiagnostic()
            val permissionError = shizuku.lastPermissionRequestError
            withContext(Dispatchers.Main) {
                _state.update {
                    it.copy(
                        shizukuInstalled = installed,
                        shizukuBinderAlive = alive,
                        shizukuGranted = granted,
                        shizukuVersion = version,
                        shizukuUid = uid,
                        shizukuInstalledVersion = installedVersion,
                        shizukuBinderDiag = binderDiag,
                        shizukuPermissionDiag = permissionDiag,
                        shizukuApiDiag = apiDiag,
                        shizukuProviderDiag = providerDiag,
                        shizukuPermissionError = permissionError
                    )
                }
            }
            if (alive && !granted && requestIfMissing) {
                withContext(Dispatchers.Main) {
                    shizuku.requestPermission()
                    _state.update { it.copy(shizukuPermissionError = shizuku.lastPermissionRequestError) }
                }
            }
        }
    }

    fun requestShizukuPermission() {
        refreshShizuku(requestIfMissing = true)
    }

    // ---- Shizuku diagnostics ----

    private fun formatShellResult(res: ShellResult): String {
        val out = res.output.trim().ifEmpty { "(empty)" }
        val err = res.error.trim().ifEmpty { "(empty)" }
        return "Exit: ${res.exitCode}\nSTDOUT:\n$out\nSTDERR:\n$err"
    }

    fun runShellTest() {
        _state.update { it.copy(shellTestResult = "Running…", diagnosticBusy = true) }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { shizuku.shellTest() }
            val text = formatShellResult(res)
            _state.update { it.copy(shellTestResult = text, diagnosticBusy = false) }
            val uidLine = res.output.lines().getOrNull(1)?.trim().orEmpty()
            if (res.exitCode == 0) {
                appendLog("Shell test OK${if (uidLine.isNotBlank()) " · $uidLine" else ""}")
            } else {
                val err = res.error.trim().lines().firstOrNull().orEmpty().ifBlank { "no stderr" }
                appendLog("Shell test failed (exit ${res.exitCode}): $err")
            }
            refreshShizuku(requestIfMissing = false)
        }
    }

    fun runDirectShell() {
        _state.update { it.copy(directShellResult = "Running…", diagnosticBusy = true) }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { shizuku.directShell() }
            val text = formatShellResult(res)
            _state.update { it.copy(directShellResult = text, diagnosticBusy = false) }
            val uidLine = res.output.lines().getOrNull(1)?.trim().orEmpty()
            if (res.exitCode == 0) {
                appendLog("Direct shell OK${if (uidLine.isNotBlank()) " · $uidLine" else ""}")
            } else {
                val err = res.error.trim().lines().firstOrNull().orEmpty().ifBlank { "no stderr" }
                appendLog("Direct shell failed (exit ${res.exitCode}): $err")
            }
            refreshShizuku(requestIfMissing = false)
        }
    }

    private fun appVersionLabel(): String {
        return try {
            val pm = appContext.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(appContext.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(appContext.packageName, 0)
            }
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            "${info.versionName} ($code)"
        } catch (t: Throwable) {
            "unknown (${t.javaClass.simpleName})"
        }
    }

    fun generateDiagnostic() {
        _state.update {
            it.copy(
                diagnosticBusy = true,
                shellTestResult = "Running…",
                directShellResult = "Running…"
            )
        }
        viewModelScope.launch {
            val s = _state.value
            val bundle = withContext(Dispatchers.IO) {
                val alive = shizuku.isBinderAlive()
                val installedVersion = shizuku.installedVersion()
                val binderDiag = shizuku.binderDiagnostic()
                val permissionDiag = shizuku.permissionDiagnostic()
                val apiDiag = shizuku.apiDiagnostic()
                val providerDiag = shizuku.providerDiagnostic()
                val permissionError = shizuku.lastPermissionRequestError
                val shellTest = shizuku.shellTest()
                val directShell = shizuku.directShell()
                val refreshReadback = if (alive) {
                    try {
                        shizuku.refreshReadback()
                    } catch (t: Throwable) {
                        "readback threw ${t.javaClass.simpleName}: ${t.message}"
                    }
                } else {
                    "skipped (binder offline)"
                }
                DiagBundle(
                    alive = alive,
                    installedVersion = installedVersion,
                    binderDiag = binderDiag,
                    permissionDiag = permissionDiag,
                    apiDiag = apiDiag,
                    providerDiag = providerDiag,
                    permissionError = permissionError,
                    shellTest = shellTest,
                    directShell = directShell,
                    refreshReadback = refreshReadback
                )
            }
            val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val device = s.device
            val abis = try {
                Build.SUPPORTED_ABIS.joinToString(",")
            } catch (_: Throwable) {
                "unknown"
            }
            val joyose = tuningPrefs.getString(ShizukuManager.KEY_JOYOSE_PKG, "").orEmpty()
            val presetActive = tuningPrefs.getBoolean(KEY_PRESET_ACTIVE, false)
            val presetSideEffects = tuningPrefs.getBoolean(KEY_PRESET_SIDE_EFFECTS, false)
            val report = buildString {
                appendLine("=== GameBooster diagnostic report ===")
                appendLine("Time: $time")
                appendLine("App: ${appContext.packageName} ${appVersionLabel()}")
                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${device.deviceModel})")
                appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                appendLine("ABIs: $abis")
                appendLine(
                    "Display: ${device.refreshRate.toInt()} Hz current · " +
                        "${device.peakRefreshRate.toInt()} Hz peak · modes=${device.supportedRates.joinToString(",")}"
                )
                appendLine(
                    "Battery: ${device.batteryLevel}% ${if (device.charging) "charging" else "discharging"} · " +
                        "${String.format(Locale.US, "%.1f", device.batteryTempC)}°C"
                )
                appendLine(
                    "FrameGen: running=${s.frameGenRunning} status=${s.frameGenStatus} " +
                        "version=${s.frameGenVersion} multiplier=${formatMultiplier(s.frameGenMultiplier)} " +
                        "source=${s.frameGenSourceFps} output=${s.frameGenOutputFps} frames=${s.frameGenGenerated} " +
                        "error=${s.frameGenError ?: "none"}"
                )
                appendLine(
                    "Tuning: boostActive=${s.boostActive} preset120Active=${s.preset120Active} " +
                        "persistedPreset=$presetActive persistedSideEffects=$presetSideEffects " +
                        "activePackage=${s.activePackage ?: "none"} joyosePkg=${joyose.ifEmpty { "none" }}"
                )
                appendLine(
                    "FrameGen settings: targetFps=${s.settings.targetFps} " +
                        "mode=${s.settings.interpolationMode.label} captureLongSide=${s.settings.captureLongSide} " +
                        "hud=${s.settings.hudEnabled} strength=${s.settings.strength}"
                )
                appendLine()
                appendLine("--- Shizuku ---")
                appendLine("Installed app: ${bundle.installedVersion} (pkg found=${s.shizukuInstalled})")
                appendLine("Binder: ${bundle.binderDiag}")
                appendLine("Permission: ${bundle.permissionDiag}")
                appendLine("API: ${bundle.apiDiag}")
                appendLine("API version: ${s.shizukuVersion} · uid=${s.shizukuUid}")
                appendLine("Provider: ${bundle.providerDiag}")
                appendLine("Last permission request error: ${bundle.permissionError ?: "none"}")
                appendLine()
                appendLine("--- Shell test (echo shell_ok; id; getprop ro.build.version.release) ---")
                appendLine(formatShellResult(bundle.shellTest))
                appendLine()
                appendLine("--- Direct shell (echo direct_ok; id; settings get system peak_refresh_rate) ---")
                appendLine(formatShellResult(bundle.directShell))
                appendLine()
                appendLine("--- Refresh rate readback ---")
                appendLine(bundle.refreshReadback)
                appendLine()
                appendLine("--- Recent activity (${s.log.size} entries) ---")
                if (s.log.isEmpty()) appendLine("(none)") else s.log.forEach { appendLine(it) }
            }
            _state.update {
                it.copy(
                    shizukuInstalledVersion = bundle.installedVersion,
                    shizukuBinderDiag = bundle.binderDiag,
                    shizukuPermissionDiag = bundle.permissionDiag,
                    shizukuApiDiag = bundle.apiDiag,
                    shizukuProviderDiag = bundle.providerDiag,
                    shizukuPermissionError = bundle.permissionError,
                    shellTestResult = formatShellResult(bundle.shellTest),
                    directShellResult = formatShellResult(bundle.directShell),
                    diagnosticReport = report,
                    diagnosticBusy = false
                )
            }
            appendLog(
                "Diagnostic generated · shell test exit ${bundle.shellTest.exitCode} · " +
                    "direct shell exit ${bundle.directShell.exitCode} · binder=${bundle.alive}"
            )
            refreshShizuku(requestIfMissing = false)
        }
    }

    private data class DiagBundle(
        val alive: Boolean,
        val installedVersion: String,
        val binderDiag: String,
        val permissionDiag: String,
        val apiDiag: String,
        val providerDiag: String,
        val permissionError: String?,
        val shellTest: ShellResult,
        val directShell: ShellResult,
        val refreshReadback: String
    )

    private data class TuningOutcome(
        val logs: List<String>,
        val primaryOk: Boolean,
        val sideEffectsOk: Boolean = true
    )

    private fun reloadApps() {
        viewModelScope.launch(Dispatchers.IO) {
            val includeAll = _state.value.settings.showAllApps
            val apps = GameRepository.loadLaunchableApps(appContext, includeAll)
            withContext(Dispatchers.Main) {
                _state.update { it.copy(apps = apps) }
            }
        }
    }

    fun refreshApps() = reloadApps()

    // ---- Settings ----

    fun setHudEnabled(v: Boolean) {
        viewModelScope.launch { prefs.setHudEnabled(v) }
    }

    fun setInterpolationMode(mode: InterpolationMode) {
        viewModelScope.launch { prefs.setInterpolationMode(mode) }
    }

    fun setTargetFps(fps: Int) {
        viewModelScope.launch { prefs.setTargetFps(fps) }
    }

    fun setCustomMultiplier(v: Float) {
        viewModelScope.launch { prefs.setCustomMultiplier(v) }
    }

    fun setCaptureLongSide(v: Int) {
        viewModelScope.launch { prefs.setCaptureLongSide(v) }
    }

    fun setStrength(v: Float) {
        viewModelScope.launch { prefs.setStrength(v) }
    }

    fun setShowAllApps(v: Boolean) {
        _state.update { it.copy(settings = it.settings.copy(showAllApps = v)) }
        viewModelScope.launch { prefs.setShowAllApps(v) }
        reloadApps()
    }

    // ---- Profiles ----

    fun profileFor(pkg: String): GameProfile {
        val existing = _state.value.profiles.firstOrNull { it.packageName == pkg }
        if (existing != null) return existing
        val s = _state.value.settings
        return GameProfile(
            packageName = pkg,
            label = GameRepository.labelFor(appContext, pkg),
            targetFps = s.targetFps,
            interpolationMode = InterpolationMode.OFF
        )
    }

    fun saveProfile(profile: GameProfile) {
        val updated = _state.value.profiles.filterNot { it.packageName == profile.packageName } + profile
        _state.update { it.copy(profiles = updated) }
        viewModelScope.launch(Dispatchers.IO) { prefs.saveProfiles(updated) }
    }

    fun deleteProfile(pkg: String) {
        val updated = _state.value.profiles.filterNot { it.packageName == pkg }
        _state.update { it.copy(profiles = updated) }
        viewModelScope.launch(Dispatchers.IO) { prefs.saveProfiles(updated) }
    }

    // ---- Boost / Shizuku actions ----

    fun applyProfile(profile: GameProfile) {
        saveProfile(profile)
        _state.update {
            it.copy(
                activePackage = profile.packageName,
                activeLabel = profile.label,
                busy = true
            )
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                if (!shizuku.hasPermission()) {
                    return@withContext listOf("Shizuku permission not granted — only saved the profile") to false
                }
                val logs = ArrayList<String>()
                val modeRes: ShellResult = shizuku.setGameMode(
                    profile.packageName,
                    profile.gameMode.apiValue,
                    profile.targetFps,
                    profile.downscaleFactor.takeIf { abs(it - 1f) > 0.001f }
                )
                logs.add(describe("Game mode ${profile.gameMode.label}", modeRes))
                val rate = if (profile.targetFps >= 120) 120 else profile.targetFps
                val rr = shizuku.setRefreshRate(rate)
                logs.add(describe("Force refresh ${rate}Hz", rr))
                logs.add(
                    describe(
                        "HyperOS joyose ${profile.packageName}@${rate}Hz",
                        shizuku.setXiaomiGameRefresh(profile.packageName, rate)
                    )
                )
                logs.add(
                    describe(
                        "Overlay touch pass-through",
                        shizuku.setOverlayTouchPassThrough(true)
                    )
                )
                if (rr.exitCode == 0) {
                    logs.add("Refresh readback: ${shizuku.refreshReadback()}")
                }
                if (profile.enableBackgroundCleanup) {
                    logs.add(describe("Background cleanup", shizuku.killBackground()))
                }
                val applied = modeRes.exitCode == 0 || rr.exitCode == 0
                if (!applied) {
                    logs.add(
                        "Profile not applied: shell commands failed " +
                            "(game mode exit ${modeRes.exitCode}, refresh exit ${rr.exitCode})"
                    )
                }
                logs to applied
            }
            result.first.forEach { appendLog(it) }
            val applied = result.second
            _state.update {
                it.copy(busy = false, boostActive = applied)
            }
        }
    }

    fun resetBoost(pkg: String?) {
        val target = pkg ?: _state.value.activePackage
        if (target == null) {
            appendLog("Reset active boost: no active game package to reset")
            return
        }
        val presetEffects = _state.value.preset120Active ||
            tuningPrefs.getBoolean(KEY_PRESET_SIDE_EFFECTS, false)
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                if (!shizuku.hasPermission()) {
                    return@withContext TuningOutcome(
                        listOf("Shizuku permission not granted — reset not attempted"),
                        primaryOk = false
                    )
                }
                val out = ArrayList<String>()
                val gameReset = shizuku.resetGameMode(target)
                out.add(describe("Reset game mode", gameReset))
                out.add(describe("Release HyperOS joyose override", shizuku.setXiaomiGameRefresh(null, 0)))
                val rrReset = shizuku.resetRefreshRate()
                out.add(describe("Reset refresh rate", rrReset))
                out.add("Refresh readback after reset: ${shizuku.refreshReadback()}")
                var sideOk = true
                if (presetEffects) {
                    val touch = shizuku.setOverlayTouchPassThrough(false)
                    out.add(describe("Reset overlay touch pass-through", touch))
                    val perf = shizuku.setFixedPerformance(false)
                    out.add(describe("Reset sustained performance", perf))
                    val anim = shizuku.setAnimationScales(1.0f)
                    out.add(describe("Reset animation scales", anim))
                    sideOk = touch.exitCode == 0 && perf.exitCode == 0 && anim.exitCode == 0
                }
                val primaryOk = gameReset.exitCode == 0 || rrReset.exitCode == 0
                if (!primaryOk) {
                    out.add(
                        "Reset did not complete: primary commands failed " +
                            "(game mode exit ${gameReset.exitCode}, refresh exit ${rrReset.exitCode})"
                    )
                } else if (!sideOk) {
                    out.add("Preset side-effect reset incomplete — preset flag kept")
                }
                TuningOutcome(out, primaryOk, sideOk)
            }
            result.logs.forEach { appendLog(it) }
            if (result.primaryOk) {
                if (result.sideEffectsOk) {
                    tuningPrefs.edit()
                        .putBoolean(KEY_PRESET_ACTIVE, false)
                        .putBoolean(KEY_PRESET_SIDE_EFFECTS, false)
                        .apply()
                }
                _state.update {
                    it.copy(
                        boostActive = false,
                        preset120Active = if (result.sideEffectsOk) false else it.preset120Active
                    )
                }
            }
        }
    }

    // ---- Redmi Turbo 4 Pro 120 FPS preset ----

    fun applyRedmi120Preset() {
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val s = _state.value.settings
            val pkg = _state.value.activePackage
            val result = withContext(Dispatchers.IO) {
                if (!shizuku.hasPermission()) {
                    return@withContext TuningOutcome(
                        listOf("120 FPS mode needs Shizuku permission — grant it first"),
                        primaryOk = false
                    )
                }
                val out = ArrayList<String>()
                val appops = shizuku.applyOverlayPermissions()
                out.add(describe("120 FPS · Overlay/capture appops", appops))
                val rr = shizuku.setRefreshRate(120)
                out.add(describe("120 FPS · Force 120 Hz", rr))
                val joyose = if (pkg != null) {
                    shizuku.setXiaomiGameRefresh(pkg, 120).also {
                        out.add(describe("120 FPS · HyperOS joyose override", it))
                    }
                } else null
                val touch = shizuku.setOverlayTouchPassThrough(true)
                out.add(describe("120 FPS · Overlay touch pass-through", touch))
                out.add("120 FPS · Refresh readback: ${shizuku.refreshReadback()}")
                val perf = shizuku.setFixedPerformance(true)
                out.add(describe("120 FPS · Sustained performance", perf))
                val anim = shizuku.setAnimationScales(0.5f)
                out.add(describe("120 FPS · Animation scales 0.5×", anim))
                val gameMode = if (pkg != null) {
                    shizuku.setGameMode(pkg, GameMode.PERFORMANCE.apiValue, 120, null).also {
                        out.add(describe("120 FPS · Game mode Performance + 120fps", it))
                    }
                } else {
                    out.add("120 FPS · No active game — apply a game profile in Games to attach Game Mode 120fps")
                    null
                }
                out.add(describe("120 FPS · Background cleanup", shizuku.killBackground()))
                val coreOk = rr.exitCode == 0 &&
                    (joyose == null || joyose.exitCode == 0) &&
                    (gameMode == null || gameMode.exitCode == 0)
                var sideOk = true
                if (coreOk) {
                    prefs.setTargetFps(120)
                    if (s.interpolationMode == InterpolationMode.OFF) {
                        prefs.setInterpolationMode(InterpolationMode.X2)
                    }
                    out.add("120 FPS · Frame Gen defaults set to 120 Hz target + 2× (60→120)")
                    val partial = listOf(
                        "appops" to appops.exitCode,
                        "touch" to touch.exitCode,
                        "performance" to perf.exitCode,
                        "animation" to anim.exitCode
                    ).filter { it.second != 0 }
                    if (partial.isNotEmpty()) {
                        sideOk = false
                        out.add(
                            "120 FPS · Partial: side-effect commands failed (" +
                                partial.joinToString(", ") { "${it.first}=${it.second}" } + ")"
                        )
                    }
                } else {
                    out.add(
                        "120 FPS mode not applied: shell commands failed " +
                            "(refresh=${rr.exitCode}, joyose=${joyose?.exitCode ?: "n/a"}, " +
                            "gameMode=${gameMode?.exitCode ?: "n/a"})"
                    )
                }
                TuningOutcome(out, coreOk, sideOk)
            }
            result.logs.forEach { appendLog(it) }
            if (result.primaryOk) {
                tuningPrefs.edit()
                    .putBoolean(KEY_PRESET_ACTIVE, true)
                    .putBoolean(KEY_PRESET_SIDE_EFFECTS, result.sideEffectsOk)
                    .apply()
                _state.update { it.copy(busy = false, preset120Active = true) }
            } else {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun resetRedmi120Preset() {
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val pkg = _state.value.activePackage
            val result = withContext(Dispatchers.IO) {
                if (!shizuku.hasPermission()) {
                    return@withContext TuningOutcome(
                        listOf("120 FPS mode reset needs Shizuku permission"),
                        primaryOk = false
                    )
                }
                val out = ArrayList<String>()
                val gameReset = if (pkg != null) {
                    shizuku.resetGameMode(pkg).also { out.add(describe("Reset game mode", it)) }
                } else null
                out.add(describe("Release HyperOS joyose override", shizuku.setXiaomiGameRefresh(null, 0)))
                val rrReset = shizuku.resetRefreshRate()
                out.add(describe("Reset refresh rate", rrReset))
                out.add("Refresh readback after reset: ${shizuku.refreshReadback()}")
                val touch = shizuku.setOverlayTouchPassThrough(false)
                out.add(describe("Reset overlay touch pass-through", touch))
                val perf = shizuku.setFixedPerformance(false)
                out.add(describe("Reset sustained performance", perf))
                val anim = shizuku.setAnimationScales(1.0f)
                out.add(describe("Reset animation scales", anim))
                val primaryOk = rrReset.exitCode == 0 || (gameReset != null && gameReset.exitCode == 0)
                val sideOk = touch.exitCode == 0 && perf.exitCode == 0 && anim.exitCode == 0
                if (!primaryOk) {
                    out.add(
                        "120 FPS reset did not complete: reset commands failed " +
                            "(refresh=${rrReset.exitCode}, gameMode=${gameReset?.exitCode ?: "n/a"})"
                    )
                } else if (!sideOk) {
                    out.add(
                        "120 FPS reset partially completed: side-effect resets failed " +
                            "(touch=${touch.exitCode}, perf=${perf.exitCode}, anim=${anim.exitCode})"
                    )
                }
                TuningOutcome(out, primaryOk, sideOk)
            }
            result.logs.forEach { appendLog(it) }
            if (result.primaryOk) {
                if (result.sideEffectsOk) {
                    tuningPrefs.edit()
                        .putBoolean(KEY_PRESET_ACTIVE, false)
                        .putBoolean(KEY_PRESET_SIDE_EFFECTS, false)
                        .apply()
                }
                _state.update {
                    it.copy(
                        busy = false,
                        boostActive = false,
                        preset120Active = if (result.sideEffectsOk) false else it.preset120Active
                    )
                }
            } else {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun setRefreshRate(rate: Int) {
        viewModelScope.launch {
            val pkg = _state.value.activePackage
            val result = withContext(Dispatchers.IO) {
                if (!shizuku.hasPermission()) {
                    return@withContext Pair(ShellResult(-1, "", "Shizuku permission not granted"), null)
                }
                val res = shizuku.setRefreshRate(rate)
                val joyose = if (pkg != null) shizuku.setXiaomiGameRefresh(pkg, rate) else null
                Pair(res, joyose)
            }
            val res = result.first
            appendLog(describe("Force refresh ${rate}Hz", res))
            result.second?.let { appendLog(describe("HyperOS joyose $pkg@${rate}Hz", it)) }
            if (res.exitCode == 0) {
                val readback = withContext(Dispatchers.IO) {
                    if (!shizuku.hasPermission()) null else shizuku.refreshReadback()
                }
                if (readback != null) appendLog("Refresh readback: $readback")
            }
        }
    }

    fun resetRefreshRate() {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                if (!shizuku.hasPermission()) {
                    return@withContext Triple(
                        ShellResult(-1, "", "Shizuku permission not granted"),
                        null,
                        ShellResult(-1, "", "Shizuku permission not granted")
                    )
                }
                val res = shizuku.resetRefreshRate()
                val joyose = shizuku.setXiaomiGameRefresh(null, 0)
                val readback = shizuku.refreshReadback()
                Triple(res, readback, joyose)
            }
            appendLog(describe("Reset refresh rate", result.first))
            appendLog(describe("Release HyperOS joyose override", result.third))
            result.second?.let { appendLog("Refresh readback after reset: $it") }
        }
    }

    fun cleanBackground() {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                if (!shizuku.hasPermission()) return@withContext ShellResult(-1, "", "Shizuku permission not granted")
                shizuku.killBackground()
            }
            appendLog(describe("Background cleanup", res))
        }
    }

    fun pingTest(host: String = "1.1.1.1") {
        _state.update { it.copy(pingText = "Testing $host…") }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                if (!shizuku.hasPermission()) return@withContext ShellResult(-1, "", "Shizuku permission not granted")
                shizuku.pingHost(host, 4)
            }
            if (res.exitCode == 0) {
                val times = Regex("time=([0-9.]+)").findAll(res.output)
                    .mapNotNull { it.groupValues.getOrNull(1)?.toFloatOrNull() }
                    .toList()
                val text = if (times.isNotEmpty()) {
                    val avg = times.average()
                    val min = times.minOrNull() ?: avg
                    val max = times.maxOrNull() ?: avg
                    val jitter = times.zipWithNext { a, b -> abs(a - b) }.average()
                    String.format(Locale.US, "avg %.1f ms · min %.1f · max %.1f · jitter %.1f", avg, min, max, jitter)
                } else {
                    res.output.lines().firstOrNull { it.isNotBlank() } ?: "No reply"
                }
                _state.update { it.copy(pingText = "$host · $text") }
                appendLog("Ping $host → $text")
            } else {
                val msg = res.error.ifBlank { res.output }.trim().ifBlank { "failed" }
                _state.update { it.copy(pingText = "Failed: $msg") }
                appendLog("Ping failed: $msg")
            }
        }
    }

    fun logManual(message: String) = appendLog(message)

    private fun describe(label: String, res: ShellResult): String {
        return if (res.exitCode == 0) {
            val first = res.output.trim().lines().firstOrNull { it.isNotBlank() }
            if (first != null) "$label: OK ($first)" else "$label: OK"
        } else {
            val msg = res.error.ifBlank { res.output }.trim().replace('\n', ' ').take(140)
            "$label: failed (${res.exitCode}) ${msg.ifBlank { "no details" }}"
        }
    }

    private fun appendLog(message: String) {
        val line = "${timeFormat.format(Date())}  $message"
        _state.update { it.copy(log = (listOf(line) + it.log).take(60)) }
    }

    fun clearLog() {
        _state.update { it.copy(log = emptyList()) }
    }

    // ---- Frame generation ----

    fun startFrameGen(resultCode: Int, resultData: Intent) {
        val s = _state.value.settings
        val mult = s.interpolationMode.effectiveMultiplier(s.customMultiplier)
        // Best effort: unlock HyperOS's obscuring-opacity touch cap so the
        // opaque fullscreen frame-gen overlay doesn't swallow game touches.
        viewModelScope.launch(Dispatchers.IO) {
            if (shizuku.hasPermission()) {
                val res = shizuku.setOverlayTouchPassThrough(true)
                appendLog(describe("Frame Gen · overlay touch pass-through", res))
            } else {
                appendLog(
                    "Frame Gen · overlay touch pass-through not set (Shizuku permission missing) — " +
                        "HyperOS may block game touches while the overlay is up"
                )
            }
        }
        try {
            val intent = FrameGenService.startIntent(
                context = appContext,
                resultCode = resultCode,
                resultData = resultData,
                multiplier = mult,
                strength = s.strength,
                targetFps = s.targetFps,
                hud = s.hudEnabled,
                maxLongSide = s.captureLongSide
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appContext.startForegroundService(intent)
            } else {
                appContext.startService(intent)
            }
            appendLog("Frame gen start requested (${formatMultiplier(mult)}×, target ${s.targetFps} Hz, ${s.captureLongSide}px)")
        } catch (t: Throwable) {
            appendLog("Could not start frame gen: ${t.message}")
        }
    }

    fun stopFrameGen() {
        try {
            appContext.startService(FrameGenService.stopIntent(appContext))
            appendLog("Frame gen stop requested")
        } catch (t: Throwable) {
            appendLog("Could not stop frame gen: ${t.message}")
        }
        // Restore HyperOS's default obscuring-opacity cap.
        viewModelScope.launch(Dispatchers.IO) {
            if (shizuku.hasPermission()) {
                val res = shizuku.setOverlayTouchPassThrough(false)
                appendLog(describe("Frame Gen · overlay touch pass-through reset", res))
            }
        }
    }

    fun nativeLibraryVersion(): String {
        return try {
            NativeFrameGen.nativeVersion() ?: "framegen-vulkan"
        } catch (t: Throwable) {
            "not available (${t.javaClass.simpleName})"
        }
    }

    override fun onCleared() {
        shizuku.unregisterListeners()
        super.onCleared()
    }

    companion object {
        const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
        private const val KEY_PRESET_ACTIVE = "preset120_active"
        private const val KEY_PRESET_SIDE_EFFECTS = "preset_side_effects"
    }
}
