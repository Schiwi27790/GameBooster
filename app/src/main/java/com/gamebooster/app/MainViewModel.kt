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
    val preset120Active: Boolean = false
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
            withContext(Dispatchers.Main) {
                _state.update {
                    it.copy(
                        shizukuInstalled = installed,
                        shizukuBinderAlive = alive,
                        shizukuGranted = granted,
                        shizukuVersion = version,
                        shizukuUid = uid
                    )
                }
            }
            if (alive && !granted && requestIfMissing) {
                withContext(Dispatchers.Main) {
                    shizuku.requestPermission()
                }
            }
        }
    }

    fun requestShizukuPermission() {
        refreshShizuku(requestIfMissing = true)
    }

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
                logs to true
            }
            result.first.forEach { appendLog(it) }
            val applied = result.second
            _state.update {
                it.copy(busy = false, boostActive = if (applied) true else it.boostActive)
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
                    return@withContext listOf("Shizuku permission not granted") to false
                }
                val out = ArrayList<String>()
                out.add(describe("Reset game mode", shizuku.resetGameMode(target)))
                out.add(describe("Release HyperOS joyose override", shizuku.setXiaomiGameRefresh(null, 0)))
                out.add(describe("Reset refresh rate", shizuku.resetRefreshRate()))
                out.add("Refresh readback after reset: ${shizuku.refreshReadback()}")
                if (presetEffects) {
                    out.add(describe("Reset overlay touch pass-through", shizuku.setOverlayTouchPassThrough(false)))
                    out.add(describe("Reset sustained performance", shizuku.setFixedPerformance(false)))
                    out.add(describe("Reset animation scales", shizuku.setAnimationScales(1.0f)))
                }
                out to true
            }
            result.first.forEach { appendLog(it) }
            if (result.second) {
                tuningPrefs.edit()
                    .putBoolean(KEY_PRESET_ACTIVE, false)
                    .putBoolean(KEY_PRESET_SIDE_EFFECTS, false)
                    .apply()
                _state.update {
                    it.copy(boostActive = false, preset120Active = false)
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
                    return@withContext listOf("120 FPS mode needs Shizuku permission — grant it first") to false
                }
                prefs.setTargetFps(120)
                if (s.interpolationMode == InterpolationMode.OFF) {
                    prefs.setInterpolationMode(InterpolationMode.X2)
                }
                val out = ArrayList<String>()
                out.add(
                    describe(
                        "120 FPS · Overlay/capture appops",
                        shizuku.applyOverlayPermissions()
                    )
                )
                val rr = shizuku.setRefreshRate(120)
                out.add(describe("120 FPS · Force 120 Hz", rr))
                if (pkg != null) {
                    out.add(
                        describe(
                            "120 FPS · HyperOS joyose override",
                            shizuku.setXiaomiGameRefresh(pkg, 120)
                        )
                    )
                }
                out.add(
                    describe(
                        "120 FPS · Overlay touch pass-through",
                        shizuku.setOverlayTouchPassThrough(true)
                    )
                )
                out.add("120 FPS · Refresh readback: ${shizuku.refreshReadback()}")
                out.add(describe("120 FPS · Sustained performance", shizuku.setFixedPerformance(true)))
                out.add(describe("120 FPS · Animation scales 0.5×", shizuku.setAnimationScales(0.5f)))
                if (pkg != null) {
                    out.add(
                        describe(
                            "120 FPS · Game mode Performance + 120fps",
                            shizuku.setGameMode(pkg, GameMode.PERFORMANCE.apiValue, 120, null)
                        )
                    )
                } else {
                    out.add("120 FPS · No active game — apply a game profile in Games to attach Game Mode 120fps")
                }
                out.add(describe("120 FPS · Background cleanup", shizuku.killBackground()))
                out.add("120 FPS · Frame Gen defaults set to 120 Hz target + 2× (60→120)")
                out to true
            }
            result.first.forEach { appendLog(it) }
            if (result.second) {
                tuningPrefs.edit()
                    .putBoolean(KEY_PRESET_ACTIVE, true)
                    .putBoolean(KEY_PRESET_SIDE_EFFECTS, true)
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
                    return@withContext listOf("120 FPS mode reset needs Shizuku permission") to false
                }
                val out = ArrayList<String>()
                if (pkg != null) {
                    out.add(describe("Reset game mode", shizuku.resetGameMode(pkg)))
                }
                out.add(describe("Release HyperOS joyose override", shizuku.setXiaomiGameRefresh(null, 0)))
                out.add(describe("Reset refresh rate", shizuku.resetRefreshRate()))
                out.add("Refresh readback after reset: ${shizuku.refreshReadback()}")
                out.add(describe("Reset overlay touch pass-through", shizuku.setOverlayTouchPassThrough(false)))
                out.add(describe("Reset sustained performance", shizuku.setFixedPerformance(false)))
                out.add(describe("Reset animation scales", shizuku.setAnimationScales(1.0f)))
                out to true
            }
            result.first.forEach { appendLog(it) }
            if (result.second) {
                tuningPrefs.edit()
                    .putBoolean(KEY_PRESET_ACTIVE, false)
                    .putBoolean(KEY_PRESET_SIDE_EFFECTS, false)
                    .apply()
                _state.update { it.copy(busy = false, preset120Active = false, boostActive = false) }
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
