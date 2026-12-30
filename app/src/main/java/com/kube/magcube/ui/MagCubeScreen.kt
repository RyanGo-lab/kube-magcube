package com.kube.magcube.ui

import android.opengl.GLSurfaceView
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.kube.magcube.core.model.Move
import com.kube.magcube.core.model.PatternEntry
import com.kube.magcube.render.CubeGLRenderer
import com.kube.magcube.render.CubeLayerSwipePicker
import com.kube.magcube.render.FoldLayoutMode
import com.kube.magcube.render.LayerHitInfo
import com.kube.magcube.render.MsaaEglConfigChooser
import com.kube.magcube.render.RenderQuality
import com.kube.magcube.render.ResolvedLayerSwipe
import com.kube.magcube.render.StageCameraSnapshot
import com.kube.magcube.render.StageViewport
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import com.kube.magcube.ui.components.ChevronGlyph
import com.kube.magcube.ui.components.CloseGlyph
import com.kube.magcube.ui.components.DiamondScrubTrack
import com.kube.magcube.ui.components.GuideArrow3DOverlay
import com.kube.magcube.ui.components.KiriChamferKey
import com.kube.magcube.ui.components.KiriCubeGlyph
import com.kube.magcube.ui.components.KiriIconChamferButton
import com.kube.magcube.ui.components.KiriSettingsGlyph
import com.kube.magcube.ui.components.KiriToastBanner
import com.kube.magcube.ui.components.MagMovePlaque
import com.kube.magcube.ui.components.PlayPauseGlyph
import com.kube.magcube.ui.input.ColorConfigDialog
import com.kube.magcube.ui.input.InputOverlayScreen
import com.kube.magcube.ui.theme.KiriColors
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 《磁方 · KUBE》主舞台 Screen：
 * - 底层全屏离轴移轴 OpenGL ES 3.0 画布（RENDERMODE_WHEN_DIRTY + 4×MSAA 降级）
 * - 中层 Compose Canvas 3D 空间投影弧形箭头层
 * - 顶层三栏严格对称顶栏 (52dp / 1fr / 52dp) + 舞台交互层 + 倾斜 -6° 切角键坞
 * - 折叠屏展开态自动支持「左右 6:4（无中轴分割线）」与「居中上下」
 */
