package com.gamebooster.app.ui.screens

import android.os.Build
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
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gamebooster.app.MainViewModel
import com.gamebooster.app.data.InterpolationMode
import com.gamebooster.app.UiState
import com.gamebooster.app.ui.components.ChipRow
import com.gamebooster.app.ui.components.GhostButton
import com.gamebooster.app.ui.components.GlassCard
import com.gamebooster.app.ui.components.InfoLine
import com.gamebooster.app.ui.components.PageHeader
import com.gamebooster.app.ui.components.PrimaryButton
import com.gamebooster.app.ui.components.SectionTitle
import com.gamebooster.app.ui.components.SelectChip
import com.gamebooster.app.ui.theme.NeonAmber
import com.gamebooster.app.ui.theme.NeonCyan
import com.gamebooster.app.ui.theme.NeonGreen
import com.gamebooster.app.ui.theme.NeonRed
import com.gamebooster.app.ui.theme.TextDim

@Composable
fun SettingsScreen(
    state: UiState,
    viewModel: MainViewModel
) {
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp)
    ) {
        PageHeader(
            title = "More",
            subtitle = "Defaults, device info, diagnostics and about"
        )

        // ---- Device ----
        GlassCard {
            SectionTitle("Device")
            InfoLine("Model", state.device.deviceModel.ifBlank { "${Build.MANUFACTURER} ${Build.MODEL}" })
            InfoLine("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            InfoLine("Refresh", if (state.device.refreshRate > 0f) "${state.device.refreshRate.toInt()} Hz" else "—", NeonCyan)
            InfoLine(
                "Peak refresh",
                if (state.device.peakRefreshRate > 0f) "${state.device.peakRefreshRate.toInt()} Hz" else "—",
                NeonCyan
            )
            InfoLine("Supported", state.device.supportedRates.joinToString(" / ").ifBlank { "—" })
            InfoLine("Memory", "${state.device.memUsedMb / 1024} GB used of ${state.device.memTotalMb / 1024} GB")
            val temp = state.device.batteryTempC
            InfoLine(
                "Battery",
                "${state.device.batteryLevel}% · ${String.format(java.util.Locale.US, "%.1f°C", temp)}" +
                    if (state.device.charging) " · charging" else "",
                when {
                    temp >= 41f -> NeonRed
                    temp >= 38f -> NeonAmber
                    else -> NeonGreen
                }
            )
        }

        Spacer(Modifier.height(12.dp))

        // ---- Defaults ----
        GlassCard {
            SectionTitle("Default boost settings")
            Text(
                text = "Used when creating a new game profile.",
                color = TextDim,
                fontSize = 11.sp
            )
            Spacer(Modifier.height(6.dp))
            Text("Target FPS", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            ChipRow {
                listOf(60, 90, 120, 144).forEach { fps ->
                    SelectChip(
                        label = "$fps",
                        selected = state.settings.targetFps == fps,
                        onClick = { viewModel.setTargetFps(fps) }
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text("Default frame-gen mode", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            ChipRow {
                listOf(
                    InterpolationMode.OFF,
                    InterpolationMode.X2,
                    InterpolationMode.X3,
                    InterpolationMode.X4
                ).forEach { mode ->
                    SelectChip(
                        label = mode.label,
                        selected = state.settings.interpolationMode == mode,
                        onClick = { viewModel.setInterpolationMode(mode) },
                        accent = NeonCyan
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // ---- Diagnostics ----
        GlassCard {
            SectionTitle("Diagnostics")
            InfoLine(
                "Shizuku",
                when {
                    !state.shizukuInstalled -> "not installed"
                    !state.shizukuBinderAlive -> "offline"
                    !state.shizukuGranted -> "no permission"
                    else -> "ready"
                },
                when {
                    !state.shizukuInstalled -> NeonRed
                    !state.shizukuBinderAlive -> NeonAmber
                    !state.shizukuGranted -> NeonAmber
                    else -> NeonGreen
                }
            )
            InfoLine("Shizuku version", state.shizukuVersion)
            InfoLine("Shell uid", if (state.shizukuUid >= 0) state.shizukuUid.toString() else "—")
            InfoLine("Apps listed", state.apps.size.toString())
            InfoLine("Profiles", state.profiles.size.toString())
            InfoLine("Native engine", state.frameGenVersion, if (state.frameGenVersion.startsWith("not")) NeonRed else NeonGreen)
            InfoLine("Frame-gen state", state.frameGenStatus)
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GhostButton(
                    text = "Refresh Shizuku",
                    onClick = { viewModel.refreshShizuku(requestIfMissing = false) },
                    modifier = Modifier.weight(1f),
                    icon = Icons.Rounded.Refresh
                )
                GhostButton(
                    text = "Reload apps",
                    onClick = { viewModel.refreshApps() },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // ---- Full log ----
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
                Text("No activity yet.", color = TextDim, fontSize = 12.sp)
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

        Spacer(Modifier.height(12.dp))

        // ---- About ----
        GlassCard {
            SectionTitle("About")
            InfoLine("App", "GameBooster")
            InfoLine("Version", "1.0.0")
            InfoLine("Package", "com.gamebooster.app")
            Spacer(Modifier.height(6.dp))
            Text(
                text = "A root-free game booster: per-game profiles run through Shizuku (Android Game Mode, FPS cap, resolution downscale, refresh-rate hints, background cleanup, ping) plus an experimental Rust + Vulkan frame-interpolation engine.\n\n" +
                    "On-device only: no accounts, no ads, no analytics. Network is used only for the ping test you trigger.\n\n" +
                    "Not affiliated with GameZ, Shizuku, or any game publisher. Boosting and overlays cannot guarantee a specific FPS, and some games restrict overlays/capture — use responsibly.",
                color = TextDim,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }

        Spacer(Modifier.height(20.dp))
    }
}
