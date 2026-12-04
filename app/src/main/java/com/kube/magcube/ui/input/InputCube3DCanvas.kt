package com.kube.magcube.ui.input

import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kube.magcube.camera.CellKey
import com.kube.magcube.camera.FlipArrowDirection
import com.kube.magcube.camera.FlipTransitionPlan
import com.kube.magcube.camera.LabColorResolver
import com.kube.magcube.camera.ScanRouteGuide
import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.Mat4
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.Quat
import com.kube.magcube.core.model.StickerColor
import com.kube.magcube.render.FinishMode
import com.kube.magcube.render.InputCubeGLRenderer
import com.kube.magcube.render.InputCubeProjectionSnapshot
import com.kube.magcube.render.MsaaEglConfigChooser
import com.kube.magcube.ui.theme.KiriColors
import kotlin.math.roundToInt

private data class ProjectedHitCell(
    val cell: CellKey,
    val pts: Array<Offset>,
    val depth: Float
)

/**
 * 同源 OpenGL ES 3.0 Florian Cut 高定 3D 魔方交互视图：
 * - 100% 复用 Round 1 OpenGL ES 3.0 着色器（Void 纯镂空无球轴、长方体真比例、亮瓷白底）
 * - 默认俯角 16° + 水平偏角 14° 自然微斜立体视角，相邻已扫面彩色边缘清晰可见
 * - 支持 150ms 停顿 + 900ms (90°) / 1300ms (180° 两拍微顿) FastOutSlowIn 教学级慢速翻面动画
 * - 废弃弯钩细线箭头，改用醒目粗大直向动态脉冲箭头（← / ↓ / ↑↑）+ 手部直白大字指引
 */