@Composable
fun MagCubeScreen(
    viewModel: MagCubeViewModel,
    isFoldExpanded: Boolean,
    onKeepScreenOnChanged: (Boolean) -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val arrowSnapshot by viewModel.arrowSnapshot.collectAsState()
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val isFoldSplit = isFoldExpanded && state.foldLayoutMode == FoldLayoutMode.SPLIT
    val isFoldCenter = isFoldExpanded && state.foldLayoutMode == FoldLayoutMode.CENTER

    // 引导态或相机录入态保持常亮屏，退出恢复
    LaunchedEffect(state.isGuiding, state.inputOpen) {
        onKeepScreenOnChanged(state.isGuiding || state.inputOpen)
    }

    // 返回键逐层分级收起：配色弹窗 -> 录入页 -> 选型/花式展厅 -> 设置抽屉 -> 花式预览 -> 引导模式
    BackHandler(
        enabled = state.colorConfigDialogOpen ||
            state.inputOpen ||
            state.galleryOpen ||
            state.settingsOpen ||
            state.previewingPattern != null ||
            state.isGuiding
    ) {
        when {
            state.colorConfigDialogOpen -> viewModel.closeColorConfigDialog()
            state.inputOpen -> viewModel.closeInput()
            state.galleryOpen -> viewModel.closeGallery()
            state.settingsOpen -> viewModel.closeSettings()
            state.previewingPattern != null -> viewModel.exitPatternPreview()
            state.isGuiding -> viewModel.exitGuide()
        }
    }

    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }
    var appWidthPx by remember { mutableStateOf(1080f) }
    var appHeightPx by remember { mutableStateOf(2400f) }
    val suspendMainStageGL = state.inputOpen || state.colorConfigDialogOpen
    val latestSuspendGL by rememberUpdatedState(suspendMainStageGL)

    // 打开录入页或实拍配色校准时暂停主舞台 OpenGL 渲染并隐藏 Surface，杜绝与 CameraX PreviewView 穿透冲突；返回即秒恢复
    LaunchedEffect(suspendMainStageGL, glViewRef) {
        val view = glViewRef ?: return@LaunchedEffect
        if (suspendMainStageGL) {
            view.onPause()
            view.visibility = View.INVISIBLE
        } else {
            view.visibility = View.VISIBLE
            view.onResume()
            view.requestRender()
        }
    }

    val renderer = remember {
        CubeGLRenderer(
            modelRef = viewModel.modelRef,
            requestRenderCallback = { glViewRef?.requestRender() },
            onArrowSnapshot = { snap -> viewModel.onArrowSnapshotFromGL(snap) }
        )
    }

    // 画质切换时动态调整 GLSurfaceView 表面分辨率（1080P / 2K / 4K）
    LaunchedEffect(state.renderQuality, appWidthPx, appHeightPx, glViewRef) {
        val view = glViewRef ?: return@LaunchedEffect
        val w = appWidthPx.roundToInt()
        val h = appHeightPx.roundToInt()
        if (w < 64 || h < 64) return@LaunchedEffect
        val scale = min(1f, state.renderQuality.dprCap / density.density.coerceAtLeast(1f))
        val targetW = (w * scale).roundToInt().coerceAtLeast(120)
        val targetH = (h * scale).roundToInt().coerceAtLeast(120)
        view.holder.setFixedSize(targetW, targetH)
        view.requestRender()
    }

    // 生命周期联动：切后台立即暂停 GL 渲染线程、停止演播并释放音频资源
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    if (!latestSuspendGL) {
                        glViewRef?.onResume()
                        glViewRef?.requestRender()
                    }
                }
                Lifecycle.Event.ON_PAUSE -> {
                    viewModel.onAppBackground()
                    glViewRef?.onPause()
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            glViewRef?.queueEvent { renderer.releaseResources() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KiriColors.Canvas)
            .onGloballyPositioned { coords ->
                appWidthPx = coords.size.width.toFloat().coerceAtLeast(120f)
                appHeightPx = coords.size.height.toFloat().coerceAtLeast(120f)
            }
    ) {
        // 1. 底层全屏 OpenGL ES 3.0 离轴零裁切画布
        AndroidView(
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    setEGLContextClientVersion(3)
                    setEGLConfigChooser(MsaaEglConfigChooser())
                    setRenderer(renderer)
                    renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                    preserveEGLContextOnPause = true
                    glViewRef = this
                    viewModel.attachRenderer(renderer) { requestRender() }
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // 2. 中层 3D 空间投影矢量引导箭头
        GuideArrow3DOverlay(
            snapshot = arrowSnapshot,
            modifier = Modifier.fillMaxSize()
        )

        // 3. 顶层 UI 壳（严格 Edge-to-Edge 安全区适配）
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
        ) {
            // 严格三栏对称顶栏 (52dp / 1fr / 52dp)，零额外按钮、零角标
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(modifier = Modifier.width(52.dp), contentAlignment = Alignment.CenterStart) {
                    KiriIconChamferButton(
                        contentDesc = "切换魔方形态：${state.puzzleId.badge}",
                        onClick = { viewModel.openGallery() }
                    ) {
                        KiriCubeGlyph()
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val previewPat = state.previewingPattern
                    if (previewPat != null) {
                        PatternPreviewBanner(
                            pattern = previewPat,
                            onRestoreOriginal = { viewModel.exitPatternPreview() }
                        )
                    }
                }
                Box(modifier = Modifier.width(52.dp), contentAlignment = Alignment.CenterEnd) {
                    KiriIconChamferButton(
                        contentDesc = "打开设置",
                        onClick = { viewModel.openSettings() }
                    ) {
                        KiriSettingsGlyph()
                    }
                }
            }

            if (isFoldSplit) {
                // 折叠屏左右 6:4 布局（左 6fr 放魔方，右 4fr 放步骤矩阵与紧凑键坞，严禁中轴分割线）
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 0.dp, bottom = 22.dp)
                ) {
                    CubeInteractiveStage(
                        state = state,
                        viewModel = viewModel,
                        renderer = renderer,
                        appW = appWidthPx,
                        appH = appHeightPx,
                        isFoldSplit = true,
                        isFoldCenter = false,
                        onViewportChanged = { glViewRef?.requestRender() },
                        onDoubleTapReset = {
                            viewModel.audioEngine.playClick()
                            renderer.tweenToHome()
                        },
                        modifier = Modifier
                            .weight(6f)
                            .fillMaxHeight()
                    )

                    FoldRightControlPane(
                        state = state,
                        onInput = { viewModel.openInput() },
                        onScramble = { viewModel.scrambleCurrent() },
                        onSolve = { viewModel.enterSolve() },
                        onExit = { viewModel.exitGuide() },
                        onPrev = { viewModel.stepPrev() },
                        onPlayToggle = { viewModel.togglePlay() },
                        onNext = { viewModel.stepNext(autoContinue = false) },
                        onJumpStep = { viewModel.jumpToStep(it) },
                        onChipClick = {
                            viewModel.audioEngine.playClick()
                            viewModel.jumpToStep(it)
                        },
                        modifier = Modifier
                            .weight(4f)
                            .fillMaxHeight()
                    )
                }
            } else {
                // 直板机或折叠屏居中上下布局
                CubeInteractiveStage(
                    state = state,
                    viewModel = viewModel,
                    renderer = renderer,
                    appW = appWidthPx,
                    appH = appHeightPx,
                    isFoldSplit = false,
                    isFoldCenter = isFoldCenter,
                    onViewportChanged = { glViewRef?.requestRender() },
                    onDoubleTapReset = {
                        viewModel.audioEngine.playClick()
                        renderer.tweenToHome()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    MainControlDock(
                        state = state,
                        compact = false,
                        onInput = { viewModel.openInput() },
                        onScramble = { viewModel.scrambleCurrent() },
                        onSolve = { viewModel.enterSolve() },
                        onExit = { viewModel.exitGuide() },
                        onPrev = { viewModel.stepPrev() },
                        onPlayToggle = { viewModel.togglePlay() },
                        onNext = { viewModel.stepNext(autoContinue = false) },
                        onJumpStep = { viewModel.jumpToStep(it) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 440.dp)
                    )
                }
            }
        }

        // 4. 全屏选型展厅与花式图鉴抽屉
        if (state.galleryOpen) {
            GalleryOverlay(
                selectedPuzzle = state.puzzleId,
                thumbs = state.galleryThumbs,
                customHexColors = state.colorConfig.customHexColors,
                isFoldExpanded = isFoldExpanded,
                isSolving = state.isSolving,
                onSelectPuzzle = { viewModel.selectPuzzle(it) },
                onSwitchPuzzleKeepGallery = { viewModel.selectPuzzleKeepGallery(it) },
                onPreviewPattern = { viewModel.previewPattern(it) },
                onScanDirectPattern = { viewModel.openInputForPattern(it) },
                onSolveDirectPattern = { viewModel.solveDirectToPattern(it) },
                onVisiblePatternsChanged = { viewModel.updateGalleryVisiblePatternIds(it) },
                onClose = { viewModel.closeGallery() }
            )
        }

        // 5. 右侧设置抽屉
        if (state.settingsOpen) {
            SettingsDrawer(
                state = state,
                onSelectFinish = { viewModel.setFinishMode(it) },
                onSelectQuality = { viewModel.setRenderQuality(it) },
                onSelectFoldLayout = { viewModel.setFoldLayoutMode(it) },
                onSelectAudio = { viewModel.setAudioMode(it) },
                onSelectSpeed = { viewModel.setPlaySpeed(it) },
                onToggleBeginnerMode = { viewModel.toggleBeginnerMode() },
                onSelectBeginnerSpeed = { viewModel.setBeginnerSpeed(it) },
                onToggleLayerSwipe = { viewModel.toggleLayerSwipe() },
                onToggleAutoCam = { viewModel.toggleAutoCam() },
                onOpenColorConfig = {
                    viewModel.closeSettings()
                    viewModel.openColorConfigDialog()
                },
                onDismiss = { viewModel.closeSettings() }
            )
        }

        // 5.5 三模沉浸录入页（照相机 / 型号 3D / 折纸 2D）
        if (state.inputOpen) {
            InputOverlayScreen(
                draft = state.inputDraft,
                colorConfig = state.colorConfig,
                finishMode = state.finishMode,
                cameraRotateDurationMs = state.effectiveMotionTiming().cameraRotMs,
                sessionNonce = state.inputSessionNonce,
                colorConfigDialogOpen = state.colorConfigDialogOpen,
                isWideLayout = isFoldExpanded,
                targetPattern = state.scanTargetPattern,
                onSetMode = { viewModel.setInputMode(it) },
                onSelectCell = { viewModel.selectInputCell(it) },
                onSetActivePaintColor = { viewModel.setActivePaintColor(it) },
                onPaintSelected = { viewModel.paintSelectedCell(it) },
                onPaintCellDirect = { cell, col -> viewModel.paintCell(cell, col, autoAdvance = false) },
                onSelectScanFace = { viewModel.selectScanFace(it) },
                onCameraFaceCaptured = { face, samples, overrides, preview ->
                    viewModel.onCameraFaceCaptured(face, samples, overrides, preview)
                },
                onQuickFixColor = { cell, col -> viewModel.applyQuickFixColor(cell, col) },
                onDismissDiagnosis = { viewModel.dismissAuditDiagnosis() },
                onUndo = { viewModel.undoInput() },
                onReset = { viewModel.resetInputDraft() },
                onSubmitSolve = { viewModel.runInputAuditAndSolve(autoSwitchToModelOnError = false) },
                onFallbackDirectPattern = { viewModel.fallbackDirectFromScan() },
                onOpenColorConfig = { viewModel.openColorConfigDialog() },
                onCloseColorConfig = { viewModel.closeColorConfigDialog() },
                onUpdateSingleHex = { c, h -> viewModel.updateSingleColorHex(c, h) },
                onApplyCameraCalibration = { viewModel.applyCameraCalibratedColors(it) },
                onResetColorDefault = { viewModel.resetColorConfigToDefault() },
                onClose = { viewModel.closeInput() }
            )
        } else if (state.colorConfigDialogOpen) {
            ColorConfigDialog(
                colorConfig = state.colorConfig,
                onUpdateSingleHex = { c, h -> viewModel.updateSingleColorHex(c, h) },
                onApplyCameraCalibration = { viewModel.applyCameraCalibratedColors(it) },
                onResetDefault = { viewModel.resetColorConfigToDefault() },
                onDismiss = { viewModel.closeColorConfigDialog() }
            )
        }

        // 6. 高定切角底部轻提示
        val toastMsg = state.toastMessage
        if (toastMsg != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .safeDrawingPadding()
                    .padding(bottom = 92.dp, start = 16.dp, end = 16.dp)
                    .widthIn(max = 360.dp)
            ) {
                KiriToastBanner(message = toastMsg, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

private enum class StageDragMode {
    NONE,
    CAMERA,
    PENDING_PICK,
    LAYER_TURN
}

/**
 * 仅在花式试看预览态显示的轻量化绯红/墨黑提示条（常规态不渲染，主舞台零新增按钮）。
 */
@Composable
private fun PatternPreviewBanner(
    pattern: PatternEntry,
    onRestoreOriginal: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .height(38.dp)
            .border(1.8.dp, KiriColors.Ink)
            .background(KiriColors.Ink)
            .padding(start = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(modifier = Modifier.size(7.dp).background(KiriColors.Crimson))
        Text(
            text = "花式预览中 · ${pattern.name}",
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Black,
            color = KiriColors.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        Box(
            modifier = Modifier
                .height(28.dp)
                .background(KiriColors.Crimson)
                .clickable(role = Role.Button, onClick = onRestoreOriginal)
                .padding(horizontal = 9.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "返回原状",
                fontSize = 11.sp,
                fontWeight = FontWeight.Black,
                color = KiriColors.White,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun CubeInteractiveStage(
    state: MagCubeUiState,
    viewModel: MagCubeViewModel,
    renderer: CubeGLRenderer,
    appW: Float,
    appH: Float,
    isFoldSplit: Boolean,
    isFoldCenter: Boolean,
    onViewportChanged: () -> Unit,
    onDoubleTapReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current.density.coerceAtLeast(1f)
    val latestViewModel by rememberUpdatedState(viewModel)

    Box(
        modifier = modifier
            .onGloballyPositioned { coords ->
                val b = coords.boundsInRoot()
                renderer.stageViewport = StageViewport(
                    appW = appW,
                    appH = appH,
                    stageLeft = b.left,
                    stageTop = b.top,
                    stageW = b.width.coerceAtLeast(120f),
                    stageH = b.height.coerceAtLeast(120f),
                    isFoldSplit = isFoldSplit,
                    isFoldCenter = isFoldCenter
                )
                onViewportChanged()
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { onDoubleTapReset() })
            }
            .pointerInput(Unit) {
                var dragMode = StageDragMode.NONE
                var hitInfo: LayerHitInfo? = null
                var pickCam: StageCameraSnapshot? = null
                var lockedSwipe: ResolvedLayerSwipe? = null
                var accumDx = 0f
                var accumDy = 0f
                var lastProjPx = 0f

                val pickThresholdPx = 10f * density
                val fullTurnDragPx = 112f * density
                val quarterTurnRad = (PI * 0.5).toFloat()

                fun computeInteractiveRad(swipe: ResolvedLayerSwipe, projPx: Float): Float {
                    val sign = if (swipe.targetRad >= 0f) 1f else -1f
                    return ((projPx / fullTurnDragPx) * quarterTurnRad * sign).coerceIn(-1.72f, 1.72f)
                }

                fun resetGestureState() {
                    dragMode = StageDragMode.NONE
                    hitInfo = null
                    pickCam = null
                    lockedSwipe = null
                    accumDx = 0f
                    accumDy = 0f
                    lastProjPx = 0f
                }

                fun finishOrCancel(cancelled: Boolean) {
                    when (dragMode) {
                        StageDragMode.CAMERA -> renderer.onDragEnd()
                        StageDragMode.LAYER_TURN -> {
                            val sw = lockedSwipe
                            if (sw != null) {
                                val projDp = lastProjPx / density
                                val commitMove = when {
                                    cancelled -> null
                                    projDp >= 18f -> sw.move
                                    projDp <= -22f -> sw.move.inverse()
                                    else -> null
                                }
                                val progress = (abs(lastProjPx) / fullTurnDragPx).coerceIn(0f, 1f)
                                val snapDurMs = if (commitMove != null) {
                                    (145f * (1f - progress * 0.55f)).coerceIn(60f, 145f)
                                } else {
                                    110f
                                }
                                latestViewModel.commitManualLayerSwipe(commitMove, snapDurMs)
                            } else {
                                renderer.cancelInteractiveLayer()
                            }
                        }
                        else -> {}
                    }
                    resetGestureState()
                }

                detectDragGestures(
                    onDragStart = { startOffset ->
                        resetGestureState()
                        // 物理硬隔离短路：开关关闭、长方体或任意非自由态直接跳过射线拾取，100% 走 Round 2 视角旋转
                        if (!latestViewModel.canSwipeLayerNow()) {
                            dragMode = StageDragMode.CAMERA
                            renderer.onDragStart()
                            return@detectDragGestures
                        }

                        latestViewModel.prepareManualLayerSwipe()
                        val cam = renderer.computeCameraSnapshot()
                        val hit = CubeLayerSwipePicker.pickCubieFace(
                            stageX = startOffset.x,
                            stageY = startOffset.y,
                            cam = cam,
                            model = latestViewModel.modelRef.get()
                        )
                        if (hit == null) {
                            // 按在空白背景或 Void 中心孔洞：无缝走 Round 2 视角旋转
                            dragMode = StageDragMode.CAMERA
                            renderer.onDragStart()
                        } else {
                            dragMode = StageDragMode.PENDING_PICK
                            hitInfo = hit
                            pickCam = cam
                        }
                    },
                    onDragEnd = { finishOrCancel(cancelled = false) },
                    onDragCancel = { finishOrCancel(cancelled = true) },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        when (dragMode) {
                            StageDragMode.CAMERA -> {
                                renderer.onDragDelta(dragAmount.x / density, dragAmount.y / density)
                            }

                            StageDragMode.PENDING_PICK -> {
                                accumDx += dragAmount.x
                                accumDy += dragAmount.y
                                val dist = hypot(accumDx.toDouble(), accumDy.toDouble()).toFloat()
                                if (dist >= pickThresholdPx) {
                                    val h = hitInfo
                                    val c = pickCam
                                    val resolved = if (h != null && c != null && latestViewModel.canSwipeLayerNow()) {
                                        CubeLayerSwipePicker.resolveSwipeMove(h, c, accumDx, accumDy)
                                    } else {
                                        null
                                    }
                                    if (resolved == null) {
                                        // 中层（3×3 M/E/S）或状态已变化：无缝交还 Round 2 视角旋转
                                        dragMode = StageDragMode.CAMERA
                                        renderer.onDragStart()
                                        renderer.onDragDelta(accumDx / density, accumDy / density)
                                    } else {
                                        dragMode = StageDragMode.LAYER_TURN
                                        lockedSwipe = resolved
                                        renderer.beginInteractiveLayer(resolved.move)
                                        lastProjPx = accumDx * resolved.screenForwardX + accumDy * resolved.screenForwardY
                                        renderer.updateInteractiveLayerAngle(computeInteractiveRad(resolved, lastProjPx))
                                    }
                                }
                            }

                            StageDragMode.LAYER_TURN -> {
                                val sw = lockedSwipe ?: return@detectDragGestures
                                accumDx += dragAmount.x
                                accumDy += dragAmount.y
                                lastProjPx = accumDx * sw.screenForwardX + accumDy * sw.screenForwardY
                                renderer.updateInteractiveLayerAngle(computeInteractiveRad(sw, lastProjPx))
                            }

                            StageDragMode.NONE -> {}
                        }
                    }
                )
            }
    ) {
        if (state.isGuiding) {
            MagMovePlaque(
                move = state.plan.getOrNull(state.stepIndex),
                stepIndex = state.stepIndex,
                totalSteps = state.plan.size,
                popNonce = state.popNonce,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 18.dp, top = 6.dp)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FoldRightControlPane(
    state: MagCubeUiState,
    onInput: () -> Unit,
    onScramble: () -> Unit,
    onSolve: () -> Unit,
    onExit: () -> Unit,
    onPrev: () -> Unit,
    onPlayToggle: () -> Unit,
    onNext: () -> Unit,
    onJumpStep: (Int) -> Unit,
    onChipClick: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val curMove = state.plan.getOrNull(state.stepIndex)
    val patternGoal = state.guideTargetPatternName
    val previewPat = state.previewingPattern
    val titleText = when {
        previewPat != null -> "预览 · ${previewPat.name}"
        state.isGuiding && curMove != null -> "${curMove.format()} · ${state.puzzleId.badge}"
        state.isGuiding && patternGoal != null -> "DONE · $patternGoal"
        state.isGuiding -> "SOLVED"
        state.isScrambled -> "READY · ${state.puzzleId.badge}"
        else -> "KUBE · ${state.puzzleId.badge}"
    }
    val subText = when {
        previewPat != null -> "当前正在无损试看花式「${previewPat.name}」，点击顶部「返回原状」或系统返回键立即恢复。"
        state.isGuiding && curMove != null -> "${curMove.zhLabel()} — 点击步序胶囊直接跳转。"
        state.isGuiding && patternGoal != null -> "已精准直达花式「$patternGoal」。"
        state.isGuiding -> "魔方已精准还原。"
        state.isScrambled -> "点击「还原」调用纯离线真求解器，生成杂志大字标牌与 3D 箭头引导。"
        else -> "360° 拖拽把玩实拍级 Florian Cut 磁轴魔方，双击平滑回正。"
    }

    Column(
        modifier = modifier.padding(start = 16.dp, end = 24.dp, top = 8.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = titleText,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Black,
                    fontStyle = FontStyle.Italic,
                    color = KiriColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (state.isGuiding) {
                    Box(
                        modifier = Modifier
                            .background(KiriColors.Ink)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "%02d / %02d".format(state.stepIndex, state.plan.size),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = KiriColors.White
                        )
                    }
                }
            }

            Text(
                text = subText,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = KiriColors.InkSub
            )

            if (state.isGuiding && state.plan.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 160.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    state.plan.forEachIndexed { idx, mv ->
                        val isDone = idx < state.stepIndex
                        val isCur = idx == state.stepIndex
                        val bg = when {
                            isCur -> KiriColors.Crimson
                            isDone -> KiriColors.ChipDoneBg
                            else -> KiriColors.White
                        }
                        val fg = when {
                            isCur -> KiriColors.White
                            isDone -> KiriColors.InkSub
                            else -> KiriColors.Ink
                        }
                        val borderCol = if (isDone) KiriColors.Ink.copy(alpha = 0.3f) else KiriColors.Ink
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 38.dp, minHeight = 34.dp)
                                .then(
                                    if (isCur) {
                                        Modifier.drawBehind {
                                            val sh = 2.dp.toPx()
                                            drawRect(KiriColors.Ink, Offset(sh, sh), size)
                                        }
                                    } else {
                                        Modifier
                                    }
                                )
                                .background(bg)
                                .border(2.dp, borderCol)
                                .clickable(role = Role.Button) { onChipClick(idx + 1) }
                                .padding(horizontal = 7.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = mv.format(),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Black,
                                color = fg
                            )
                        }
                    }
                }
            }
        }

        MainControlDock(
            state = state,
            compact = true,
            onInput = onInput,
            onScramble = onScramble,
            onSolve = onSolve,
            onExit = onExit,
            onPrev = onPrev,
            onPlayToggle = onPlayToggle,
            onNext = onNext,
            onJumpStep = onJumpStep,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun MainControlDock(
    state: MagCubeUiState,
    compact: Boolean,
    onInput: () -> Unit,
    onScramble: () -> Unit,
    onSolve: () -> Unit,
    onExit: () -> Unit,
    onPrev: () -> Unit,
    onPlayToggle: () -> Unit,
    onNext: () -> Unit,
    onJumpStep: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val keyH = if (compact) 44.dp else 50.dp
    val fontSize = if (compact) 12.sp else 14.sp
    val gap = if (compact) 8.dp else 12.dp

    if (!state.isGuiding) {
        val busy = state.isScrambling || state.isSolving || state.previewingPattern != null
        Row(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(gap)
        ) {
            KiriChamferKey(
                modifier = Modifier.weight(1f),
                dark = false,
                enabled = !busy,
                height = keyH,
                contentDesc = "录入魔方状态",
                onClick = onInput
            ) {
                Text(
                    text = "录入",
                    fontSize = fontSize,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.5.sp,
                    color = KiriColors.Ink,
                    maxLines = 1
                )
            }
            KiriChamferKey(
                modifier = Modifier.weight(1f),
                dark = false,
                enabled = !busy,
                height = keyH,
                contentDesc = "随机打乱魔方",
                onClick = onScramble
            ) {
                Text(
                    text = "打乱",
                    fontSize = fontSize,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.5.sp,
                    color = KiriColors.Ink,
                    maxLines = 1
                )
            }
            KiriChamferKey(
                modifier = Modifier.weight(1.25f),
                dark = true,
                showCrimsonTriangle = true,
                enabled = !busy,
                height = keyH,
                contentDesc = "离线真实求解还原",
                onClick = onSolve
            ) {
                Text(
                    text = if (state.isSolving) "求解中" else "还原",
                    fontSize = fontSize,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.5.sp,
                    color = KiriColors.White,
                    maxLines = 1
                )
            }
        }
    } else {
        val iconBtnW = if (compact) 44.dp else 52.dp
        val rowGap = if (compact) 7.dp else 10.dp
        val tot = state.plan.size
        val cur = state.stepIndex.coerceIn(0, tot)

        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            DiamondScrubTrack(
                currentStep = cur,
                totalSteps = tot,
                onJumpStep = onJumpStep
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(rowGap),
                verticalAlignment = Alignment.CenterVertically
            ) {
                KiriChamferKey(
                    modifier = Modifier.width(iconBtnW),
                    dark = false,
                    height = keyH,
                    contentDesc = "退出还原",
                    onClick = onExit
                ) {
                    CloseGlyph()
                }
                KiriChamferKey(
                    modifier = Modifier.width(iconBtnW),
                    dark = false,
                    enabled = cur > 0,
                    height = keyH,
                    contentDesc = "上一步",
                    onClick = onPrev
                ) {
                    ChevronGlyph(left = true)
                }
                KiriChamferKey(
                    modifier = Modifier.weight(1f),
                    dark = true,
                    showCrimsonTriangle = true,
                    enabled = cur < tot,
                    height = keyH,
                    contentDesc = if (state.isPlaying) "暂停演播" else "自动播放",
                    onClick = onPlayToggle
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PlayPauseGlyph(playing = state.isPlaying)
                        Text(
                            text = if (state.isPlaying) "暂停" else "播放",
                            fontSize = fontSize,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 1.2.sp,
                            color = KiriColors.White,
                            maxLines = 1
                        )
                    }
                }
                KiriChamferKey(
                    modifier = Modifier.width(iconBtnW),
                    dark = false,
                    enabled = cur < tot,
                    height = keyH,
                    contentDesc = "下一步",
                    onClick = onNext
                ) {
                    ChevronGlyph(left = false)
                }
            }
        }
    }
}
