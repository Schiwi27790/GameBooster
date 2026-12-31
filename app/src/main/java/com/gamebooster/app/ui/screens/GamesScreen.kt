package com.gamebooster.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.gamebooster.app.MainViewModel
import com.gamebooster.app.data.GameMode
import com.gamebooster.app.data.GameProfile
import com.gamebooster.app.data.GameRepository
import com.gamebooster.app.data.InstalledApp
import com.gamebooster.app.data.InterpolationMode
import com.gamebooster.app.UiState
import com.gamebooster.app.ui.components.ChipRow
import com.gamebooster.app.ui.components.GhostButton
import com.gamebooster.app.ui.components.GlassCard
import com.gamebooster.app.ui.components.PageHeader
import com.gamebooster.app.ui.components.PrimaryButton
import com.gamebooster.app.ui.components.SectionTitle
import com.gamebooster.app.ui.components.SelectChip
import com.gamebooster.app.ui.components.ToggleLine
import com.gamebooster.app.ui.theme.BorderDim
import com.gamebooster.app.ui.theme.DarkCard
import com.gamebooster.app.ui.theme.DarkCardAlt
import com.gamebooster.app.ui.theme.NeonCyan
import com.gamebooster.app.ui.theme.NeonGreen
import com.gamebooster.app.ui.theme.NeonRed
import com.gamebooster.app.ui.theme.TextDim

@Composable
fun GamesScreen(
    state: UiState,
    viewModel: MainViewModel
) {
    val context = LocalContext.current
    var editingApp by remember { mutableStateOf<InstalledApp?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        PageHeader(
            title = "Games",
            subtitle = "Per-game boost profiles (Game Mode, FPS, refresh, cleanup)"
        )

        GlassCard {
            ToggleLine(
                title = "Show all installed apps",
                subtitle = "${state.apps.count { it.isGame }} games detected · enable to add any app",
                checked = state.settings.showAllApps,
                onCheckedChange = { viewModel.setShowAllApps(it) }
            )
        }

        Spacer(Modifier.height(10.dp))

        if (state.apps.isEmpty()) {
            GlassCard {
                Text(
                    text = "No launchable apps found yet. Enable \"Show all installed apps\" above to list every app on the device.",
                    color = TextDim,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 20.dp)
            ) {
                items(state.apps, key = { it.packageName }) { app ->
                    val saved = state.profiles.firstOrNull { it.packageName == app.packageName }
                    AppRow(
                        app = app,
                        saved = saved,
                        onEdit = { editingApp = app },
                        onLaunch = {
                            if (!GameRepository.launch(context, app.packageName)) {
                                viewModel.logManual("Could not launch ${app.label}")
                            } else {
                                viewModel.logManual("Launched ${app.label}")
                            }
                        }
                    )
                }
            }
        }
    }

    editingApp?.let { app ->
        ProfileEditorDialog(
            app = app,
            initialProfile = viewModel.profileFor(app.packageName),
            hasProfile = state.profiles.any { it.packageName == app.packageName },
            onDismiss = { editingApp = null },
            onSave = { profile ->
                viewModel.saveProfile(profile)
                editingApp = null
            },
            onApply = { profile ->
                viewModel.applyProfile(profile)
                editingApp = null
            },
            onDelete = {
                viewModel.deleteProfile(app.packageName)
                editingApp = null
            }
        )
    }
}

