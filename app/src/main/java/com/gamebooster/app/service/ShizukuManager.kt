package com.gamebooster.app.service

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.gamebooster.app.data.ShellResult
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Runs shell commands with the ADB/shell identity (uid 2000) through Shizuku.
 * No root required. All heavy work happens on Dispatchers.IO.
 */
class ShizukuManager(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())

    private val statePrefs = context.getSharedPreferences("gamebooster_tuning_state", Context.MODE_PRIVATE)

    private fun appendLog(msg: String) {
        android.util.Log.d("ShizukuManager", msg)
    }

    /**
     * Game package currently overridden through the HyperOS joyose broadcast.
     * Persisted so a reset after an app/process restart can still release the
     * override that was applied earlier.
     */
    private var hyperOsActiveGamePkg: String
        get() = statePrefs.getString(KEY_JOYOSE_PKG, "") ?: ""
        set(value) {
            statePrefs.edit().putString(KEY_JOYOSE_PKG, value).apply()
        }

    private var binderReceivedListener: Shizuku.OnBinderReceivedListener? = null
    private var binderDeadListener: Shizuku.OnBinderDeadListener? = null
    private var permissionListener: Shizuku.OnRequestPermissionResultListener? = null

    var lastPermissionRequestError: String? = null
        private set

    private val newProcessMethod by lazy {
        Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        ).apply { isAccessible = true }
    }

    fun isBinderAlive(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun hasPermission(): Boolean = try {
        isBinderAlive() && Shizuku.checkSelfPermission() == 0
    } catch (_: Throwable) {
        false
    }

    fun requestPermission() {
        lastPermissionRequestError = null
        try {
            if (!isBinderAlive()) {
                lastPermissionRequestError = "binder offline"
                return
            }
            Shizuku.requestPermission(REQUEST_CODE)
        } catch (t: Throwable) {
            lastPermissionRequestError = "${t.javaClass.simpleName}: ${t.message}"
            appendLog("requestPermission failed: $lastPermissionRequestError")
        }
    }

    fun registerListeners(
        onReady: () -> Unit,
        onDead: () -> Unit,
        onPermissionResult: (Boolean) -> Unit
    ) {
        unregisterListeners()

        binderReceivedListener = Shizuku.OnBinderReceivedListener {
            mainHandler.post { onReady() }
        }
        binderDeadListener = Shizuku.OnBinderDeadListener {
            mainHandler.post { onDead() }
        }
        permissionListener = Shizuku.OnRequestPermissionResultListener { code, result ->
            if (code == REQUEST_CODE) {
                mainHandler.post { onPermissionResult(result == 0) }
            }
        }
        try {
            Shizuku.addBinderReceivedListener(binderReceivedListener!!)
            Shizuku.addBinderDeadListener(binderDeadListener!!)
            Shizuku.addRequestPermissionResultListener(permissionListener!!)
        } catch (_: Throwable) {
        }
    }

    fun unregisterListeners() {
        try {
            binderReceivedListener?.let { Shizuku.removeBinderReceivedListener(it) }
            binderDeadListener?.let { Shizuku.removeBinderDeadListener(it) }
            permissionListener?.let { Shizuku.removeRequestPermissionResultListener(it) }
        } catch (_: Throwable) {
        }
        binderReceivedListener = null
        binderDeadListener = null
        permissionListener = null
    }

    fun version(): String = try {
        if (isBinderAlive()) "v${Shizuku.getVersion()}" else "—"
    } catch (_: Throwable) {
        "—"
    }

    fun uid(): Int = try {
        if (isBinderAlive()) Shizuku.getUid() else -1
    } catch (_: Throwable) {
        -1
    }

    // ---- Diagnostics ----

    fun installedVersion(): String {
        return try {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(SHIZUKU_PKG, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(SHIZUKU_PKG, 0)
            }
            "${info.versionName} (${info.longVersionCode})"
        } catch (t: Throwable) {
            "not found (${t.javaClass.simpleName})"
        }
    }

    fun binderDiagnostic(): String = try {
        "pingBinder=${Shizuku.pingBinder()}"
    } catch (t: Throwable) {
        "pingBinder threw ${t.javaClass.simpleName}: ${t.message}"
    }

    fun permissionDiagnostic(): String = try {
        val code = Shizuku.checkSelfPermission()
        "checkSelfPermission=$code (${if (code == 0) "GRANTED" else "DENIED"})"
    } catch (t: Throwable) {
        "checkSelfPermission threw ${t.javaClass.simpleName}: ${t.message}"
    }

    fun apiDiagnostic(): String {
        if (!isBinderAlive()) return "binder offline"
        val v = try {
            "getVersion=${Shizuku.getVersion()}"
        } catch (t: Throwable) {
            "getVersion threw ${t.javaClass.simpleName}: ${t.message}"
        }
        val u = try {
            "getUid=${Shizuku.getUid()}"
        } catch (t: Throwable) {
            "getUid threw ${t.javaClass.simpleName}: ${t.message}"
        }
        return "$v $u"
    }

    /**
     * Reads the provider entry actually merged into our installed APK, so a
     * wrong authority/permission is visible without adb or aapt.
     */
    fun providerDiagnostic(): String {
        return try {
            val pm = context.packageManager
            val expected = "${context.packageName}.shizuku"
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PROVIDERS.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS)
            }
            val provider = info.providers?.firstOrNull { it.authority == expected }
            if (provider == null) {
                val found = info.providers?.joinToString(",") { it.authority ?: "?" } ?: "none"
                "expected=$expected missing; declared=$found"
            } else {
                "authority=${provider.authority} exported=${provider.exported} " +
                    "readPermission=${provider.readPermission ?: "none"} " +
                    "writePermission=${provider.writePermission ?: "none"} " +
                    "multiprocess=${provider.multiprocess}"
            }
        } catch (t: Throwable) {
            "provider lookup threw ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    /** Runs a simple shell probe through Shizuku, bypassing permission gating. */
    fun shellTest(): ShellResult =
        exec("echo shell_ok; id; getprop ro.build.version.release", timeoutSec = 8)

    /** Runs a second shell probe with raw output for diagnostics. */
    fun directShell(): ShellResult =
        exec("echo direct_ok; id; settings get system peak_refresh_rate", timeoutSec = 8)

    /**
     * Execute one shell command through Shizuku.
     * Blocks; call from Dispatchers.IO.
     */
    fun exec(command: String, timeoutSec: Long = 12): ShellResult {
        appendLog("exec: $command")
        // Don't return early on permission check - try anyway for diagnostics
        return try {
            val process = try {
                newProcessMethod.invoke(
                    null,
                    arrayOf("sh", "-c", command),
                    null,
                    null
                ) as? Process
            } catch (e: java.lang.reflect.InvocationTargetException) {
                val cause = e.cause?.message ?: e.cause?.javaClass?.simpleName ?: "InvocationTargetException"
                appendLog("exec: newProcess InvocationTargetException: $cause")
                return ShellResult(-1, "", "newProcess InvocationTargetException: $cause")
            } catch (e: Throwable) {
                appendLog("exec: newProcess reflection error: ${e.javaClass.simpleName}: ${e.message}")
                return ShellResult(-1, "", "newProcess reflection error: ${e.javaClass.simpleName}: ${e.message}")
            }
            process ?: return ShellResult(-1, "", "newProcess returned null")

            val out = StringBuilder()
            val err = StringBuilder()

            // Read streams on helper threads so a full pipe never deadlocks.
            val outReader = Thread {
                try {
                    process.inputStream?.let { input ->
                        BufferedReader(InputStreamReader(input)).use { r ->
                            r.forEachLine { out.append(it).append('\n') }
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            val errReader = Thread {
                try {
                    process.errorStream?.let { input ->
                        BufferedReader(InputStreamReader(input)).use { r ->
                            r.forEachLine { err.append(it).append('\n') }
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            outReader.start()
            errReader.start()

            // Wait with the BLOCKING waitFor() on a helper thread and our own
            // timeout. Shizuku's remote process only implements waitFor(); the
            // java.lang.Process waitFor(timeout, unit) default polls
            // exitValue() across the binder, which throws for a still-running
            // child — that failed every command within milliseconds and killed
            // the child before it could produce any output.
            var finished = false
            var waitError: String? = null
            val waitExecutor = Executors.newSingleThreadExecutor()
            try {
                val future = waitExecutor.submit(Callable { process.waitFor() })
                try {
                    future.get(timeoutSec, TimeUnit.SECONDS)
                    finished = true
                } catch (e: TimeoutException) {
                    // keep default timeout handling below
                } catch (e: ExecutionException) {
                    waitError = e.cause?.let { "${it.javaClass.simpleName}: ${it.message}" }
                        ?: "waitFor failed"
                } catch (e: InterruptedException) {
                    waitError = "interrupted"
                }
            } finally {
                waitExecutor.shutdownNow()
            }
            if (!finished) {
                try { process.destroy() } catch (_: Throwable) {}
            }
            try { outReader.join(1000) } catch (_: Throwable) {}
            try { errReader.join(1000) } catch (_: Throwable) {}
            val code = try {
                if (finished) process.exitValue() else if (waitError != null) -3 else -2
            } catch (_: Throwable) {
                -2
            }
            if (!finished && err.isBlank()) {
                err.append(waitError ?: "timed out after ${timeoutSec}s (remote process destroyed)")
            }
            ShellResult(code, out.toString(), err.toString())
        } catch (t: Throwable) {
            ShellResult(-1, "", t.message ?: t.javaClass.simpleName)
        }
    }

    // ---- High level commands ----

    /**
     * Applies an Android Game Mode / intervention config via AOSP `cmd game`.
     *
     * AOSP syntax (android-34 GameManagerShellCommand):
     *   cmd game mode <1|2|3|4> <PKG>
     *   cmd game set [--mode <1..4>] [--fps <30|36|40|45|48|60|72|90|120|144|disable>]
     *                [--downscale <0.3..0.9|disable>] <PKG>
     * Options must come BEFORE the package name. `cmd game mode` does not accept
     * --fps / --downscale, so use `cmd game set` whenever either is present.
     */
    suspend fun setGameMode(pkg: String, mode: Int, fps: Int? = null, downscale: Float? = null): ShellResult {
        val safeMode = mode.coerceIn(1, 4)
        if (fps == null && downscale == null) {
            return exec("cmd game mode $safeMode $pkg")
        }
        val cmd = buildString {
            append("cmd game set --mode ").append(safeMode)
            if (fps != null) {
                append(" --fps ")
                append(if (fps in VALID_FPS) fps.toString() else "disable")
            }
            if (downscale != null) {
                append(" --downscale ")
                if (downscale <= 0f) {
                    append("disable")
                } else {
                    append(String.format(java.util.Locale.US, "%.2f", downscale.coerceIn(0.3f, 0.9f)))
                }
            }
            append(' ').append(pkg)
        }
        return exec(cmd)
    }

    suspend fun resetGameMode(pkg: String): ShellResult = exec("cmd game reset $pkg")

    suspend fun listModes(pkg: String): ShellResult = exec("cmd game list-modes $pkg")

    suspend fun listConfigs(pkg: String): ShellResult = exec("cmd game list-configs $pkg")

    suspend fun pingHost(host: String, count: Int = 4): ShellResult = exec("ping -c $count -W 2 $host")

    suspend fun setPeakRefreshRate(rate: Int): ShellResult = exec(
        "settings put system peak_refresh_rate $rate; " +
            "echo \"peak=\$(settings get system peak_refresh_rate)\"; " +
            "echo \"min=\$(settings get system min_refresh_rate)\"; " +
            "echo \"user=\$(settings get system user_refresh_rate)\""
    )

    suspend fun setMinRefreshRate(rate: Int): ShellResult = exec(
        "settings put system min_refresh_rate $rate; " +
            "echo \"peak=\$(settings get system peak_refresh_rate)\"; " +
            "echo \"min=\$(settings get system min_refresh_rate)\"; " +
            "echo \"user=\$(settings get system user_refresh_rate)\""
    )

    /**
     * Force a constant refresh rate. Writes every key HyperOS/MIUI reads:
     * system peak/min/user + secure user/miui refresh rate. HyperOS expects
     * plain integer strings ("120", not "120.0"), then reads them all back.
     */
    suspend fun setRefreshRate(rate: Int): ShellResult = exec(
        "settings put system peak_refresh_rate $rate; " +
            "settings put system min_refresh_rate $rate; " +
            "settings put system user_refresh_rate $rate; " +
            "settings put secure user_refresh_rate $rate; " +
            "settings put secure miui_refresh_rate $rate; " +
            "echo \"peak=\$(settings get system peak_refresh_rate)\"; " +
            "echo \"min=\$(settings get system min_refresh_rate)\"; " +
            "echo \"user=\$(settings get system user_refresh_rate)\"; " +
            "echo \"user_sec=\$(settings get secure user_refresh_rate)\"; " +
            "echo \"miui=\$(settings get secure miui_refresh_rate)\""
    )

    suspend fun getRefreshRateSettings(): ShellResult = exec(
        "echo \"peak=\$(settings get system peak_refresh_rate)\"; " +
            "echo \"min=\$(settings get system min_refresh_rate)\"; " +
            "echo \"user=\$(settings get system user_refresh_rate)\"; " +
            "echo \"user_sec=\$(settings get secure user_refresh_rate)\"; " +
            "echo \"miui=\$(settings get secure miui_refresh_rate)\"; " +
            "echo \"obscuring=\$(settings get global maximum_obscuring_opacity_for_touch)\""
    )

    /**
     * Mirrors GameZ's buildSafeRefreshResetCommands: deletes every HyperOS
     * refresh-lock key, clears the touch-obscuring cap and the user-preferred
     * display mode, then reads the keys back.
     */
    suspend fun resetRefreshRate(): ShellResult = exec(
        "settings delete system min_refresh_rate; " +
            "settings delete system peak_refresh_rate; " +
            "settings delete system user_refresh_rate; " +
            "settings delete secure user_refresh_rate; " +
            "settings delete secure miui_refresh_rate; " +
            "settings delete global maximum_obscuring_opacity_for_touch; " +
            "cmd display clear-user-preferred-display-mode 0; " +
            "echo \"clear_mode_exit=\$?\"; " +
            "echo \"peak=\$(settings get system peak_refresh_rate)\"; " +
            "echo \"min=\$(settings get system min_refresh_rate)\"; " +
            "echo \"user=\$(settings get system user_refresh_rate)\"; " +
            "echo \"user_sec=\$(settings get secure user_refresh_rate)\"; " +
            "echo \"miui=\$(settings get secure miui_refresh_rate)\""
    )

    /**
     * Reads the real active display mode the same way GameZ's activeModeHz
     * does: `cmd display get-active-mode 0` first, then a `dumpsys display`
     * fallback chain. Returns rounded Hz or null when nothing parses.
     */
    suspend fun activeModeHz(): Int? {
        val active = exec("cmd display get-active-mode 0")
        parseActiveModeHz(active.output)?.let { return it }
        val dumpsys = exec("dumpsys display")
        return parseDumpsysDisplayHz(dumpsys.output)
    }

    /** One-line snapshot of stored refresh keys + the actual active mode. */
    suspend fun refreshReadback(): String {
        val settings = getRefreshRateSettings()
        val hz = activeModeHz()
        val keys = settings.output.trim().lines()
            .filter { it.isNotBlank() }
            .joinToString(" ")
        val mode = hz?.let { "${it}Hz" } ?: "unknown"
        return if (keys.isEmpty()) "active=$mode" else "active=$mode $keys"
    }

    /**
     * Xiaomi/HyperOS game refresh override (joyose/powerkeeper), mirroring
     * GameZ's applyHyperOsGameRefreshRate: 0 releases the tracked game package
     * (plus our own package when different); rate > 0 overrides the game
     * package and also our own package so HyperOS keeps the rate while the
     * frame-gen overlay is visible.
     */
    suspend fun setXiaomiGameRefresh(pkg: String?, rate: Int): ShellResult {
        if (rate <= 0) {
            val tracked = hyperOsActiveGamePkg
            if (tracked.isEmpty()) {
                return ShellResult(0, "joyose: nothing to release", "")
            }
            val cmd = if (tracked != APP_PACKAGE) {
                "${joyoseBroadcast(tracked, 0)}; ${joyoseBroadcast(APP_PACKAGE, 0)}"
            } else {
                joyoseBroadcast(tracked, 0)
            }
            hyperOsActiveGamePkg = ""
            return exec("$cmd; echo \"joyose_released=$tracked\"")
        }
        val safePkg = pkg?.takeIf { PKG_REGEX.matches(it) }
            ?: return ShellResult(-1, "", "joyose: no valid active game package")
        val safeRate = rate.coerceIn(24, 240)
        hyperOsActiveGamePkg = safePkg
        val cmd = if (safePkg == APP_PACKAGE) {
            joyoseBroadcast(safePkg, safeRate)
        } else {
            "${joyoseBroadcast(safePkg, safeRate)}; ${joyoseBroadcast(APP_PACKAGE, safeRate)}"
        }
        return exec("$cmd; echo \"joyose_target=$safePkg@${safeRate}Hz\"")
    }

    private fun joyoseBroadcast(pkg: String, hz: Int): String =
        "cmd activity broadcast -a com.xiaomi.joyose.OVERRIDE_GAME_FRESHRATE " +
            "--es override_pkg_name $pkg --ei override_freshrate $hz -p com.miui.powerkeeper"

    /**
     * Lets touches pass through the frame-gen overlay on HyperOS, which blocks
     * touches when an overlay is more opaque than the obscuring-opacity cap.
     * Deleting the key restores the system default.
     */
    suspend fun setOverlayTouchPassThrough(enabled: Boolean): ShellResult =
        if (enabled) {
            exec(
                "settings put global maximum_obscuring_opacity_for_touch 1.0; " +
                    "echo \"obscuring=\$(settings get global maximum_obscuring_opacity_for_touch)\""
            )
        } else {
            exec(
                "settings delete global maximum_obscuring_opacity_for_touch; " +
                    "echo \"obscuring=\$(settings get global maximum_obscuring_opacity_for_touch)\""
            )
        }

    /**
     * Grants the app ops GameZ applies for its own overlay/capture app:
     * PROJECT_MEDIA, ACCESS_RESTRICTED_SETTINGS, SYSTEM_ALERT_WINDOW and
     * GET_USAGE_STATS.
     */
    suspend fun applyOverlayPermissions(pkg: String = APP_PACKAGE): ShellResult {
        if (!PKG_REGEX.matches(pkg)) return ShellResult(-1, "", "invalid package")
        val commands = listOf(
            "cmd appops set $pkg PROJECT_MEDIA allow",
            "cmd appops set --uid $pkg ACCESS_RESTRICTED_SETTINGS allow",
            "cmd appops set $pkg ACCESS_RESTRICTED_SETTINGS allow",
            "cmd appops set --uid $pkg SYSTEM_ALERT_WINDOW allow",
            "cmd appops set $pkg SYSTEM_ALERT_WINDOW allow",
            "cmd appops set --uid $pkg GET_USAGE_STATS allow",
            "cmd appops set $pkg GET_USAGE_STATS allow"
        )
        val script = buildString {
            append("fail=0; ")
            commands.forEach { append("$it || { fail=\$((fail+1)); echo \"appops_failed=$it\"; }; ") }
            append("cmd appops write-settings || fail=\$((fail+1)); ")
            append("echo \"appops_fail=\$fail\"; exit \$fail")
        }
        return exec(script)
    }

    suspend fun killBackground(): ShellResult = exec("am kill-all")

    /**
     * Toggles AOSP's fixed-performance mode (sustained peak clocks, disables
     * thermal-driven performance drop on supported devices). Shell may be
     * denied DEVICE_POWER on some OEM builds — the caller logs the result.
     */
    suspend fun setFixedPerformance(enabled: Boolean): ShellResult =
        exec("cmd power set-fixed-performance-mode-enabled $enabled")

    /** Sets all three system animation scales (window/transition/animator) to [scale]. */
    suspend fun setAnimationScales(scale: Float): ShellResult {
        val v = String.format(java.util.Locale.US, "%.1f", scale.coerceIn(0f, 2f))
        return exec(
            "settings put global window_animation_scale $v; " +
                "settings put global transition_animation_scale $v; " +
                "settings put global animator_duration_scale $v; " +
                "echo \"window=\$(settings get global window_animation_scale) " +
                "transition=\$(settings get global transition_animation_scale) " +
                "animator=\$(settings get global animator_duration_scale)\""
        )
    }

    companion object {
        const val REQUEST_CODE = 4242
        const val APP_PACKAGE = "com.gamebooster.app"
        const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
        const val PREFS_NAME = "gamebooster_tuning_state"
        const val KEY_JOYOSE_PKG = "joyose_pkg"
        private val VALID_FPS = setOf(30, 36, 40, 45, 48, 60, 72, 90, 120, 144)
        private val PKG_REGEX = Regex("^[A-Za-z0-9_][A-Za-z0-9._]*$")

        private val ACTIVE_MODE_REGEX =
            Regex("Resolution:\\s*(\\d+)x(\\d+),\\s*Refresh Rate:\\s*([0-9.]+)")
        private val RENDER_FRAME_RATE_REGEX = Regex("renderFrameRate ([0-9.]+)")
        private val ACTIVE_MODE_ID_REGEX = Regex("mActiveModeId=(\\d+)")
        private val ACTIVE_SF_DISPLAY_MODE_REGEX =
            Regex("mActiveSfDisplayMode=DisplayMode\\{[^}]*?peakRefreshRate=([0-9.]+)")
        private val DISPLAY_INFO_FPS_REGEX = Regex("DisplayInfo\\{[^}]*?\\bfps\\s+([0-9.]+)")
        private val REFRESH_RATE_REGEX = Regex("refreshRate=([0-9.]+)")

        private fun parseActiveModeHz(output: String): Int? {
            val m = ACTIVE_MODE_REGEX.find(output) ?: return null
            val hz = m.groupValues[3].toFloatOrNull() ?: return null
            return if (hz >= 24f) Math.rint(hz.toDouble()).toInt() else null
        }

        private fun parseDumpsysDisplayHz(out: String): Int? {
            RENDER_FRAME_RATE_REGEX.find(out)?.groupValues?.get(1)?.toFloatOrNull()?.let {
                if (it >= 24f) return Math.rint(it.toDouble()).toInt()
            }
            ACTIVE_MODE_ID_REGEX.find(out)?.groupValues?.get(1)?.let { id ->
                val rec = Regex("DisplayModeRecord\\{mMode=\\{id=$id,[^}]*?fps=([0-9.]+)").find(out)
                rec?.groupValues?.get(1)?.toFloatOrNull()?.let {
                    return Math.rint(it.toDouble()).toInt()
                }
            }
            val rest = listOf(
                ACTIVE_SF_DISPLAY_MODE_REGEX,
                DISPLAY_INFO_FPS_REGEX,
                REFRESH_RATE_REGEX
            )
            for (rx in rest) {
                rx.find(out)?.groupValues?.get(1)?.toFloatOrNull()?.let {
                    if (it >= 24f) return Math.rint(it.toDouble()).toInt()
                }
            }
            return null
        }
    }
}
