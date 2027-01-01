package com.gamebooster.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gamebooster.app.MainViewModel
import com.gamebooster.app.UiState
import com.gamebooster.app.data.effectiveMultiplier
import com.gamebooster.app.data.formatMultiplier
import com.gamebooster.app.ui.components.ChipRow
import com.gamebooster.app.ui.components.GhostButton
import com.gamebooster.app.ui.components.GlassCard
import com.gamebooster.app.ui.components.InfoLine
import com.gamebooster.app.ui.components.MonoBlock
import com.gamebooster.app.ui.components.PageHeader
import com.gamebooster.app.ui.components.PrimaryButton
import com.gamebooster.app.ui.components.SectionTitle
import com.gamebooster.app.ui.components.SelectChip
import com.gamebooster.app.ui.components.StatusPill
import com.gamebooster.app.ui.theme.BorderDim
import com.gamebooster.app.ui.theme.NeonAmber
import com.gamebooster.app.ui.theme.NeonCyan
import com.gamebooster.app.ui.theme.NeonGreen
import com.gamebooster.app.ui.theme.NeonRed
import com.gamebooster.app.ui.theme.TextDim
import kotlin.math.roundToInt

@Composable
fun BoostScreen(
    state: UiState,
    viewModel: MainViewModel
) {
    val context = LocalContext.current
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp)
    ) {
        PageHeader(
            title = "Boost",
            subtitle = "Shell-level tuning through Shizuku (no root)"
        )

        // ---- 120 FPS mode (Redmi Turbo 4 Pro preset) ----
        val isRedmiTurbo4Pro = state.device.deviceModel.contains("25053RT47C", ignoreCase = true) ||
            state.device.deviceModel.contains("Turbo 4 Pro", ignoreCase = true)
        GlassCard(accent = if (state.preset120Active) NeonGreen else NeonCyan) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "120 FPS Mode",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (isRedmiTurbo4Pro) {
                            "Redmi Turbo 4 Pro preset · 120 Hz panel"
                        } else {
                            "High-refresh preset for 120 Hz panels"
                        },
                        color = TextDim,
                        fontSize = 12.sp
                    )
                }
                StatusPill(
                    if (state.preset120Active) "ACTIVE" else "READY",
                    if (state.preset120Active) NeonGreen else NeonCyan
                )
            }
            Spacer(Modifier.height(8.dp))
            InfoLine("Panel max", if (state.device.peakRefreshRate > 0f) "${state.device.peakRefreshRate.toInt()} Hz" else "—", NeonCyan)
            val fgMul = state.settings.interpolationMode.effectiveMultiplier(state.settings.customMultiplier)
            InfoLine(
                "Frame Gen",
                "${state.settings.targetFps} Hz target · ${formatMultiplier(fgMul)}×" +
                    if (state.settings.interpolationMode == com.gamebooster.app.data.InterpolationMode.OFF) " (set a multiplier)" else "",
                NeonCyan
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "One tap: forces 120 Hz via Shizuku with readback, requests sustained performance, " +
                    "sets animation scales to 0.5×, cleans background apps, attaches Android Game Mode " +
                    "Performance + 120fps to the active game, and sets Frame Gen to 120 Hz / 2×.",
                color = TextDim,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
            Spacer(Modifier.height(10.dp))
            if (state.preset120Active) {
                GhostButton(
                    text = "Reset 120 FPS mode",
                    onClick = { viewModel.resetRedmi120Preset() },
                    modifier = Modifier.fillMaxWidth(),
                    color = NeonAmber
                )
            } else {
                PrimaryButton(
                    text = "Activate 120 FPS mode",
                    onClick = { viewModel.applyRedmi120Preset() },
                    modifier = Modifier.fillMaxWidth(),
                    icon = Icons.Rounded.Bolt
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // ---- HyperOS / MIUI setup checklist ----
        GlassCard(accent = NeonAmber) {
            SectionTitle("HyperOS / MIUI setup checklist")
            Text(
                text = "Required for the 120 Hz lock and frame-gen overlay to survive HyperOS:",
                color = TextDim,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
            Spacer(Modifier.height(8.dp))
            listOf(
                "Enable USB Debugging AND \"USB debugging (Security settings)\" in Developer Options.",
                "In App Info → Battery saver, choose \"No restrictions\" and enable Autostart.",
                "Allow \"Display pop-up windows while running in background\" so the overlay/HUD can show.",
                "Turn off Xiaomi Game Turbo for your game to avoid capture pauses."
            ).forEach { line ->
                Text(
                    text = "•  $line",
                    color = Color(0xFFD6DADD),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(vertical = 2.dp)
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "No app can force 120 FPS inside every game: this locks the display to 120 Hz " +
                    "where HyperOS allows it, and frame gen smooths motion. CPU/GPU-bound games may stay below 120.",
                color = TextDim,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }

        Spacer(Modifier.height(12.dp))

        // ---- Shizuku status ----
        GlassCard(accent = if (state.shizukuGranted) NeonGreen else NeonAmber) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Shizuku",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Shell identity · uid ${if (state.shizukuUid >= 0) state.shizukuUid else "—"} · ${state.shizukuVersion}",
                        color = TextDim,
                        fontSize = 12.sp
                    )
                }
                val (pillText, pillColor) = when {
                    !state.shizukuInstalled -> "Not installed" to NeonRed
                    !state.shizukuBinderAlive -> "Offline" to NeonAmber
                    !state.shizukuGranted -> "Permission needed" to NeonAmber
                    else -> "Connected" to NeonGreen
                }
                StatusPill(pillText, pillColor)
            }
            Spacer(Modifier.height(10.dp))
            when {
                !state.shizukuInstalled -> {
                    Text(
                        text = "Install Shizuku, pair it with Wireless Debugging once, then come back here.",
                        color = TextDim,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    PrimaryButton(
                        text = "Open Shizuku download page",
                        onClick = {
                            try {
                                val intent = Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse("https://shizuku.rikka.app/download/")
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(intent)
                            } catch (_: Throwable) {
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                !state.shizukuBinderAlive -> {
                    Text(
                        text = "Shizuku service is not running. Open Shizuku and start it via Wireless Debugging, then retry.",
                        color = NeonAmber,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    PrimaryButton(
                        text = "Retry connection",
                        onClick = { viewModel.refreshShizuku(requestIfMissing = false) },
                        modifier = Modifier.fillMaxWidth(),
                        icon = Icons.Rounded.Refresh
                    )
                }
                !state.shizukuGranted -> {
                    Text(
                        text = "Grant Shizuku permission so GameBooster can run shell commands (game mode, refresh rate, ping, cleanup).",
                        color = TextDim,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    PrimaryButton(
                        text = "Grant permission",
                        onClick = { viewModel.requestShizukuPermission() },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                else -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GhostButton(
                            text = "Refresh status",
                            onClick = { viewModel.refreshShizuku(requestIfMissing = false) },
                            modifier = Modifier.weight(1f)
                        )
                        PrimaryButton(
                            text = "Clean background",
                            onClick = { viewModel.cleanBackground() },
                            modifier = Modifier.weight(1f),
                            icon = Icons.Rounded.Bolt
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // ---- Shizuku diagnostics ----
        GlassCard(accent = NeonCyan) {
            SectionTitle("Shizuku diagnostics")
            InfoLine("Installed app", state.shizukuInstalledVersion.ifBlank { "—" })
            MonoBlock(
                buildString {
                    appendLine("Binder: ${state.shizukuBinderDiag.ifBlank { "—" }}")
                    appendLine("Permission: ${state.shizukuPermissionDiag.ifBlank { "—" }}")
                    appendLine("API: ${state.shizukuApiDiag.ifBlank { "—" }}")
                    appendLine("Provider: ${state.shizukuProviderDiag.ifBlank { "—" }}")
                    append("Last permission request error: ${state.shizukuPermissionError ?: "none"}")
                }
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GhostButton(
                    text = "Test shell",
                    onClick = { viewModel.runShellTest() },
                    enabled = !state.diagnosticBusy,
                    modifier = Modifier.weight(1f)
                )
                GhostButton(
                    text = "Direct shell",
                    onClick = { viewModel.runDirectShell() },
                    enabled = !state.diagnosticBusy,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(
                    text = if (state.diagnosticBusy) "Running diagnostic…" else "Generate diagnostic",
                    onClick = { viewModel.generateDiagnostic() },
                    enabled = !state.diagnosticBusy,
                    modifier = Modifier.weight(1f)
                )
                GhostButton(
                    text = "Copy report",
                    onClick = {
                        val report = state.diagnosticReport
                        if (report.isNotEmpty() && clipboard != null) {
                            clipboard.setPrimaryClip(ClipData.newPlainText("GameBooster diagnostic", report))
                            Toast.makeText(context, "Diagnostic report copied", Toast.LENGTH_SHORT).show()
                        }
                    },
                    enabled = state.diagnosticReport.isNotEmpty(),
                    modifier = Modifier.weight(1f)
                )
            }
            state.shellTestResult?.let {
                Spacer(Modifier.height(8.dp))
                Text("TEST SHELL", color = NeonGreen, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                MonoBlock(it)
            }
            state.directShellResult?.let {
                Spacer(Modifier.height(8.dp))
                Text("DIRECT SHELL", color = NeonGreen, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                MonoBlock(it)
            }
            if (state.diagnosticReport.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("FULL DIAGNOSTIC REPORT", color = NeonGreen, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                MonoBlock(state.diagnosticReport)
            }
        }

        Spacer(Modifier.height(12.dp))

        // ---- Active boost ----
        GlassCard(accent = if (state.boostActive) NeonGreen else null) {
            SectionTitle("Active boost")
            if (state.boostActive && state.activePackage != null) {
                val profile = state.profiles.firstOrNull { it.packageName == state.activePackage }
                InfoLine("App", state.activeLabel, NeonGreen)
                InfoLine("Package", state.activePackage)
                if (profile != null) {
                    InfoLine("Game mode", profile.gameMode.label, NeonCyan)
                    InfoLine("Target FPS", profile.targetFps.toString(), NeonCyan)
                    InfoLine("Downscale", "${profile.downscaleFactor}×")
                }
                Spacer(Modifier.height(8.dp))
                GhostButton(
                    text = "Reset active boost",
                    onClick = { viewModel.resetBoost(null) },
                    modifier = Modifier.fillMaxWidth(),
                    color = NeonRed
                )
            } else {
                Text(
                    text = "Nothing boosted yet. Apply a game profile from the Games tab.",
                    color = TextDim,
                    fontSize = 12.sp
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // ---- Refresh rate ----
        GlassCard {
            SectionTitle("Display refresh rate")
            InfoLine("Current", if (state.device.refreshRate > 0f) "${state.device.refreshRate.toInt()} Hz" else "—", NeonCyan)
            InfoLine("Peak", if (state.device.peakRefreshRate > 0f) "${state.device.peakRefreshRate.toInt()} Hz" else "—", NeonCyan)
            Spacer(Modifier.height(8.dp))
            val rates = state.device.supportedRates
            if (rates.isEmpty()) {
                Text("No supported modes reported by the display.", color = TextDim, fontSize = 12.sp)
            } else {
                val current = state.device.refreshRate.roundToInt()
                ChipRow {
                    rates.forEach { rate ->
                        SelectChip(
                            label = "$rate Hz",
                            selected = rate == current,
                            onClick = { viewModel.setRefreshRate(rate) }
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GhostButton(
                    text = "Reset refresh settings",
                    onClick = { viewModel.resetRefreshRate() },
                    modifier = Modifier.weight(1f)
                )
            }
            Text(
                text = "Writes system peak/min/user + secure user/miui refresh keys, asks HyperOS joyose to override the active game, and reads back the real active display mode. Games that ignore system hints keep their own rate.",
                color = TextDim,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                modifier = Modifier.padding(top = 8.dp)
            )
        }

        Spacer(Modifier.height(12.dp))

        // ---- Network ----
        GlassCard(accent = NeonCyan) {
            SectionTitle("Network latency")
            Text(
                text = state.pingText,
                color = Color.White,
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GhostButton(
                    text = "Ping 1.1.1.1",
                    onClick = { viewModel.pingTest("1.1.1.1") },
                    modifier = Modifier.weight(1f)
                )
                GhostButton(
                    text = "Ping 8.8.8.8",
                    onClick = { viewModel.pingTest("8.8.8.8") },
                    modifier = Modifier.weight(1f)
                )
            }
            Text(
                text = "Runs ping through Shizuku so it works without root. Cellular/Wi-Fi jitter matters more than the average.",
                color = TextDim,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                modifier = Modifier.padding(top = 8.dp)
            )
        }

        Spacer(Modifier.height(12.dp))

        // ---- Activity log ----
        GlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Text(
                    text = "ACTIVITY LOG",
                    color = NeonGreen,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { viewModel.clearLog() }) {
                    Text("Clear", color = NeonCyan, fontSize = 12.sp)
                }
            }
            if (state.log.isEmpty()) {
                Text("No commands yet.", color = TextDim, fontSize = 12.sp)
            } else {
                state.log.forEach { line ->
                    Text(
                        text = line,
                        color = Color(0xFFD6DADD),
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(20.dp))
    }
}
