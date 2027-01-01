package com.gamebooster.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gamebooster.app.ui.MainTab
import com.gamebooster.app.UiState
import com.gamebooster.app.ui.components.GhostButton
import com.gamebooster.app.ui.components.GlassCard
import com.gamebooster.app.ui.components.InfoLine
import com.gamebooster.app.ui.components.MonoBlock
import com.gamebooster.app.ui.components.PageHeader
import com.gamebooster.app.ui.components.PrimaryButton
import com.gamebooster.app.ui.components.SectionTitle
import com.gamebooster.app.ui.components.StatTile
import com.gamebooster.app.ui.components.StatusPill
import com.gamebooster.app.ui.components.StepRow
import com.gamebooster.app.ui.theme.NeonAmber
import com.gamebooster.app.ui.theme.NeonCyan
import com.gamebooster.app.ui.theme.NeonGreen
import com.gamebooster.app.ui.theme.NeonRed
import com.gamebooster.app.ui.theme.TextDim
import java.util.Locale

@Composable
fun HomeScreen(
    state: UiState,
    viewModel: com.gamebooster.app.MainViewModel,
    onNavigate: (MainTab) -> Unit,
    onStartFrameGen: () -> Unit,
    onStopFrameGen: () -> Unit,
    onRequestShizuku: () -> Unit
) {
    val scroll = rememberScrollState()
    val context = LocalContext.current
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp)
    ) {
        PageHeader(
            title = "GameBooster",
            subtitle = "Root-free game tuning + Vulkan frame generation"
        )

        // Overall status pills
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                !state.shizukuInstalled -> StatusPill("No Shizuku", NeonRed)
                !state.shizukuBinderAlive -> StatusPill("Shizuku offline", NeonAmber)
                !state.shizukuGranted -> StatusPill("Shizuku permission needed", NeonAmber)
                else -> StatusPill("Shizuku ready", NeonGreen)
            }
            if (state.frameGenRunning) {
                StatusPill("Frame Gen active", NeonCyan)
            } else {
                StatusPill("Frame Gen idle", TextDim)
            }
        }

        Spacer(Modifier.height(14.dp))

        // Live tiles
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val temp = state.device.batteryTempC
            val tempColor = when {
                temp >= 41f -> NeonRed
                temp >= 38f -> NeonAmber
                else -> NeonGreen
            }
            StatTile(
                label = "Battery temp",
                value = if (temp > 0f) String.format(Locale.US, "%.1f°C", temp) else "—",
                accent = tempColor,
                modifier = Modifier.weight(1f),
                caption = if (state.device.charging) "charging" else "${state.device.batteryLevel}%"
            )
            StatTile(
                label = "Refresh",
                value = if (state.device.refreshRate > 0f) {
                    "${state.device.refreshRate.toInt()} Hz"
                } else "—",
                accent = NeonCyan,
                modifier = Modifier.weight(1f),
                caption = "peak ${state.device.peakRefreshRate.toInt()} Hz"
            )
            StatTile(
                label = "Memory",
                value = "${state.device.memUsedMb / 1024}.${((state.device.memUsedMb % 1024) * 10 / 1024)}G",
                accent = NeonAmber,
                modifier = Modifier.weight(1f),
                caption = "of ${state.device.memTotalMb / 1024}G"
            )
        }

        Spacer(Modifier.height(14.dp))

        // 120 FPS quick action
        GlassCard(accent = if (state.preset120Active) NeonGreen else NeonCyan) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "120 FPS Mode",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (state.preset120Active) {
                            "Active · 120 Hz forced · Frame Gen ${state.settings.targetFps} Hz"
                        } else if (state.device.deviceModel.contains("25053RT47C")) {
                            "Redmi Turbo 4 Pro · one-tap 120 Hz + perf + Frame Gen"
                        } else {
                            "Force 120 Hz + performance mode + Frame Gen 120 Hz"
                        },
                        color = TextDim,
                        fontSize = 11.sp
                    )
                }
                StatusPill(
                    if (state.preset120Active) "ON" else "OFF",
                    if (state.preset120Active) NeonGreen else TextDim
                )
            }
            Spacer(Modifier.height(8.dp))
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
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // Frame generation quick control
        GlassCard(accent = if (state.frameGenRunning) NeonCyan else null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Frame Generation",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = state.frameGenStatus,
                        color = TextDim,
                        fontSize = 12.sp
                    )
                }
                if (state.frameGenRunning) {
                    StatusPill("ON", NeonCyan)
                }
            }
            Spacer(Modifier.height(10.dp))
            if (state.frameGenRunning) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatTile(
                        label = "Source",
                        value = "${state.frameGenSourceFps} fps",
                        accent = NeonGreen,
                        modifier = Modifier.weight(1f)
                    )
                    StatTile(
                        label = "Output",
                        value = "${state.frameGenOutputFps} fps",
                        accent = NeonCyan,
                        modifier = Modifier.weight(1f)
                    )
                    StatTile(
                        label = "Frames",
                        value = state.frameGenGenerated.toString(),
                        accent = NeonAmber,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(10.dp))
                PrimaryButton(
                    text = "Stop Frame Generation",
                    onClick = onStopFrameGen,
                    modifier = Modifier.fillMaxWidth(),
                    color = NeonRed,
                    icon = Icons.Rounded.Stop
                )
            } else {
                Text(
                    text = "Mirror the screen through the Rust/Vulkan optical-flow engine and present extra frames on a secure overlay.",
                    color = TextDim,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
                Spacer(Modifier.height(10.dp))
                PrimaryButton(
                    text = "Start Frame Generation",
                    onClick = onStartFrameGen,
                    modifier = Modifier.fillMaxWidth(),
                    icon = Icons.Rounded.PlayArrow
                )
            }
            val err = state.frameGenError
            if (err != null) {
                Spacer(Modifier.height(8.dp))
                Text(text = err, color = NeonRed, fontSize = 12.sp)
            }
        }

        Spacer(Modifier.height(12.dp))

        // Active boost
        GlassCard(accent = if (state.boostActive) NeonGreen else null) {
            SectionTitle("Active boost")
            if (state.boostActive && state.activePackage != null) {
                val activeProfile = state.profiles.firstOrNull { it.packageName == state.activePackage }
                InfoLine("Profile", state.activeLabel, NeonGreen)
                InfoLine("Package", state.activePackage)
                InfoLine("Game mode", activeProfile?.gameMode?.label ?: "—", NeonCyan)
                InfoLine("Target FPS", activeProfile?.targetFps?.toString() ?: "—", NeonCyan)
                Spacer(Modifier.height(8.dp))
                GhostButton(
                    text = "Open Boost tools",
                    onClick = { onNavigate(MainTab.BOOST) },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Text(
                    text = "No boost profile is applied. Pick a game and apply a profile to set Android Game Mode, FPS lock and refresh rate via Shizuku.",
                    color = TextDim,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
                Spacer(Modifier.height(10.dp))
                GhostButton(
                    text = "Choose a game",
                    onClick = { onNavigate(MainTab.GAMES) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // Shizuku status + diagnostics
        GlassCard(accent = if (state.shizukuGranted) NeonGreen else NeonAmber) {
            SectionTitle("Shizuku")
            InfoLine("Installed", if (state.shizukuInstalled) "yes" else "no", if (state.shizukuInstalled) NeonGreen else NeonRed)
            InfoLine("Installed app", state.shizukuInstalledVersion.ifBlank { "—" })
            InfoLine("Binder alive", if (state.shizukuBinderAlive) "yes" else "no", if (state.shizukuBinderAlive) NeonGreen else NeonAmber)
            InfoLine("Permission", if (state.shizukuGranted) "granted" else "not granted", if (state.shizukuGranted) NeonGreen else NeonAmber)
            InfoLine("Version", state.shizukuVersion)
            InfoLine("Shell uid", if (state.shizukuUid >= 0) state.shizukuUid.toString() else "—")
            Spacer(Modifier.height(4.dp))
            MonoBlock(
                buildString {
                    appendLine("Binder: ${state.shizukuBinderDiag.ifBlank { "—" }}")
                    appendLine("Permission: ${state.shizukuPermissionDiag.ifBlank { "—" }}")
                    appendLine("API: ${state.shizukuApiDiag.ifBlank { "—" }}")
                    appendLine("Provider: ${state.shizukuProviderDiag.ifBlank { "—" }}")
                    state.shizukuPermissionError?.let { appendLine("Last permission error: $it") }
                    append("Shell test: ${state.shellTestResult ?: "not run"}")
                }
            )
            if (!state.shizukuGranted) {
                Spacer(Modifier.height(8.dp))
                if (state.shizukuBinderAlive) {
                    PrimaryButton(
                        text = "Grant Shizuku permission",
                        onClick = onRequestShizuku,
                        modifier = Modifier.fillMaxWidth(),
                        icon = Icons.Rounded.Refresh
                    )
                } else {
                    Text(
                        text = "Open Shizuku and start it via Wireless Debugging, then pull to retry from the Boost tab.",
                        color = NeonAmber,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
            }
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
                    text = if (state.diagnosticBusy) "Running…" else "Generate diagnostic",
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
        }

        Spacer(Modifier.height(12.dp))

        // How it works
        GlassCard {
            SectionTitle("How it works")
            StepRow(1, "Shizuku gives shell-level access without root — no ADB command typing after setup.")
            StepRow(2, "Profiles apply Android Game Mode, FPS caps, downscaling, refresh-rate settings and background cleanup.")
            StepRow(3, "Frame Gen captures the screen, estimates motion with a Rust + Vulkan optical-flow shader, and presents in-between frames on a secure overlay.")
            StepRow(4, "It cannot truly raise the game's logic FPS, adds about one frame of latency and some heat, and overlays may be flagged by anti-cheat — use responsibly.")
        }

        Spacer(Modifier.height(12.dp))

        // Recent activity
        GlassCard {
            SectionTitle("Recent activity")
            if (state.log.isEmpty()) {
                Text("No activity yet.", color = TextDim, fontSize = 12.sp)
            } else {
                state.log.take(4).forEach { line ->
                    Text(
                        text = line,
                        color = Color(0xFFD6DADD),
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(vertical = 2.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(20.dp))
    }
}