@Composable
fun InputCube3DCanvas(
    puzzleId: PuzzleId,
    faces: Map<Face, List<StickerColor?>>,
    customHexColors: Map<StickerColor, String>,
    selectedCell: CellKey?,
    highlightCells: List<CellKey>,
    focusFace: Face?,
    focusNonce: Int = 0,
    finishMode: FinishMode = FinishMode.MATTE,
    activeScanFace: Face? = null,
    liveFaceColors: List<StickerColor?>? = null,
    faceOutlineColor: Color? = null,
    flipTransition: FlipTransitionPlan? = null,
    flipTransitionNonce: Int = 0,
    cameraRotateDurationMs: Float = 750f,
    directionBannerDirection: FlipArrowDirection? = null,
    directionBannerText: String? = null,
    showDirectionBanner: Boolean = false,
    interactive: Boolean = true,
    allowCellClick: Boolean = true,
    onlyClickFace: Face? = null,
    onCellClick: (CellKey) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current.density.coerceAtLeast(1f)
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }
    var projectionSnapshot by remember { mutableStateOf<InputCubeProjectionSnapshot?>(null) }

    val initialQuat = remember(puzzleId) {
        if (focusFace != null) ScanRouteGuide.faceViewQuat(focusFace) else Quat.HOME_Q
    }

    val renderer = remember {
        InputCubeGLRenderer(
            initialPuzzleId = puzzleId,
            initialQuat = initialQuat,
            requestRenderCallback = { glViewRef?.requestRender() },
            onProjectionSnapshot = { snap ->
                mainHandler.post { projectionSnapshot = snap }
            }
        )
    }

    LaunchedEffect(puzzleId, faces, customHexColors, finishMode, activeScanFace, liveFaceColors) {
        renderer.updateSceneState(
            puzzleId = puzzleId,
            faces = faces,
            customColors = customHexColors,
            finish = finishMode,
            scanFace = activeScanFace,
            liveColors = liveFaceColors
        )
    }

    // 播放教学级慢速翻面动画（含重播翻面）
    LaunchedEffect(flipTransitionNonce) {
        val plan = flipTransition
        if (flipTransitionNonce > 0 && plan != null) {
            renderer.playFlipTransition(plan)
        }
    }

    // 主动回正 / 切换模型或切面（与全局镜头旋转时长同步）
    LaunchedEffect(focusFace, focusNonce) {
        val target = focusFace ?: return@LaunchedEffect
        val plan = flipTransition
        if (flipTransitionNonce > 0 && plan != null && plan.toFace == target) {
            if (focusNonce > flipTransitionNonce) {
                renderer.animateToQuat(ScanRouteGuide.faceViewQuat(target), durationMs = cameraRotateDurationMs)
            }
        } else {
            renderer.animateToQuat(ScanRouteGuide.faceViewQuat(target), durationMs = cameraRotateDurationMs)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    glViewRef?.onResume()
                    glViewRef?.requestRender()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    glViewRef?.onPause()
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(obs)
            glViewRef?.queueEvent { renderer.releaseResources() }
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "pulse3d")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.28f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 680, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    val latestOnCellClick by rememberUpdatedState(onCellClick)
    val latestFocusFace by rememberUpdatedState(focusFace)
    val latestOnlyClickFace by rememberUpdatedState(onlyClickFace)
    val hitBuffer = remember { ArrayList<ProjectedHitCell>(64) }
    val highlightSet = remember(highlightCells) { highlightCells.toSet() }

    Box(modifier = modifier) {
        // 1. 底层同源 OpenGL ES 3.0 Florian Cut 高定 3D 魔方
        AndroidView(
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    setEGLContextClientVersion(3)
                    setEGLConfigChooser(MsaaEglConfigChooser())
                    setRenderer(renderer)
                    renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                    preserveEGLContextOnPause = true
                    glViewRef = this
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // 2. 上层轻量透明交互 + 3D 面框描边（青/亮橙）+ 选格/脉冲高亮层
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (interactive) {
                        Modifier.pointerInput(puzzleId) {
                            detectDragGestures(
                                onDragStart = { renderer.onDragStart() },
                                onDragEnd = { renderer.onDragEnd() },
                                onDragCancel = { renderer.onDragEnd() },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    renderer.onDragDelta(dragAmount.x / density, dragAmount.y / density)
                                }
                            )
                        }
                    } else {
                        Modifier
                    }
                )
                .then(
                    if (interactive) {
                        Modifier.pointerInput(puzzleId, allowCellClick) {
                            detectTapGestures(
                                onDoubleTap = {
                                    val target = latestFocusFace
                                    if (target != null) {
                                        renderer.animateToQuat(ScanRouteGuide.faceViewQuat(target), 380f)
                                    } else {
                                        renderer.animateToQuat(Quat.HOME_Q, 380f)
                                    }
                                },
                                onTap = { tapOffset ->
                                    if (!allowCellClick) return@detectTapGestures
                                    val filterFace = latestOnlyClickFace
                                    for (i in hitBuffer.indices.reversed()) {
                                        val item = hitBuffer[i]
                                        if (filterFace != null && item.cell.face != filterFace) continue
                                        if (isPointInQuad(tapOffset, item.pts)) {
                                            latestOnCellClick(item.cell)
                                            break
                                        }
                                    }
                                }
                            )
                        }
                    } else {
                        Modifier
                    }
                )
        ) {
            val snap = projectionSnapshot ?: return@Canvas
            val w = size.width
            val h = size.height
            if (w < 16f || h < 16f) return@Canvas

            val pid = snap.puzzleId
            val unit = snap.unit
            val hx = pid.nx * 0.5f * unit
            val hy = pid.ny * 0.5f * unit
            val hz = pid.nz * 0.5f * unit
            val mvp = snap.mvpWorld
            val rot = snap.rotMat

            fun projectWorld(wx: Float, wy: Float, wz: Float): Pair<Offset, Float> {
                val p = Mat4.project(mvp, floatArrayOf(wx, wy, wz), w, h)
                return Offset(p[0], p[1]) to p[2]
            }

            val newHits = ArrayList<ProjectedHitCell>(54)
            for (face in Face.STANDARD_ORDER) {
                val nzCam = rot[2] * face.ax + rot[6] * face.ay + rot[10] * face.az
                if (nzCam <= 0.08f) continue

                val basis = faceBasis(face, hx, hy, hz)
                val (rows, cols) = pid.faceDims(face)
                val pad = 0.04f

                for (r in 0 until rows) {
                    for (c in 0 until cols) {
                        if (LabColorResolver.isVoidCenter(pid, r, c)) continue
                        val u0 = -1f + 2f * (c + pad) / cols
                        val u1 = -1f + 2f * (c + 1f - pad) / cols
                        val v0 = -1f + 2f * (r + pad) / rows
                        val v1 = -1f + 2f * (r + 1f - pad) / rows
                        val corners = arrayOf(u0 to v0, u1 to v0, u1 to v1, u0 to v1)
                        var depthSum = 0f
                        val pts = Array(4) { ci ->
                            val (uu, vv) = corners[ci]
                            val wx = basis.origin[0] + basis.uHalf[0] * uu + basis.vHalf[0] * vv + face.ax * 0.015f
                            val wy = basis.origin[1] + basis.uHalf[1] * uu + basis.vHalf[1] * vv + face.ay * 0.015f
                            val wz = basis.origin[2] + basis.uHalf[2] * uu + basis.vHalf[2] * vv + face.az * 0.015f
                            val (off, ndcZ) = projectWorld(wx, wy, wz)
                            depthSum += ndcZ
                            off
                        }
                        newHits.add(ProjectedHitCell(CellKey(face, r, c), pts, depthSum * 0.25f))
                    }
                }
            }
            newHits.sortByDescending { it.depth }
            hitBuffer.clear()
            hitBuffer.addAll(newHits)

            // 1) 当前待扫面外框描边（待机青色 #00D4FF / 锁定亮橙 #FF7A00）
            val scanF = activeScanFace
            val outlineCol = faceOutlineColor
            if (scanF != null && outlineCol != null) {
                val nzCam = rot[2] * scanF.ax + rot[6] * scanF.ay + rot[10] * scanF.az
                if (nzCam > 0.06f) {
                    val basis = faceBasis(scanF, hx, hy, hz)
                    val expand = 1.035f
                    val corners = arrayOf(
                        -expand to -expand,
                        expand to -expand,
                        expand to expand,
                        -expand to expand
                    )
                    val facePts = Array(4) { ci ->
                        val (uu, vv) = corners[ci]
                        val wx = basis.origin[0] + basis.uHalf[0] * uu + basis.vHalf[0] * vv + scanF.ax * 0.03f
                        val wy = basis.origin[1] + basis.uHalf[1] * uu + basis.vHalf[1] * vv + scanF.ay * 0.03f
                        val wz = basis.origin[2] + basis.uHalf[2] * uu + basis.vHalf[2] * vv + scanF.az * 0.03f
                        projectWorld(wx, wy, wz).first
                    }
                    val path = quadPath(facePts)
                    drawPath(path, outlineCol.copy(alpha = 0.24f), style = Stroke(width = 7.5f * density, join = StrokeJoin.Round))
                    drawPath(path, outlineCol, style = Stroke(width = 3.0f * density, join = StrokeJoin.Round))
                }
            }

            // 2) 低置信度可疑格脉冲高亮 & 当前选中格高亮
            for (item in newHits) {
                val isSuspicious = item.cell in highlightSet
                val isSelected = item.cell == selectedCell
                if (!isSuspicious && !isSelected) continue
                val path = quadPath(item.pts)

                if (isSuspicious) {
                    drawPath(path, KiriColors.Crimson.copy(alpha = 0.26f * pulse))
                    drawPath(
                        path,
                        KiriColors.Crimson.copy(alpha = 0.55f + 0.45f * pulse),
                        style = Stroke(width = 3.2f * density, join = StrokeJoin.Miter)
                    )
                    val center = Offset(
                        (item.pts[0].x + item.pts[1].x + item.pts[2].x + item.pts[3].x) * 0.25f,
                        (item.pts[0].y + item.pts[1].y + item.pts[2].y + item.pts[3].y) * 0.25f
                    )
                    drawCircle(KiriColors.Crimson, 5.2f * density * (0.9f + 0.2f * pulse), center)
                }

                if (isSelected) {
                    drawPath(path, KiriColors.Ink, style = Stroke(width = 3.6f * density, join = StrokeJoin.Miter))
                    drawPath(path, KiriColors.Crimson, style = Stroke(width = 1.9f * density, join = StrokeJoin.Miter))
                }
            }
        }

        // 3. 粗大直向动态脉冲箭头 + 直白大字方向横幅（100% 匹配手部实际推动方向）
        if (showDirectionBanner && directionBannerDirection != null && !directionBannerText.isNullOrBlank()) {
            BoldDirectionalPulseBanner(
                direction = directionBannerDirection,
                headline = directionBannerText,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            )
        }
    }
}