@Composable
private fun AppRow(
    app: InstalledApp,
    saved: GameProfile?,
    onEdit: () -> Unit,
    onLaunch: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onEdit),
        shape = RoundedCornerShape(16.dp),
        color = DarkCard,
        border = BorderStroke(1.dp, if (saved != null) NeonGreen.copy(alpha = 0.45f) else BorderDim)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(DarkCardAlt),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = app.label.take(1).uppercase(),
                    color = if (app.isGame) NeonGreen else NeonCyan,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.label,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = app.packageName,
                    color = TextDim,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (saved != null) {
                    Text(
                        text = "${saved.targetFps} fps · ${saved.gameMode.label} · ${saved.downscaleFactor}× · ${saved.interpolationMode.label}",
                        color = NeonCyan,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            TextButton(onClick = onLaunch) {
                Text("Launch", color = NeonGreen, fontSize = 12.sp)
            }
            TextButton(onClick = onEdit) {
                Text("Edit", color = NeonCyan, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun ProfileEditorDialog(
    app: InstalledApp,
    initialProfile: GameProfile,
    hasProfile: Boolean,
    onDismiss: () -> Unit,
    onSave: (GameProfile) -> Unit,
    onApply: (GameProfile) -> Unit,
    onDelete: () -> Unit
) {
    var profile by remember(app.packageName) { mutableStateOf(initialProfile) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = DarkCard,
            border = BorderStroke(1.dp, BorderDim)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp)
            ) {
                Text(
                    text = app.label,
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = app.packageName,
                    color = TextDim,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )

                SectionTitle("Target FPS")
                ChipRow {
                    listOf(60, 90, 120, 144).forEach { fps ->
                        SelectChip(
                            label = "$fps",
                            selected = profile.targetFps == fps,
                            onClick = { profile = profile.copy(targetFps = fps) }
                        )
                    }
                }

                SectionTitle("Android Game Mode")
                ChipRow {
                    GameMode.values().forEach { mode ->
                        SelectChip(
                            label = mode.label,
                            selected = profile.gameMode == mode,
                            onClick = { profile = profile.copy(gameMode = mode) }
                        )
                    }
                }

                SectionTitle("Resolution scale")
                ChipRow {
                    listOf(
                        1.0f to "Native",
                        0.75f to "0.75×",
                        0.5f to "0.5×"
                    ).forEach { (factor, label) ->
                        SelectChip(
                            label = label,
                            selected = kotlin.math.abs(profile.downscaleFactor - factor) < 0.01f,
                            onClick = { profile = profile.copy(downscaleFactor = factor) }
                        )
                    }
                }

                SectionTitle("Frame-gen hint")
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
                            selected = profile.interpolationMode == mode,
                            onClick = { profile = profile.copy(interpolationMode = mode) },
                            accent = NeonCyan
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                ToggleLine(
                    title = "Thermal-aware boosting",
                    subtitle = "Keep profile conservative when the battery is hot",
                    checked = profile.enableThermalThrottle,
                    onCheckedChange = { profile = profile.copy(enableThermalThrottle = it) }
                )
                ToggleLine(
                    title = "Network optimization",
                    subtitle = "Prefer lower-latency network settings",
                    checked = profile.enableNetworkOptimization,
                    onCheckedChange = { profile = profile.copy(enableNetworkOptimization = it) }
                )
                ToggleLine(
                    title = "Background cleanup",
                    subtitle = "Run am kill-all before applying",
                    checked = profile.enableBackgroundCleanup,
                    onCheckedChange = { profile = profile.copy(enableBackgroundCleanup = it) }
                )
                ToggleLine(
                    title = "Profile enabled",
                    checked = profile.isEnabled,
                    onCheckedChange = { profile = profile.copy(isEnabled = it) }
                )

                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PrimaryButton(
                        text = "Save",
                        onClick = { onSave(profile) },
                        modifier = Modifier.weight(1f)
                    )
                    PrimaryButton(
                        text = "Apply",
                        onClick = { onApply(profile) },
                        modifier = Modifier.weight(1f),
                        color = NeonCyan
                    )
                }
                if (hasProfile) {
                    Spacer(Modifier.height(8.dp))
                    GhostButton(
                        text = "Delete profile",
                        onClick = onDelete,
                        modifier = Modifier.fillMaxWidth(),
                        color = NeonRed
                    )
                }
                Spacer(Modifier.height(4.dp))
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Close", color = TextDim, fontSize = 13.sp)
                }
            }
        }
    }
}
