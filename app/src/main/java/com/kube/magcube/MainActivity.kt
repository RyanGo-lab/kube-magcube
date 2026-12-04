package com.kube.magcube

import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.kube.magcube.ui.MagCubeScreen
import com.kube.magcube.ui.MagCubeViewModel

/**
 * 《磁方 · KUBE》主入口：
 * - Edge-to-Edge 全透明状态栏/导航栏（深色状态栏图标）
 * - 实时监听 Jetpack WindowManager 折叠屏展开态，配置变更不丢现场
 * - 引导态动态启用 FLAG_KEEP_SCREEN_ON
 */
class MainActivity : ComponentActivity() {

    private val viewModel: MagCubeViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 边缘到边缘透明沉浸 + 深色状态栏/导航栏图标
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )

        setContent {
            val config = LocalConfiguration.current
            var hasExpandedFoldFeature by remember { mutableStateOf(false) }

            LaunchedEffect(this@MainActivity) {
                WindowInfoTracker.getOrCreate(this@MainActivity)
                    .windowLayoutInfo(this@MainActivity)
                    .collect { info ->
                        hasExpandedFoldFeature = info.displayFeatures.any { feat ->
                            feat is FoldingFeature &&
                                (feat.state == FoldingFeature.State.FLAT || feat.state == FoldingFeature.State.HALF_OPENED)
                        }
                    }
            }

            // 折叠屏展开态或平板宽屏（>= 600dp 且宽高比非竖长条）自动激活双态布局
            val isFoldExpanded = hasExpandedFoldFeature || config.screenWidthDp >= 600

            MagCubeScreen(
                viewModel = viewModel,
                isFoldExpanded = isFoldExpanded,
                onKeepScreenOnChanged = { keepOn ->
                    if (keepOn) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }
            )
        }
    }
}
