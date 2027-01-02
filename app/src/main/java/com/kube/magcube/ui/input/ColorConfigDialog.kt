package com.kube.magcube.ui.input

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kube.magcube.camera.CellPixelSampler
import com.kube.magcube.camera.CellSampleResult
import com.kube.magcube.camera.ColorScience
import com.kube.magcube.camera.ViewToImageMapper
import com.kube.magcube.core.model.StickerColor
import com.kube.magcube.ui.components.CloseGlyph
import com.kube.magcube.ui.components.KiriChamferKey
import com.kube.magcube.ui.components.KiriIconChamferButton
import com.kube.magcube.ui.theme.KiriColors
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min

/**
 * 「配置颜色」弹窗：
 * - 查看/微调 6 面基础色（赛级标准 / 经典高饱和 / 复古低饱和预设）
 * - 支持「相机实拍吸色校准 6 面中心色」（自动避开 45% Logo 环带实测当前灯光下的 6 色 CIE Lab 与 RGB）
 */
@Composable
fun ColorConfigDialog(
    colorConfig: ColorPaletteConfig,
    onUpdateSingleHex: (StickerColor, String) -> Unit,
    onApplyCameraCalibration: (Map<StickerColor, CellSampleResult>) -> Unit,
    onResetDefault: () -> Unit,
    onDismiss: () -> Unit
) {
    var cameraCalibMode by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KiriColors.BackdropScrim)
            .safeDrawingPadding()
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .background(KiriColors.Canvas)
                .border(2.dp, KiriColors.Ink)
        ) {
            // 标题栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .padding(start = 16.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (cameraCalibMode) "相机实拍吸色校准 · 6 中心" else "配置颜色 · PALETTE",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.sp,
                    color = KiriColors.Ink
                )
                KiriIconChamferButton(
                    contentDesc = "关闭配置颜色",
                    onClick = {
                        if (cameraCalibMode) cameraCalibMode = false else onDismiss()
                    }
                ) {
                    CloseGlyph()
                }
            }
            Box(modifier = Modifier.fillMaxWidth().height(2.dp).background(KiriColors.Ink))

            if (cameraCalibMode) {
                CameraEyedropperCalibrationPane(
                    initialConfig = colorConfig,
                    onComplete = { samples ->
                        onApplyCameraCalibration(samples)
                        cameraCalibMode = false
                    },
                    onCancel = { cameraCalibMode = false }
                )
            } else {
                PaletteOverviewPane(
                    colorConfig = colorConfig,
                    onStartCameraCalib = { cameraCalibMode = true },
                    onApplyPreset = { preset ->
                        preset.forEach { (c, hex) -> onUpdateSingleHex(c, hex) }
                    },
                    onResetDefault = onResetDefault,
                    onDismiss = onDismiss
                )
            }
        }
    }
}

