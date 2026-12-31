package com.gamebooster.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.dataStore by preferencesDataStore(name = "gamebooster_prefs")

data class AppSettings(
    val hudEnabled: Boolean = true,
    val interpolationMode: InterpolationMode = InterpolationMode.X2,
    val customMultiplier: Float = 2.5f,
    val targetFps: Int = 120,
    val captureLongSide: Int = 1280,
    val strength: Float = 1.0f,
    val showAllApps: Boolean = false
)

class AppPrefs(private val context: Context) {

    private object Keys {
        val HUD = booleanPreferencesKey("hud_enabled")
        val MODE = stringPreferencesKey("interp_mode")
        val CUSTOM_MULT = floatPreferencesKey("custom_multiplier")
        val TARGET_FPS = intPreferencesKey("target_fps")
        val CAPTURE_LONG = intPreferencesKey("capture_long_side")
        val STRENGTH = floatPreferencesKey("strength")
        val SHOW_ALL = booleanPreferencesKey("show_all_apps")
        val PROFILES = stringPreferencesKey("profiles_json")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { p ->
        AppSettings(
            hudEnabled = p[Keys.HUD] ?: true,
            interpolationMode = runCatching {
                InterpolationMode.valueOf(p[Keys.MODE] ?: InterpolationMode.X2.name)
            }.getOrDefault(InterpolationMode.X2),
            customMultiplier = (p[Keys.CUSTOM_MULT] ?: 2.5f).coerceIn(1.5f, 4f),
            targetFps = p[Keys.TARGET_FPS] ?: 120,
            captureLongSide = p[Keys.CAPTURE_LONG] ?: 1280,
            strength = p[Keys.STRENGTH] ?: 1.0f,
            showAllApps = p[Keys.SHOW_ALL] ?: false
        )
    }

    suspend fun setHudEnabled(v: Boolean) {
        context.dataStore.edit { it[Keys.HUD] = v }
    }

    suspend fun setInterpolationMode(mode: InterpolationMode) {
        context.dataStore.edit { it[Keys.MODE] = mode.name }
    }

    suspend fun setCustomMultiplier(v: Float) {
        context.dataStore.edit { it[Keys.CUSTOM_MULT] = v.coerceIn(1.5f, 4f) }
    }

    suspend fun setTargetFps(fps: Int) {
        context.dataStore.edit { it[Keys.TARGET_FPS] = fps }
    }

    suspend fun setCaptureLongSide(v: Int) {
        context.dataStore.edit { it[Keys.CAPTURE_LONG] = v }
    }

    suspend fun setStrength(v: Float) {
        context.dataStore.edit { it[Keys.STRENGTH] = v }
    }

    suspend fun setShowAllApps(v: Boolean) {
        context.dataStore.edit { it[Keys.SHOW_ALL] = v }
    }

    suspend fun loadProfiles(): List<GameProfile> {
        val json = context.dataStore.data.first()[Keys.PROFILES] ?: return emptyList()
        return runCatching { profilesFromJson(json) }.getOrDefault(emptyList())
    }

    suspend fun saveProfiles(profiles: List<GameProfile>) {
        val json = profilesToJson(profiles)
        context.dataStore.edit { it[Keys.PROFILES] = json }
    }

    private fun profilesToJson(profiles: List<GameProfile>): String {
        val arr = JSONArray()
        profiles.forEach { g ->
            arr.put(JSONObject().apply {
                put("packageName", g.packageName)
                put("label", g.label)
                put("targetFps", g.targetFps)
                put("gameMode", g.gameMode.name)
                put("downscaleFactor", g.downscaleFactor.toDouble())
                put("interpolationMode", g.interpolationMode.name)
                put("enableThermalThrottle", g.enableThermalThrottle)
                put("enableNetworkOptimization", g.enableNetworkOptimization)
                put("enableBackgroundCleanup", g.enableBackgroundCleanup)
                put("isEnabled", g.isEnabled)
            })
        }
        return arr.toString()
    }

    private fun profilesFromJson(json: String): List<GameProfile> {
        val arr = JSONArray(json)
        val list = ArrayList<GameProfile>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            list.add(
                GameProfile(
                    packageName = o.optString("packageName"),
                    label = o.optString("label"),
                    targetFps = o.optInt("targetFps", 120),
                    gameMode = runCatching {
                        GameMode.valueOf(o.optString("gameMode", "PERFORMANCE"))
                    }.getOrDefault(GameMode.PERFORMANCE),
                    downscaleFactor = o.optDouble("downscaleFactor", 1.0).toFloat(),
                    interpolationMode = runCatching {
                        InterpolationMode.valueOf(o.optString("interpolationMode", "OFF"))
                    }.getOrDefault(InterpolationMode.OFF),
                    enableThermalThrottle = o.optBoolean("enableThermalThrottle", true),
                    enableNetworkOptimization = o.optBoolean("enableNetworkOptimization", true),
                    enableBackgroundCleanup = o.optBoolean("enableBackgroundCleanup", true),
                    isEnabled = o.optBoolean("isEnabled", true)
                )
            )
        }
        return list
    }
}
