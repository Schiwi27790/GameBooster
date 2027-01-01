package com.gamebooster.app.ui.screens

import android.provider.Settings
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
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gamebooster.app.MainViewModel
import com.gamebooster.app.data.InterpolationMode
import com.gamebooster.app.data.formatMultiplier
import com.gamebooster.app.UiState
import com.gamebooster.app.ui.components.ChipRow
import com.gamebooster.app.ui.components.GlassCard
import com.gamebooster.app.ui.components.InfoLine
import com.gamebooster.app.ui.components.PageHeader
import com.gamebooster.app.ui.components.PrimaryButton
import com.gamebooster.app.ui.components.SectionTitle
import com.gamebooster.app.ui.components.SelectChip
import com.gamebooster.app.ui.components.StatTile
import com.gamebooster.app.ui.components.StatusPill
import com.gamebooster.app.ui.components.ToggleLine
import com.gamebooster.app.ui.theme.NeonAmber
import com.gamebooster.app.ui.theme.NeonCyan
import com.gamebooster.app.ui.theme.NeonGreen
import com.gamebooster.app.ui.theme.NeonRed
import com.gamebooster.app.ui.theme.TextDim

@Composable
fun FrameGenScreen(
    state: UiState,
    viewModel: MainViewModel,
    onStartFrameGen: () -> Unit,
    onStopFrameGen: () -> Unit,
    onRequestOverlay: () -> Unit
) {
    val context = LocalContext.current
    val scroll = rememberScrollState()
    val overlayGranted = Settings.canDrawOverlays(context)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp)
    ) {
        PageHeader(
            title = "Frame Gen",
            subtitle = "Rust + Vulkan optical-flow frame interpolation"
        )

        // ---- Live status ----
        GlassCard(accent = if (state.frameGenRunning) NeonCyan else null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Engine",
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
                    StatusPill("RUNNING", NeonCyan)
                } else {
                    StatusPill("STOPPED", TextDim)
                }
            }

            Spacer(Modifier.height(12.dp))
            InfoLine("Native lib", state.frameGenVersion, if (state.frameGenVersion.startsWith("not")) NeonRed else NeonGreen)
            InfoLine("Multiplier", "${formatMultiplier(state.frameGenMultiplier)}×", NeonCyan)
            InfoLine("Target pacing", "${state.settings.targetFps} Hz", NeonCyan)
            InfoLine("Overlay permission", if (overlayGranted) "granted" else "missing", if (overlayGranted) NeonGreen else NeonAmber)

            if (state.frameGenRunning) {
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatTile(
                        label = "Source fps",
                        value = state.frameGenSourceFps.toString(),
                        accent = NeonGreen,
                        modifier = Modifier.weight(1f)
                    )
                    StatTile(
                        label = "Output fps",
                        value = state.frameGenOutputFps.toString(),
                        accent = NeonCyan,
                        modifier = Modifier.weight(1f)
                    )
                    StatTile(
                        label = "Presented",
                        value = state.frameGenGenerated.toString(),
                        accent = NeonAmber,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            val err = state.frameGenError
            if (err != null) {
                Spacer(Modifier.height(8.dp))
                Text(text = err, color = NeonRed, fontSize = 12.sp, lineHeight = 17.sp)
            }

            Spacer(Modifier.height(12.dp))
            if (state.frameGenRunning) {
                PrimaryButton(
                    text = "Stop Frame Generation",
                    onClick = onStopFrameGen,
                    modifier = Modifier.fillMaxWidth(),
                    color = NeonRed,
                    icon = Icons.Rounded.Stop
                )
            } else {
                if (!overlayGranted) {
                    Text(
                        text = "An overlay permission is required so the engine can present frames on top of games.",
                        color = NeonAmber,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    PrimaryButton(
                        text = "Grant overlay permission",
                        onClick = onRequestOverlay,
                        modifier = Modifier.fillMaxWidth(),
                        color = NeonAmber
                    )
                    Spacer(Modifier.height(8.dp))
                }
                PrimaryButton(
                    text = "Start Frame Generation",
                    onClick = onStartFrameGen,
                    modifier = Modifier.fillMaxWidth(),
                    icon = Icons.Rounded.PlayArrow
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "You will be asked to allow screen capture. That consent is required by Android for the engine to read frames; capture stays on-device.",
                    color = TextDim,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // ---- Settings ----
        GlassCard {
            SectionTitle("Interpolation")
            ChipRow {
                listOf(
                    InterpolationMode.OFF,
                    InterpolationMode.X2,
                    InterpolationMode.X3,
                    InterpolationMode.X4,
                    InterpolationMode.CUSTOM
                ).forEach { mode ->
                    SelectChip(
                        label = mode.label,
                        selected = state.settings.interpolationMode == mode,
                        onClick = { viewModel.setInterpolationMode(mode) },
                        accent = NeonCyan
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = when (state.settings.interpolationMode) {
                    InterpolationMode.OFF -> "Native game FPS only."
                    InterpolationMode.X2 -> "2× — e.g. 60 → 120 fps (GameZ style)."
                    InterpolationMode.X3 -> "3× — e.g. 40 → 120 fps."
                    InterpolationMode.X4 -> "4× — e.g. 30 → 120 fps."
                    InterpolationMode.CUSTOM -> "Custom multiplier (${formatMultiplier(state.settings.customMultiplier)}×)."
                },
                color = TextDim,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
            if (state.settings.interpolationMode == InterpolationMode.CUSTOM) {
                Spacer(Modifier.height(8.dp))
                SectionTitle("Custom multiplier")
                ChipRow {
                    listOf(1.5f, 2.0f, 2.5f, 3.0f, 3.5f, 4.0f).forEach { value ->
                        SelectChip(
                            label = "${formatMultiplier(value)}×",
                            selected = kotlin.math.abs(state.settings.customMultiplier - value) < 0.01f,
                            onClick = { viewModel.setCustomMultiplier(value) },
                            accent = NeonCyan
                        )
                    }
                }
            }

            SectionTitle("Target output FPS (vsync pacing)")
            ChipRow {
                listOf(60, 90, 120, 144).forEach { fps ->
                    SelectChip(
                        label = "${fps} Hz",
                        selected = state.settings.targetFps == fps,
                        onClick = { viewModel.setTargetFps(fps) },
                        accent = NeonCyan
                    )
                }
            }
            Text(
                text = "Interpolated frames are presented only up to this display rate. Use 120 Hz on a 120 Hz panel; higher values are capped by the panel vsync.",
                color = TextDim,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                modifier = Modifier.padding(top = 6.dp)
            )

            SectionTitle("Optical-flow strength")
            ChipRow {
                listOf(
                    0.6f to "Soft",
                    0.8f to "0.8",
                    1.0f to "1.0",
                    1.2f to "1.2",
                    1.4f to "Strong"
                ).forEach { (value, label) ->
                    SelectChip(
                        label = label,
                        selected = kotlin.math.abs(state.settings.strength - value) < 0.01f,
                        onClick = { viewModel.setStrength(value) },
                        accent = NeonCyan
                    )
                }
            }
            Text(
                text = "Higher strength pushes motion estimates further; too high can cause warping around HUD text and edges.",
                color = TextDim,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                modifier = Modifier.padding(top = 6.dp)
            )

            SectionTitle("Capture resolution")
            ChipRow {
                listOf(
                    1280 to "1280",
                    1600 to "1600",
                    1920 to "1920",
                    2400 to "2400"
                ).forEach { (value, label) ->
                    SelectChip(
                        label = label,
                        selected = state.settings.captureLongSide == value,
                        onClick = { viewModel.setCaptureLongSide(value) },
                        accent = NeonCyan
                    )
                }
            }
            Text(
                text = "Long side of the captured frame in pixels — the engine upscales this to the full screen, so higher is sharper. 1920 balances quality and speed on flagship GPUs; 1280 looks soft on high-res panels.",
                color = TextDim,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                modifier = Modifier.padding(top = 6.dp)
            )

            Spacer(Modifier.height(6.dp))
            ToggleLine(
                title = "Show in-game HUD",
                subtitle = "Small readout of source/output FPS and frames",
                checked = state.settings.hudEnabled,
                onCheckedChange = { viewModel.setHudEnabled(it) },
                accent = NeonCyan
            )
        }

        Spacer(Modifier.height(12.dp))

        // ---- Reality check ----
        GlassCard {
            SectionTitle("Reality check")
            Text(
                text = "How it works: GameBooster captures the display with MediaProjection, runs a Rust Vulkan compute/graphics pass that estimates motion (luma gradient flow) and synthesizes in-between frames, then renders the result on a secure overlay SurfaceView.\n\n" +
                    "What to expect:\n" +
                    "• Perceived smoothness can go up, but the game's real logic FPS is unchanged.\n" +
                    "• Adds roughly one frame of latency and extra GPU load/heat.\n" +
                    "• The fullscreen overlay replaces the game's own output; touch pass-through is unlocked automatically via Shizuku when Frame Gen starts (or by the 120 FPS preset). Without it, HyperOS may block touches.\n" +
                    "• Fast UI text and fine particles may shimmer or smear.\n" +
                    "• Some multiplayer games treat screen overlays or capture as suspicious — check the game's rules before using it online.\n" +
                    "• HDR/DRM content will appear black while captured; stop frame gen when watching protected video.",
                color = TextDim,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }

        Spacer(Modifier.height(20.dp))
    }
}
