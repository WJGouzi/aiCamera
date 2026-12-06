package com.aicamera.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.aicamera.app.lut.LutRepository
import com.aicamera.app.storage.AppSettingsStore
import com.aicamera.app.theme.AiCameraTheme
import com.aicamera.app.theme.CameraThemes
import com.aicamera.app.theme.LocalCameraTheme
import com.aicamera.app.ui.CameraScreen
import com.aicamera.app.ui.LutLibraryScreen
import com.aicamera.app.ui.SettingsScreen

private enum class AppScreen {
    CAMERA,
    SETTINGS,
    LUT_LIBRARY
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settingsStore = AppSettingsStore(applicationContext)
        val lutRepository = LutRepository(applicationContext)

        setContent {
            var settings by remember { mutableStateOf(settingsStore.load()) }
            var currentScreen by remember { mutableStateOf(AppScreen.CAMERA) }
            var activeLutId by remember { mutableStateOf(lutRepository.getActiveStyleId()) }
            var lutCatalogRevision by remember { mutableIntStateOf(0) }
            var hasCameraPermission by remember {
                mutableStateOf(
                    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED
                )
            }

            // 跟随当前 4 套主题实时同步状态栏深浅色图标
            val activeTheme = CameraThemes.of(settings.themeId)
            LaunchedEffect(activeTheme.isLight) {
                if (activeTheme.isLight) {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
                        navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    )
                } else {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
                        navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    )
                }
            }

            val permissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission()
            ) { granted ->
                hasCameraPermission = granted
            }

            LaunchedEffect(Unit) {
                if (!hasCameraPermission) {
                    permissionLauncher.launch(Manifest.permission.CAMERA)
                }
            }

            AiCameraTheme(themeId = settings.themeId) {
                val theme = LocalCameraTheme.current
                BackHandler(enabled = currentScreen != AppScreen.CAMERA) {
                    currentScreen = AppScreen.CAMERA
                }
                when {
                    !hasCameraPermission -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(theme.chromeBg)
                                .padding(32.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "需要相机权限才能拍照",
                                color = theme.textPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "aiCamera 离线即可使用，不会上传你的相册",
                                color = theme.textSecondary,
                                fontSize = 13.sp
                            )
                            Spacer(modifier = Modifier.height(22.dp))
                            Button(
                                onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                                shape = RoundedCornerShape(20.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = theme.accent,
                                    contentColor = theme.onAccent
                                )
                            ) {
                                Text(text = "授予相机权限", fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    currentScreen == AppScreen.SETTINGS -> {
                        SettingsScreen(
                            settings = settings,
                            onUpdate = { next ->
                                settings = next
                                settingsStore.save(next)
                            },
                            onBack = { currentScreen = AppScreen.CAMERA }
                        )
                    }

                    currentScreen == AppScreen.LUT_LIBRARY -> {
                        LutLibraryScreen(
                            repository = lutRepository,
                            activeStyleId = activeLutId,
                            onSelectAndApply = { styleId ->
                                activeLutId = styleId
                                lutRepository.setActiveStyleId(styleId)
                                lutCatalogRevision++
                            },
                            onStylesChanged = {
                                activeLutId = lutRepository.getActiveStyleId()
                                lutCatalogRevision++
                            },
                            onBack = { currentScreen = AppScreen.CAMERA }
                        )
                    }

                    else -> {
                        CameraScreen(
                            settings = settings,
                            lutRepository = lutRepository,
                            activeLutId = activeLutId,
                            lutCatalogRevision = lutCatalogRevision,
                            onActiveLutChanged = { nextId ->
                                activeLutId = nextId
                                lutRepository.setActiveStyleId(nextId)
                            },
                            onOpenLutLibrary = { currentScreen = AppScreen.LUT_LIBRARY },
                            onOpenSettings = { currentScreen = AppScreen.SETTINGS },
                            onTokenUsed = { tokens ->
                                settings = settingsStore.recordUsage(tokens)
                            }
                        )
                    }
                }
            }
        }
    }
}
