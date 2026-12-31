package com.gamebooster.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.MovieFilter
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gamebooster.app.MainViewModel
import com.gamebooster.app.service.FrameGenState
import com.gamebooster.app.ui.screens.BoostScreen
import com.gamebooster.app.ui.screens.FrameGenScreen
import com.gamebooster.app.ui.screens.GamesScreen
import com.gamebooster.app.ui.screens.HomeScreen
import com.gamebooster.app.ui.screens.SettingsScreen
import com.gamebooster.app.ui.theme.DarkBg
import com.gamebooster.app.ui.theme.DarkSurface
import com.gamebooster.app.ui.theme.NeonGreen
import com.gamebooster.app.ui.theme.TextDim

enum class MainTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    BOOST("Boost", Icons.Rounded.Speed),
    GAMES("Games", Icons.Rounded.SportsEsports),
    FRAMEGEN("Frame Gen", Icons.Rounded.MovieFilter),
    MORE("More", Icons.Rounded.Tune)
}

@Composable
fun GameBoosterRoot(viewModel: MainViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var tab by rememberSaveable { mutableStateOf(MainTab.HOME) }

    val projectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            viewModel.startFrameGen(result.resultCode, data)
        } else {
            viewModel.logManual("Screen capture consent was not granted")
        }
    }

    val overlayLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { _ ->
        val granted = Settings.canDrawOverlays(context)
        viewModel.logManual(
            if (granted) "Overlay permission granted" else "Overlay permission still missing"
        )
    }

    val requestOverlay: () -> Unit = {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
            overlayLauncher.launch(intent)
        } catch (t: Throwable) {
            viewModel.logManual("Could not open overlay settings: ${t.message}")
        }
    }

    val requestProjection: () -> Unit = {
        try {
            val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                as MediaProjectionManager
            projectionLauncher.launch(manager.createScreenCaptureIntent())
        } catch (t: Throwable) {
            viewModel.logManual("Could not request screen capture: ${t.message}")
        }
    }

    val startFrameGen: () -> Unit = {
        if (!Settings.canDrawOverlays(context)) {
            viewModel.logManual("Overlay permission is required before starting Frame Gen")
            requestOverlay()
        } else if (state.settings.interpolationMode == com.gamebooster.app.data.InterpolationMode.OFF) {
            viewModel.logManual("Set a frame-gen multiplier (2×, 3×, 4× or Custom) before starting")
            tab = MainTab.FRAMEGEN
        } else {
            requestProjection()
        }
    }

    val stopFrameGen: () -> Unit = { viewModel.stopFrameGen() }

    Scaffold(
        containerColor = DarkBg,
        bottomBar = {
            NavigationBar(containerColor = DarkSurface, tonalElevation = 0.dp) {
                MainTab.values().forEach { item ->
                    NavigationBarItem(
                        selected = tab == item,
                        onClick = { tab = item },
                        icon = { Icon(item.icon, contentDescription = item.label) },
                        label = {
                            Text(
                                text = item.label,
                                fontSize = 10.sp,
                                maxLines = 1,
                                softWrap = false
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = NeonGreen,
                            selectedTextColor = NeonGreen,
                            indicatorColor = NeonGreen.copy(alpha = 0.14f),
                            unselectedIconColor = TextDim,
                            unselectedTextColor = TextDim
                        )
                    )
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (tab) {
                MainTab.HOME -> HomeScreen(
                    state = state,
                    viewModel = viewModel,
                    onNavigate = { tab = it },
                    onStartFrameGen = startFrameGen,
                    onStopFrameGen = stopFrameGen,
                    onRequestShizuku = { viewModel.requestShizukuPermission() }
                )
                MainTab.BOOST -> BoostScreen(
                    state = state,
                    viewModel = viewModel
                )
                MainTab.GAMES -> GamesScreen(
                    state = state,
                    viewModel = viewModel
                )
                MainTab.FRAMEGEN -> FrameGenScreen(
                    state = state,
                    viewModel = viewModel,
                    onStartFrameGen = startFrameGen,
                    onStopFrameGen = stopFrameGen,
                    onRequestOverlay = requestOverlay
                )
                MainTab.MORE -> SettingsScreen(
                    state = state,
                    viewModel = viewModel
                )
            }
        }
    }
}
