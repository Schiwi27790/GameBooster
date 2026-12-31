package com.gamebooster.app.data

import android.os.Parcel
import android.os.Parcelable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// Game modes supported by Android Game Mode API (Android 12+)
enum class GameMode(val apiValue: Int, val label: String) {
    STANDARD(1, "Standard"),
    PERFORMANCE(2, "Performance"),
    BATTERY(3, "Battery Saver"),
    CUSTOM(4, "Custom")
}

// FPS interpolation modes (like GameZ)
enum class InterpolationMode(val multiplier: Float, val label: String, val description: String) {
    OFF(1f, "Off", "Native game FPS only"),
    X2(2f, "2×", "60 → 120 FPS (GameZ style)"),
    X3(3f, "3×", "40 → 120 FPS"),
    X4(4f, "4×", "30 → 120 FPS"),
    CUSTOM(0f, "Custom", "Custom multiplier")
}

/** Resolves the multiplier actually fed to the frame generator. */
fun InterpolationMode.effectiveMultiplier(custom: Float): Float = when (this) {
    InterpolationMode.OFF -> 1f
    InterpolationMode.X2 -> 2f
    InterpolationMode.X3 -> 3f
    InterpolationMode.X4 -> 4f
    InterpolationMode.CUSTOM -> custom.coerceIn(1.5f, 4f)
}

fun formatMultiplier(mult: Float): String =
    if (kotlin.math.abs(mult - mult.toInt()) < 0.01f) {
        mult.toInt().toString()
    } else {
        String.format(java.util.Locale.US, "%.1f", mult)
    }

// Per-game optimization profile
data class GameProfile(
    val packageName: String,
    val label: String,
    val icon: String? = null,
    var targetFps: Int = 120,
    var gameMode: GameMode = GameMode.PERFORMANCE,
    var downscaleFactor: Float = 1.0f,  // 1.0 = native, 0.5 = half res
    var interpolationMode: InterpolationMode = InterpolationMode.OFF,
    var enableThermalThrottle: Boolean = true,
    var enableNetworkOptimization: Boolean = true,
    var enableBackgroundCleanup: Boolean = true,
    var isEnabled: Boolean = true
) : Parcelable {
    constructor(parcel: Parcel) : this(
        packageName = parcel.readString() ?: "",
        label = parcel.readString() ?: "",
        icon = parcel.readString(),
        targetFps = parcel.readInt(),
        gameMode = GameMode.valueOf(parcel.readString() ?: "PERFORMANCE"),
        downscaleFactor = parcel.readFloat(),
        interpolationMode = InterpolationMode.valueOf(parcel.readString() ?: "OFF"),
        enableThermalThrottle = parcel.readInt() == 1,
        enableNetworkOptimization = parcel.readInt() == 1,
        enableBackgroundCleanup = parcel.readInt() == 1,
        isEnabled = parcel.readInt() == 1
    )

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeString(packageName)
        parcel.writeString(label)
        parcel.writeString(icon)
        parcel.writeInt(targetFps)
        parcel.writeString(gameMode.name)
        parcel.writeFloat(downscaleFactor)
        parcel.writeString(interpolationMode.name)
        parcel.writeInt(if (enableThermalThrottle) 1 else 0)
        parcel.writeInt(if (enableNetworkOptimization) 1 else 0)
        parcel.writeInt(if (enableBackgroundCleanup) 1 else 0)
        parcel.writeInt(if (isEnabled) 1 else 0)
    }

    override fun describeContents(): Int = 0

    companion object {
        @JvmField
        val CREATOR: Parcelable.Creator<GameProfile> = object : Parcelable.Creator<GameProfile> {
            override fun createFromParcel(parcel: Parcel): GameProfile = GameProfile(parcel)
            override fun newArray(size: Int): Array<GameProfile?> = arrayOfNulls(size)
        }
    }
}

// Real-time metrics for HUD
data class GameMetrics(
    val currentFps: Float = 0f,
    val frameTimeMs: Float = 0f,
    val gpuUtilization: Float = 0f,
    val cpuUtilization: Float = 0f,
    val temperatureC: Float = 0f,
    val powerMw: Float = 0f,
    val pingMs: Int = 0,
    val jitterMs: Int = 0,
    val droppedFrames: Int = 0,
    val interpolatedFrames: Int = 0
)

// Shizuku shell command result
data class ShellResult(
    val exitCode: Int,
    val output: String,
    val error: String
)

// App-wide state
data class BoosterState(
    var shizukuReady: Boolean = false,
    var shizukuVersion: String = "—",
    var activeProfile: GameProfile? = null,
    var isBoostActive: Boolean = false,
    var currentMetrics: GameMetrics = GameMetrics(),
    var lastError: String? = null
)