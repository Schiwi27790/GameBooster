package com.gamebooster.app.data

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo

data class InstalledApp(
    val packageName: String,
    val label: String,
    val isGame: Boolean
)

object GameRepository {

    private val gameHints = listOf(
        "game", "cod", "mlbb", "mobile.legend", "pubg", "bgmi", "freefire",
        "genshin", "roblox", "minecraft", "amongus", "clash", "supercell",
        "riot", "epicgames", "ea.", "gameloft", "mihoyo", "hoyoverse"
    )

    fun loadLaunchableApps(context: Context, includeAll: Boolean): List<InstalledApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved: List<ResolveInfo> = try {
            pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        } catch (_: Throwable) {
            emptyList()
        }
        val result = ArrayList<InstalledApp>()
        val seen = HashSet<String>()
        for (ri in resolved) {
            val ai = ri.activityInfo?.applicationInfo ?: continue
            val pkg = ai.packageName ?: continue
            if (pkg == context.packageName) continue
            if (!seen.add(pkg)) continue
            val label = try {
                ri.loadLabel(pm).toString()
            } catch (_: Throwable) {
                pkg
            }
            val isGame = isGameApp(pkg, ai)
            if (isGame || includeAll) {
                result.add(InstalledApp(pkg, label, isGame))
            }
        }
        return result.sortedWith(
            compareByDescending<InstalledApp> { it.isGame }.thenBy { it.label.lowercase() }
        )
    }

    private fun isGameApp(pkg: String, ai: ApplicationInfo): Boolean {
        if (ai.category == ApplicationInfo.CATEGORY_GAME) return true
        if ((ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0) return true
        val lower = pkg.lowercase()
        return gameHints.any { lower.contains(it) }
    }

    fun labelFor(context: Context, pkg: String): String {
        return try {
            val pm = context.packageManager
            val ai = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(ai).toString()
        } catch (_: Throwable) {
            pkg
        }
    }

    fun launch(context: Context, pkg: String): Boolean {
        return try {
            val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