@Composable
private fun PaletteOverviewPane(
    colorConfig: ColorPaletteConfig,
    onStartCameraCalib: () -> Unit,
    onApplyPreset: (Map<StickerColor, String>) -> Unit,
    onResetDefault: () -> Unit,
    onDismiss: () -> Unit
) {
    val presets: List<Pair<String, Map<StickerColor, String>>> = remember {
        listOf(
            "赛级标准" to StickerColor.entries.associateWith { it.defaultHex },
            "高饱和鲜明" to mapOf(
                StickerColor.W to "#FAFAFA",
                StickerColor.R to "#E51C23",
                StickerColor.G to "#00C853",
                StickerColor.Y to "#FFEA00",
                StickerColor.O to "#FF6D00",
                StickerColor.B to "#1565C0"
            ),
            "柔光荧光" to mapOf(
                StickerColor.W to "#F4F5F0",
                StickerColor.R to "#EA3A46",
                StickerColor.G to "#2ED560",
                StickerColor.Y to "#F8EE40",
                StickerColor.O to "#FF8524",
                StickerColor.B to "#2274EB"
            )
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 6 色实拍校准主入口
        KiriChamferKey(
            modifier = Modifier.fillMaxWidth(),
            dark = true,
            showCrimsonTriangle = true,
            height = 48.dp,
            contentDesc = "相机实拍吸色校准 6 面中心色",
            onClick = onStartCameraCalib
        ) {
            Text(
                text = "相机实拍吸色校准 6 面中心色",
                fontSize = 13.sp,
                fontWeight = FontWeight.Black,
                color = KiriColors.White
            )
        }

        Text(
            text = if (colorConfig.isCameraCalibrated) {
                "当前已启用实拍环境光 CIE Lab 基准（暖光/暗光下识别更准）。"
            } else {
                "若在暖黄灯光下红橙或白黄接近，建议用上方按钮实拍 6 个中心块做一次吸色校准。"
            },
            fontSize = 11.5.sp,
            lineHeight = 17.sp,
            color = KiriColors.InkSub
        )

        // 当前 6 色色卡展示
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val rows = StickerColor.entries.chunked(3)
            for (row in rows) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    for (sc in row) {
                        val hex = colorConfig.customHexColors[sc] ?: sc.defaultHex
                        val lab = colorConfig.calibratedLabs[sc]
                        val bg = Color(ColorScience.hexToRgbInt(hex))
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .border(2.dp, KiriColors.Ink)
                                .background(KiriColors.White)
                                .padding(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(34.dp)
                                    .background(bg)
                                    .border(1.dp, KiriColors.Ink.copy(alpha = 0.4f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "${sc.zhName} · ${sc.homeFace.symbol}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Black,
                                    color = if (sc.darkText) KiriColors.Ink else KiriColors.White
                                )
                            }
                            Text(
                                text = if (lab != null) "L${lab.l.toInt()} a${lab.a.toInt()} b${lab.b.toInt()}" else hex,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp,
                                color = KiriColors.InkSub,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        // 快速预设切换
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            presets.forEach { (name, map) ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp)
                        .border(1.5.dp, KiriColors.Ink)
                        .background(KiriColors.White)
                        .clickable(role = Role.Button) { onApplyPreset(map) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = name,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = KiriColors.Ink
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            KiriChamferKey(
                modifier = Modifier.weight(1f),
                dark = false,
                height = 44.dp,
                onClick = onResetDefault
            ) {
                Text("恢复默认", fontSize = 12.sp, fontWeight = FontWeight.Black, color = KiriColors.Ink)
            }
            KiriChamferKey(
                modifier = Modifier.weight(1f),
                dark = true,
                height = 44.dp,
                onClick = onDismiss
            ) {
                Text("完成", fontSize = 12.sp, fontWeight = FontWeight.Black, color = KiriColors.White)
            }
        }
    }
}

@Composable
private fun CameraEyedropperCalibrationPane(
    initialConfig: ColorPaletteConfig,
    onComplete: (Map<StickerColor, CellSampleResult>) -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current.density.coerceAtLeast(1f)

    var hasPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasPerm = it }

    if (!hasPerm) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("需要相机权限以实拍吸取 6 面中心色", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = KiriColors.Ink)
            KiriChamferKey(modifier = Modifier.fillMaxWidth(), dark = true, height = 44.dp, onClick = {
                launcher.launch(Manifest.permission.CAMERA)
            }) {
                Text("授予相机权限", fontSize = 12.sp, fontWeight = FontWeight.Black, color = KiriColors.White)
            }
        }
        return
    }

    var targetColor by remember { mutableStateOf(StickerColor.W) }
    val captured = remember { mutableStateMapOf<StickerColor, CellSampleResult>() }
    var previewSize by remember { mutableStateOf(IntSize(480, 320)) }
    var liveCenterSample by remember { mutableStateOf<CellSampleResult?>(null) }
    val latestSampleRef = remember { AtomicReference<CellSampleResult?>(null) }
    val latestPreviewSize by rememberUpdatedState(previewSize)
    val lastAnalyzeMs = remember { AtomicLong(0L) }

    val executor = remember {
        Executors.newSingleThreadExecutor { r -> Thread(r, "KubeCalibAnalyzer").apply { isDaemon = true } }
    }
    DisposableEffect(Unit) {
        onDispose { executor.shutdown() }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 6 色进度选择条
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            StickerColor.entries.forEach { sc ->
                val done = captured.containsKey(sc)
                val active = targetColor == sc
                val swatchRgb = captured[sc]?.previewRgb
                    ?: ColorScience.hexToRgbInt(initialConfig.customHexColors[sc] ?: sc.defaultHex)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .border(if (active) 2.5.dp else 1.5.dp, if (active) KiriColors.Crimson else KiriColors.Ink)
                        .background(Color(swatchRgb))
                        .clickable(role = Role.Button) { targetColor = sc },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (done) "${sc.zhName}✓" else sc.zhName,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Black,
                        color = if (sc.darkText) KiriColors.Ink else KiriColors.White
                    )
                }
            }
        }

        // 中央单格避 Logo 吸色取景器
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
                .background(Color(0xFF101216))
                .border(2.dp, KiriColors.Ink)
                .onSizeChanged { previewSize = it }
        ) {
            CameraXCompatPreview(
                lifecycleOwner = lifecycleOwner,
                executor = executor,
                onCameraBound = {},
                onAnalyzeFrame = { proxy ->
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastAnalyzeMs.get() < 80L) {
                        proxy.close()
                        return@CameraXCompatPreview
                    }
                    lastAnalyzeMs.set(now)
                    try {
                        val vw = latestPreviewSize.width.toFloat()
                        val vh = latestPreviewSize.height.toFloat()
                        if (vw < 32f || vh < 32f) return@CameraXCompatPreview
                        val boxSz = min(vw, vh) * 0.44f
                        val left = (vw - boxSz) * 0.5f
                        val top = (vh - boxSz) * 0.5f

                        val (cx, cy) = ViewToImageMapper.mapViewPointToImage(
                            vw * 0.5f, vh * 0.5f,
                            vw, vh, proxy.width, proxy.height, proxy.imageInfo.rotationDegrees
                        )
                        val (oIx, oIy) = ViewToImageMapper.mapViewPointToImage(
                            left, top,
                            vw, vh, proxy.width, proxy.height, proxy.imageInfo.rotationDegrees
                        )
                        val (uIx, uIy) = ViewToImageMapper.mapViewPointToImage(
                            left + boxSz, top,
                            vw, vh, proxy.width, proxy.height, proxy.imageInfo.rotationDegrees
                        )
                        val (vIx, vIy) = ViewToImageMapper.mapViewPointToImage(
                            left, top + boxSz,
                            vw, vh, proxy.width, proxy.height, proxy.imageInfo.rotationDegrees
                        )
                        val plane = proxy.planes[0]
                        val sample = CellPixelSampler.sampleFromRgbaBuffer(
                            buffer = plane.buffer,
                            width = proxy.width,
                            height = proxy.height,
                            rowStride = plane.rowStride,
                            pixelStride = plane.pixelStride,
                            cx = cx,
                            cy = cy,
                            ux = uIx - oIx,
                            uy = uIy - oIy,
                            vx = vIx - oIx,
                            vy = vIy - oIy,
                            excludeCenterLogo = true // 吸色校准同样避开 45% 中心 Logo 区
                        )
                        latestSampleRef.set(sample)
                        ContextCompat.getMainExecutor(context).execute {
                            liveCenterSample = sample
                        }
                    } finally {
                        proxy.close()
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            Canvas(modifier = Modifier.fillMaxSize()) {
                val boxSz = min(size.width, size.height) * 0.44f
                val left = (size.width - boxSz) * 0.5f
                val top = (size.height - boxSz) * 0.5f
                drawRect(
                    color = Color.White,
                    topLeft = Offset(left, top),
                    size = Size(boxSz, boxSz),
                    style = Stroke(width = 2.2f * density)
                )
                // 内圈 45% 避 Logo 提示框
                val logoSz = boxSz * 0.45f
                drawRect(
                    color = Color(0xFFFFD84D),
                    topLeft = Offset((size.width - logoSz) * 0.5f, (size.height - logoSz) * 0.5f),
                    size = Size(logoSz, logoSz),
                    style = Stroke(
                        width = 1.4f * density,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f), 0f)
                    )
                )
                val live = liveCenterSample
                if (live != null) {
                    val center = Offset(size.width * 0.5f, size.height * 0.5f)
                    drawCircle(Color.White, 12f * density, center)
                    drawCircle(Color(live.previewRgb), 10f * density, center)
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(KiriColors.Ink.copy(alpha = 0.82f))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "请将「${targetColor.zhName}色中心块」对准方框（已自动避开中心 Logo）",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = KiriColors.White
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            KiriChamferKey(
                modifier = Modifier.weight(1.2f),
                dark = true,
                showCrimsonTriangle = true,
                height = 46.dp,
                onClick = {
                    val sample = latestSampleRef.get() ?: return@KiriChamferKey
                    captured[targetColor] = sample
                    val next = StickerColor.entries.firstOrNull { !captured.containsKey(it) }
                    if (next != null) {
                        targetColor = next
                    }
                }
            ) {
                Text("吸取「${targetColor.zhName}色」", fontSize = 12.5.sp, fontWeight = FontWeight.Black, color = KiriColors.White)
            }

            KiriChamferKey(
                modifier = Modifier.weight(1f),
                dark = false,
                enabled = captured.isNotEmpty(),
                height = 46.dp,
                onClick = { onComplete(captured.toMap()) }
            ) {
                Text(
                    text = "应用(${captured.size}/6)",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Black,
                    color = KiriColors.Ink
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onCancel)
                .padding(vertical = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            Text("返回色卡总览", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = KiriColors.InkSub)
        }
    }
}