/**
 * 粗大醒目直向脉冲箭头（← / ↓ / ↑↑）+ 直白大字提示胶囊，带周期性方向位移动效。
 */
@Composable
private fun BoldDirectionalPulseBanner(
    direction: FlipArrowDirection,
    headline: String,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current.density.coerceAtLeast(1f)
    val inf = rememberInfiniteTransition(label = "dirPulse")
    val shift by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 680, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dirShift"
    )

    val offsetPx = when (direction) {
        FlipArrowDirection.TURN_LEFT_90 -> IntOffset((-7f * shift * density).roundToInt(), 0)
        FlipArrowDirection.FLIP_UP_90 -> IntOffset(0, (-6f * shift * density).roundToInt())
    }

    Row(
        modifier = modifier
            .background(KiriColors.Ink.copy(alpha = 0.92f))
            .border(2.dp, Color(0xFFFF7A00))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Canvas(
            modifier = Modifier
                .size(28.dp)
                .offset { offsetPx }
        ) {
            val w = size.width
            val h = size.height
            val strokeW = 3.6f * density
            val arrowCol = Color(0xFFFF7A00)

            when (direction) {
                FlipArrowDirection.TURN_LEFT_90 -> {
                    // 粗大水平向左箭头 ←
                    val cy = h * 0.5f
                    drawLine(arrowCol, Offset(w * 0.88f, cy), Offset(w * 0.16f, cy), strokeW, StrokeCap.Square)
                    val head = Path().apply {
                        moveTo(w * 0.44f, h * 0.22f)
                        lineTo(w * 0.14f, cy)
                        lineTo(w * 0.44f, h * 0.78f)
                    }
                    drawPath(head, arrowCol, style = Stroke(strokeW, cap = StrokeCap.Square, join = StrokeJoin.Miter))
                }

                FlipArrowDirection.FLIP_UP_90 -> {
                    // 粗大垂直向上箭头 ↑
                    val cx = w * 0.5f
                    drawLine(arrowCol, Offset(cx, h * 0.88f), Offset(cx, h * 0.16f), strokeW, StrokeCap.Square)
                    val head = Path().apply {
                        moveTo(w * 0.22f, h * 0.44f)
                        lineTo(cx, h * 0.14f)
                        lineTo(w * 0.78f, h * 0.44f)
                    }
                    drawPath(head, arrowCol, style = Stroke(strokeW, cap = StrokeCap.Square, join = StrokeJoin.Miter))
                }
            }
        }

        Text(
            text = headline,
            fontSize = 15.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 0.8.sp,
            color = KiriColors.White
        )
    }
}

