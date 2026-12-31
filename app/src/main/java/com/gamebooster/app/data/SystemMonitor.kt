package com.gamebooster.app.data

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.view.Display
import kotlin.math.roundToInt

data class DeviceSnapshot(
    val batteryTempC: Float = 0f,
    val batteryLevel: Int = 0,
    val charging: Boolean = false,
    val memUsedMb: Long = 0,
    val memTotalMb: Long = 0,
    val refreshRate: Float = 0f,
    val peakRefreshRate: Float = 0f,
    val supportedRates: List<Int> = emptyList(),
    val deviceModel: String = ""
)

object SystemMonitor {

    fun battery(context: Context): Triple<Float, Int, Boolean> {
        val intent = try {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Throwable) {
            null
        }
        if (intent == null) return Triple(0f, 0, false)
        val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val pct = if (level >= 0 && scale > 0) (level * 100f / scale).roundToInt() else 0
        return Triple(tempTenths / 10f, pct, charging)
    }

    fun memory(context: Context): Pair<Long, Long> {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return 0L to 0L
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val totalMb = info.totalMem / (1024 * 1024)
        val availMb = info.availMem / (1024 * 1024)
        return (totalMb - availMb) to totalMb
    }

    fun display(context: Context): Display? {
        return try {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            dm?.getDisplay(Display.DEFAULT_DISPLAY)
        } catch (_: Throwable) {
            null
        }
    }

    fun snapshot(context: Context): DeviceSnapshot {
        val (temp, level, charging) = battery(context)
        val (used, total) = memory(context)
        val display = display(context)
        val current = display?.refreshRate ?: 0f
        val modes = try {
            display?.supportedModes?.map { it.refreshRate } ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
        val rates = modes.map { it.roundToInt() }.filter { it >= 30 }.distinct().sorted()
        val peak = rates.maxOrNull()?.toFloat() ?: current
        return DeviceSnapshot(
            batteryTempC = temp,
            batteryLevel = level,
            charging = charging,
            memUsedMb = used,
            memTotalMb = total,
            refreshRate = current,
            peakRefreshRate = peak,
            supportedRates = rates,
            deviceModel = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
        )
    }
}