private data class Face3DBasis(
    val origin: FloatArray,
    val uHalf: FloatArray,
    val vHalf: FloatArray
)

private fun faceBasis(face: Face, hx: Float, hy: Float, hz: Float): Face3DBasis = when (face) {
    Face.U -> Face3DBasis(floatArrayOf(0f, hy, 0f), floatArrayOf(hx, 0f, 0f), floatArrayOf(0f, 0f, hz))
    Face.R -> Face3DBasis(floatArrayOf(hx, 0f, 0f), floatArrayOf(0f, 0f, -hz), floatArrayOf(0f, -hy, 0f))
    Face.F -> Face3DBasis(floatArrayOf(0f, 0f, hz), floatArrayOf(hx, 0f, 0f), floatArrayOf(0f, -hy, 0f))
    Face.D -> Face3DBasis(floatArrayOf(0f, -hy, 0f), floatArrayOf(hx, 0f, 0f), floatArrayOf(0f, 0f, -hz))
    Face.L -> Face3DBasis(floatArrayOf(-hx, 0f, 0f), floatArrayOf(0f, 0f, hz), floatArrayOf(0f, -hy, 0f))
    Face.B -> Face3DBasis(floatArrayOf(0f, 0f, -hz), floatArrayOf(-hx, 0f, 0f), floatArrayOf(0f, -hy, 0f))
}

private fun quadPath(pts: Array<Offset>): Path = Path().apply {
    moveTo(pts[0].x, pts[0].y)
    lineTo(pts[1].x, pts[1].y)
    lineTo(pts[2].x, pts[2].y)
    lineTo(pts[3].x, pts[3].y)
    close()
}

private fun isPointInQuad(p: Offset, pts: Array<Offset>): Boolean {
    var pos = 0
    var neg = 0
    for (i in 0 until 4) {
        val a = pts[i]
        val b = pts[(i + 1) % 4]
        val cross = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)
        if (cross > 0f) pos++ else if (cross < 0f) neg++
    }
    return pos == 0 || neg == 0
}
