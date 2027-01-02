package com.kube.magcube.ui.input

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CaptureRequest
import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kube.magcube.BuildConfig
import com.kube.magcube.camera.CellKey
import com.kube.magcube.camera.CellPixelSampler
import com.kube.magcube.camera.CellSampleResult
import com.kube.magcube.camera.ColorScience
import com.kube.magcube.camera.CubeDetectionLockStateMachine
import com.kube.magcube.camera.CubeDetector
import com.kube.magcube.camera.DetectionLockState
import com.kube.magcube.camera.FlipTransitionPlan
import com.kube.magcube.camera.LabColor
import com.kube.magcube.camera.LabColorResolver
import com.kube.magcube.camera.NormRect
import com.kube.magcube.camera.RollingModeColorFilter
import com.kube.magcube.camera.ScanFrameMetric
import com.kube.magcube.camera.ScanRouteGuide
import com.kube.magcube.camera.ScanTelemetryRingBuffer
import com.kube.magcube.camera.ViewToImageMapper
import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.StickerColor
import com.kube.magcube.render.FinishMode
import com.kube.magcube.ui.components.KiriChamferKey
import com.kube.magcube.ui.theme.KiriColors
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.roundToInt

private val IdleCyanColor = Color(0xFF00D4FF)
private val LockedOrangeColor = Color(0xFFFF7A00)

/**
 * Round 2 定稿相机扫色工作台：
 * - 「顶部 U 起步 → 腰带绕圈 F→R→B→L → 底面 D」全 90° 顺手闭环（重复中心颜色不拦截）
 * - CameraX 强制主动压曝 -1.2 EV + 动态防 R 通道爆表保护（下限 -2.0 EV）+ clipToBounds/clipToOutline 绝不遮挡顶栏
 * - 纯净取景窗（无闪光灯按钮、无 9 个调试小白圈、无顶部调试读数）
 * - 直板竖屏：上 50% 相机 / 下 50% 3D 魔方；折叠屏展开态：左 50% 3D 魔方 / 右 50% 相机取景窗
 * - 3D 翻面动画时长与全局「新手模式 / 镜头速度」100% 同步
 */
@OptIn(ExperimentalCamera2Interop::class)
@kotlin.OptIn(ExperimentalFoundationApi::class)
@Composable
fun CameraScanPane(
    draft: InputDraftState,
    colorConfig: ColorPaletteConfig,
    finishMode: FinishMode,
    cameraRotateDurationMs: Float,
    isWideLayout: Boolean,
    sessionResetNonce: Int,
    showCompactResetAction: Boolean = false,
    onUndoLastFace: () -> Unit,
    onResetScan: () -> Unit = {},
    onFaceConfirmed: (Face, List<CellSampleResult?>, Map<Int, StickerColor>, List<StickerColor?>) -> Unit,
    onSwitchToManual: () -> Unit,
    onOpenColorConfig: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    if (!hasPermission) {
        CameraPermissionGate(
            onRequest = { permissionLauncher.launch(Manifest.permission.CAMERA) },
            onSwitchManual = onSwitchToManual,
            modifier = modifier
        )
        return
    }

    val puzzleId = draft.puzzleId
    val activeFace = draft.activeScanFace
    val (stdRows, stdCols) = puzzleId.faceDims(activeFace)
    val (camRows, camCols) = ScanRouteGuide.cameraFaceDims(puzzleId, activeFace)

    var cameraRef by remember { mutableStateOf<Camera?>(null) }
    var previewSize by remember { mutableStateOf(IntSize(720, 720)) }

    // 曝光控制状态（-1.2 EV 起步，动态防爆光下限 -2.0 EV，稳定后锁定不拉风箱）
    val currentEvIndexRef = remember { AtomicInteger(0) }
    val minEvIndexRef = remember { AtomicInteger(0) }
    val lastEvAdjustMsRef = remember { AtomicLong(0L) }
    val cleanEvFramesRef = remember { AtomicInteger(0) }
    val evStabilizedRef = remember { AtomicBoolean(false) }
    // 本轮是否已触发过「过曝降档」：一旦降过档，暗部提亮阈值收紧到 L* < 34，防止把刚压下去的高光又拉回来
    val hasSteppedDownRef = remember { AtomicBoolean(false) }

    fun applyInitialNegativeExposure(cam: Camera?) {
        val c = cam ?: return
        try {
            val exp = c.cameraInfo.exposureState
            if (!exp.isExposureCompensationSupported) return
            val step = exp.exposureCompensationStep.toFloat()
            if (step <= 1e-4f) return
            val range = exp.exposureCompensationRange
            val target = (0.0f / step).roundToInt().coerceIn(range.lower, range.upper)
            val floor = (-2.0f / step).roundToInt().coerceIn(range.lower, range.upper)
            c.cameraControl.setExposureCompensationIndex(target)
            currentEvIndexRef.set(target)
            minEvIndexRef.set(floor)
            lastEvAdjustMsRef.set(SystemClock.elapsedRealtime())
            cleanEvFramesRef.set(0)
            evStabilizedRef.set(false)
            hasSteppedDownRef.set(false)
        } catch (_: Throwable) {
        }
    }

    fun restoreDefaultExposure(cam: Camera?) {
        val c = cam ?: return
        try {
            val exp = c.cameraInfo.exposureState
            if (exp.isExposureCompensationSupported) {
                val range = exp.exposureCompensationRange
                c.cameraControl.setExposureCompensationIndex(0.coerceIn(range.lower, range.upper))
            }
        } catch (_: Throwable) {
        }
    }

    var lockState by remember { mutableStateOf(DetectionLockState.SEARCHING) }
    var smoothedViewBox by remember { mutableStateOf<NormRect?>(null) }
    var liveSmoothedColors by remember { mutableStateOf<List<StickerColor?>?>(null) }
    var hasOverexposed by remember { mutableStateOf(false) }
    var detectorError by remember { mutableStateOf<String?>(null) }
    var isBoxFresh by remember { mutableStateOf(false) }
    var isCoasting by remember { mutableStateOf(false) }
    var isContinueAllowed by remember { mutableStateOf(false) }
    var detectorReloadNonce by remember { mutableIntStateOf(0) }
    var cameraRestartNonce by remember { mutableIntStateOf(0) }
    var resumeNonce by remember { mutableIntStateOf(0) }

    var editingCellIdx by remember(activeFace, puzzleId, sessionResetNonce) { mutableStateOf<Int?>(null) }
    val faceManualOverrides = remember(activeFace, puzzleId, sessionResetNonce) {
        mutableStateMapOf<Int, StickerColor>()
    }

    var focusNonce by remember { mutableIntStateOf(0) }
    var lastFlipTransition by remember(puzzleId, sessionResetNonce) { mutableStateOf<FlipTransitionPlan?>(null) }
    var flipTransitionNonce by remember(puzzleId, sessionResetNonce) { mutableIntStateOf(0) }

    val stateMachine = remember {
        CubeDetectionLockStateMachine(
            enterConfThreshold = 0.50f,
            exitConfThreshold = 0.25f,
            requiredConsecutiveHits = 3,
            exitHoldMs = 280L,
            emaAlpha = 0.35f,
            emaAlphaMax = 0.85f
        )
    }
    val modeFilter = remember { RollingModeColorFilter(windowSize = 4) }
    var visibleScan by remember { mutableStateOf<VisibleScanFrame?>(null) }
    val pressedScan = remember { AtomicReference<FrozenScanFrame?>(null) }
    val captureGeneration = remember { AtomicLong(0L) }
    val pressScope = rememberCoroutineScope()
    fun invalidateCapture() {
        captureGeneration.incrementAndGet()
        visibleScan = null
        pressedScan.set(null)
    }
    val lastAnalyzeMs = remember { AtomicLong(0L) }
    val lastFrameArrivalMs = remember { AtomicLong(0L) }
    val consecutiveAnalyzeErrors = remember { AtomicInteger(0) }
    val autoRecoveryAttempts = remember { AtomicInteger(0) }
    val autoRebindAttempts = remember { AtomicInteger(0) }
    val pausedFlag = remember { AtomicBoolean(false) }
    val stateLockObj = remember { Any() }
    val telemetryEnabled = BuildConfig.BUILD_TYPE != "release"
    val telemetryRing = remember { ScanTelemetryRingBuffer(capacity = 120) }
    val telemetrySeq = remember { AtomicLong(0L) }
    val prevRawBoxRef = remember { AtomicReference<NormRect?>(null) }
    var diagToastText by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(diagToastText) {
        if (diagToastText != null) {
            delay(2200L)
            diagToastText = null
        }
    }

    val detectorRef = remember { AtomicReference<CubeDetector?>(null) }
    val analysisExecutor = remember {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "KubeTfliteAnalyzer").apply {
                isDaemon = true
                setUncaughtExceptionHandler { _, throwable ->
                    Log.e("KubeP0Scan", "Uncaught analyzer thread error", throwable)
                }
            }
        }
    }

    DisposableEffect(context, detectorReloadNonce) {
        try {
            val newDetector = CubeDetector(context)
            detectorRef.getAndSet(newDetector)?.close()
            detectorError = null
            consecutiveAnalyzeErrors.set(0)
        } catch (t: Throwable) {
            Log.e("KubeP0Scan", "Detector init failed", t)
            detectorError = "端侧检测模型加载失败：${t.message ?: "未知错误"}"
        }
        onDispose {
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            pausedFlag.set(true)
            restoreDefaultExposure(cameraRef)
            analysisExecutor.shutdown()
            try {
                if (!analysisExecutor.awaitTermination(300L, TimeUnit.MILLISECONDS)) {
                    analysisExecutor.shutdownNow()
                }
            } catch (_: InterruptedException) {
                analysisExecutor.shutdownNow()
            }
            detectorRef.getAndSet(null)?.close()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    pausedFlag.set(true)
                    synchronized(stateLockObj) {
                        stateMachine.resetToSearching(SystemClock.elapsedRealtime())
                        modeFilter.reset()
                    }
                    lockState = DetectionLockState.SEARCHING
                    smoothedViewBox = null
                    liveSmoothedColors = null
                    isBoxFresh = false
                    isCoasting = false
                    isContinueAllowed = false
                    invalidateCapture()
                }
                Lifecycle.Event.ON_RESUME -> {
                    pausedFlag.set(false)
                    lastFrameArrivalMs.set(SystemClock.elapsedRealtime())
                    autoRebindAttempts.set(0)
                    resumeNonce++
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(obs)
        }
    }

    LaunchedEffect(sessionResetNonce) {
        synchronized(stateLockObj) {
            stateMachine.resetToSearching(SystemClock.elapsedRealtime(), cooldownMs = 220L)
            modeFilter.reset()
        }
        invalidateCapture()
        lockState = DetectionLockState.SEARCHING
        smoothedViewBox = null
        liveSmoothedColors = null
        isBoxFresh = false
        isCoasting = false
        isContinueAllowed = false
        hasOverexposed = false
        editingCellIdx = null
        lastFlipTransition = null
        flipTransitionNonce = 0
        focusNonce++
        lastFrameArrivalMs.set(SystemClock.elapsedRealtime())
        autoRebindAttempts.set(0)
        applyInitialNegativeExposure(cameraRef)
    }

    // 帧到达心跳看门狗：若前台运行超过 3.5s 无任何分析帧到达，自动软重绑相机（最多 2 次）
    LaunchedEffect(lifecycleOwner, sessionResetNonce, cameraRestartNonce, resumeNonce) {
        lastFrameArrivalMs.set(SystemClock.elapsedRealtime())
        while (true) {
            delay(1500L)
            if (pausedFlag.get() || detectorError != null) continue
            val lastMs = lastFrameArrivalMs.get()
            if (lastMs > 0L && SystemClock.elapsedRealtime() - lastMs >= 3500L) {
                if (telemetryEnabled) {
                    Log.i("KubeP0Diag", telemetryRing.exportCompactJson(30, "watchdog_no_frame"))
                }
                if (autoRebindAttempts.incrementAndGet() <= 2) {
                    Log.w("KubeP0Scan", "No analysis frame for >=3.5s, triggering soft camera rebind")
                    lastFrameArrivalMs.set(SystemClock.elapsedRealtime())
                    cameraRestartNonce++
                    break
                } else {
                    detectorError = "相机分析帧中断，点此重试恢复"
                    break
                }
            }
        }
    }

    val liveLearnedPalette = remember(puzzleId, colorConfig.calibratedLabs, draft.scannedFaces, draft.rawSamples, draft.faces) {
        val base = if (colorConfig.isCameraCalibrated) {
            colorConfig.calibratedLabs
        } else {
            ColorScience.stickerlessReferenceLabPalette()
        }
        LabColorResolver.buildLivePaletteFromLockedCenters(
            puzzleId = puzzleId,
            basePalette = base,
            scannedFaces = draft.scannedFaces,
            rawSamples = draft.rawSamples,
            faces = draft.faces
        )
    }

    val latestPuzzleId by rememberUpdatedState(puzzleId)
    val latestActiveFace by rememberUpdatedState(activeFace)
    val latestLivePalette by rememberUpdatedState(liveLearnedPalette)
    val latestDraft by rememberUpdatedState(draft)
    val latestPreviewSize by rememberUpdatedState(previewSize)
    val latestCameraRef by rememberUpdatedState(cameraRef)
    LaunchedEffect(activeFace, previewSize, isWideLayout) {
        invalidateCapture()
    }

    LaunchedEffect(draft.wbLocked, cameraRef, resumeNonce) {
        val cam = cameraRef ?: return@LaunchedEffect
        try {
            val c2 = Camera2CameraControl.from(cam.cameraControl)
            val opts = CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, draft.wbLocked)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, draft.wbLocked)
                .build()
            c2.setCaptureRequestOptions(opts)
        } catch (_: Throwable) {
        }
    }

    LaunchedEffect(resumeNonce) {
        if (resumeNonce > 0 && cameraRef != null && !draft.wbLocked) {
            applyInitialNegativeExposure(cameraRef)
        }
    }

    val mergedLiveColors: List<StickerColor?>? = remember(lockState, liveSmoothedColors, faceManualOverrides.toMap(), stdRows, stdCols) {
        if (lockState != DetectionLockState.LOCKED) {
            null
        } else {
            val base = liveSmoothedColors ?: List(stdRows * stdCols) { null }
            List(stdRows * stdCols) { idx ->
                faceManualOverrides[idx] ?: base.getOrNull(idx)
            }
        }
    }

    val isLocked = lockState == DetectionLockState.LOCKED
    val canContinue = isLocked && isBoxFresh && isContinueAllowed && visibleScan?.face == activeFace && !draft.isAuditing
    val displayedFrame by rememberUpdatedState(visibleScan)
    val allowPress by rememberUpdatedState(canContinue)
    val freezeOnPress = Modifier.pointerInput(activeFace, sessionResetNonce) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val frozen = if (allowPress) displayedFrame?.freeze(faceManualOverrides) else null
            if (frozen != null) pressedScan.set(frozen)
            var released = false
            try {
                released = waitForUpOrCancellation(PointerEventPass.Final) != null
            } finally {
                if (frozen != null) {
                    if (!released) pressedScan.compareAndSet(frozen, null)
                    else pressScope.launch {
                        delay(150L)
                        pressedScan.compareAndSet(frozen, null)
                    }
                }
            }
        }
    }

    val onConfirmContinue = {
        val frame = pressedScan.getAndSet(null) ?: visibleScan?.freeze(faceManualOverrides)
        if (!draft.isAuditing && frame != null &&
            frame.matches(activeFace, captureGeneration.get(), stdRows * stdCols)) {
            val snap = frame.samples
            val overridesCopy = frame.edits
            val nextScanned = draft.scannedFaces + activeFace
            val nextFace = ScanRouteGuide.nextUnscannedFace(nextScanned, activeFace)

            // 翻面动画时长与全局速度配置同步（例如新手低速 1400ms、中速 1050ms、高速 750ms）
            val flipDurMs = cameraRotateDurationMs.coerceAtLeast(650f)
            val plan = if (nextFace != null && nextFace != activeFace) {
                ScanRouteGuide.buildFlipTransition(activeFace, nextFace, moveDurationMs = flipDurMs)
            } else {
                null
            }
            val cooldown = (flipDurMs + 180f).toLong()

            synchronized(stateLockObj) {
                stateMachine.resetToSearching(SystemClock.elapsedRealtime(), cooldownMs = cooldown)
                modeFilter.reset()
            }
            lockState = DetectionLockState.SEARCHING
            smoothedViewBox = null
            liveSmoothedColors = null
            isBoxFresh = false
            isCoasting = false
            isContinueAllowed = false
            invalidateCapture()
            editingCellIdx = null
            faceManualOverrides.clear()

            if (plan != null) {
                lastFlipTransition = plan
                flipTransitionNonce++
            }
            onFaceConfirmed(activeFace, snap, overridesCopy, frame.colors)
        }
    }

    // 1. 纯净相机取景窗（强制 clipToBounds 杜绝遮挡顶部亮白栏；已彻底移除闪光灯与 9 个调试小白圈）
    val cameraPane: @Composable (Modifier) -> Unit = { mod ->
        Box(
            modifier = mod
                .clipToBounds()
                .background(Color(0xFF0E1014))
                .onSizeChanged { previewSize = it }
        ) {
            CameraXCompatPreview(
                lifecycleOwner = lifecycleOwner,
                executor = analysisExecutor,
                sessionKey = sessionResetNonce * 1000 + cameraRestartNonce,
                onCameraBound = { cam ->
                    cameraRef = cam
                    lastFrameArrivalMs.set(SystemClock.elapsedRealtime())
                    applyInitialNegativeExposure(cam)
                },
                onAnalyzeFrame = { imageProxy ->
                    val now = SystemClock.elapsedRealtime()
                    lastFrameArrivalMs.set(now)
                    if (pausedFlag.get() || pressedScan.get() != null || now - lastAnalyzeMs.get() < 45L) {
                        imageProxy.close()
                        return@CameraXCompatPreview
                    }
                    lastAnalyzeMs.set(now)
                    val generation = captureGeneration.get()

                    try {
                        val vw = latestPreviewSize.width.toFloat()
                        val vh = latestPreviewSize.height.toFloat()
                        if (vw < 32f || vh < 32f) return@CameraXCompatPreview

                        val detEngine = detectorRef.get() ?: return@CameraXCompatPreview
                        val plane = imageProxy.planes[0]
                        val tInfer0 = if (telemetryEnabled) SystemClock.elapsedRealtime() else 0L
                        val (spec, rawDet) = detEngine.detectFromRgbaBuffer(
                            rgbaBuffer = plane.buffer,
                            imageWidth = imageProxy.width,
                            imageHeight = imageProxy.height,
                            rowStride = plane.rowStride,
                            pixelStride = plane.pixelStride,
                            rotationDegrees = imageProxy.imageInfo.rotationDegrees
                        )
                        val inferMs = if (telemetryEnabled) (SystemClock.elapsedRealtime() - tInfer0).toInt().coerceAtLeast(0) else 0

                        val viewBox = rawDet?.let { spec.uprightPxRectToView(it.uprightBox, vw, vh) }
                        val pid = latestPuzzleId
                        val face = latestActiveFace
                        val livePal = latestLivePalette
                        val draftNow = latestDraft
                        val (sRows, sCols) = pid.faceDims(face)

                        val snap: com.kube.magcube.camera.DetectionLockSnapshot
                        var filteredColors: List<StickerColor?>? = null
                        var overExp = false
                        var capturedSamples: List<CellSampleResult?>? = null

                        synchronized(stateLockObj) {
                            snap = stateMachine.update(rawDet, viewBox, now)
                            val upBox = snap.smoothedUprightBox
                            // 仅在「锁定且框新鲜」时采色与推进众数滤波；滑行/过期帧严禁采色污染 3D 与继续快照
                            if (snap.state == DetectionLockState.LOCKED && snap.boxFresh && upBox != null) {
                                val bases = ViewToImageMapper.buildCellBasesFromUprightBox(
                                    puzzleId = pid,
                                    face = face,
                                    uprightBox = upBox,
                                    spec = spec,
                                    insetFraction = 0.12f
                                )
                                val stdSamples = MutableList<CellSampleResult?>(sRows * sCols) { null }
                                var anyBlownHighlight = false
                                var anyRedClipped = false

                                for (b in bases) {
                                    if (b == null) continue
                                    val res = CellPixelSampler.sampleFromRgbaBuffer(
                                        buffer = plane.buffer,
                                        width = imageProxy.width,
                                        height = imageProxy.height,
                                        rowStride = plane.rowStride,
                                        pixelStride = plane.pixelStride,
                                        cx = b.cx,
                                        cy = b.cy,
                                        ux = b.ux,
                                        uy = b.uy,
                                        vx = b.vx,
                                        vy = b.vy,
                                        excludeCenterLogo = b.excludeCenterLogo
                                    )
                                    if (res.isOverexposed) overExp = true
                                    if (res.overexposedRatio > 0.35f) anyBlownHighlight = true
                                    if (res.redClippedRatio > 0.40f) anyRedClipped = true
                                    val dstIdx = b.row * sCols + b.col
                                    if (dstIdx in stdSamples.indices) {
                                        stdSamples[dstIdx] = res
                                    }
                                }

                                val camNow = latestCameraRef
                                if (camNow != null && !evStabilizedRef.get() && !draftNow.wbLocked) {
                                    if (anyBlownHighlight || anyRedClipped) {
                                        cleanEvFramesRef.set(0)
                                        hasSteppedDownRef.set(true)
                                        val curIdx = currentEvIndexRef.get()
                                        val floorIdx = minEvIndexRef.get()
                                        if (curIdx > floorIdx && now - lastEvAdjustMsRef.get() >= 550L) {
                                            val nextIdx = (curIdx - 1).coerceAtLeast(floorIdx)
                                            try {
                                                camNow.cameraControl.setExposureCompensationIndex(nextIdx)
                                                currentEvIndexRef.set(nextIdx)
                                                lastEvAdjustMsRef.set(now)
                                            } catch (_: Throwable) {
                                            }
                                        }
                                    } else {
                                        // 暗部温和提亮：本帧所有有效格都干净（无过曝/无 R 通道削波）但整体偏暗时，逐档上调曝光
                                        val validSamples = stdSamples.filterNotNull()
                                        val maxOverRatio = validSamples.maxOfOrNull { it.overexposedRatio } ?: 0f
                                        val maxRedClippedRatio = validSamples.maxOfOrNull { it.redClippedRatio } ?: 0f
                                        val sortedL = validSamples.map { it.lab.l }.sorted()
                                        val medianL = if (sortedL.isEmpty()) 100.0 else sortedL[sortedL.size / 2]
                                        val steppedDown = hasSteppedDownRef.get()
                                        val tooDark = (!steppedDown && medianL < 58.0) || (steppedDown && medianL < 44.0)
                                        val exp = camNow.cameraInfo.exposureState
                                        val step = exp.exposureCompensationStep.toFloat()
                                        val range = exp.exposureCompensationRange
                                        val curIdx = currentEvIndexRef.get()
                                        val capIdx = if (step > 1e-4f) {
                                            (1.5f / step).roundToInt().coerceIn(range.lower, range.upper)
                                        } else {
                                            curIdx
                                        }
                                        if (step > 1e-4f && maxOverRatio < 0.08f && maxRedClippedRatio < 0.15f && tooDark && curIdx < capIdx) {
                                            cleanEvFramesRef.set(0)
                                            if (now - lastEvAdjustMsRef.get() >= 350L) {
                                                try {
                                                    val upStep = (0.33f / step).roundToInt().coerceAtLeast(1)
                                                    val nextIdx = (curIdx + upStep).coerceAtMost(capIdx)
                                                    camNow.cameraControl.setExposureCompensationIndex(nextIdx)
                                                    currentEvIndexRef.set(nextIdx)
                                                    lastEvAdjustMsRef.set(now)
                                                } catch (_: Throwable) {
                                                }
                                            }
                                        } else if (cleanEvFramesRef.incrementAndGet() >= 6) {
                                            evStabilizedRef.set(true)
                                        }
                                    }
                                }

                                val allLabsForWb = ArrayList<LabColor>(64)
                                for (f in draftNow.scannedFaces) {
                                    draftNow.rawSamples[f]?.forEach { s -> if (s != null) allLabsForWb.add(s.lab) }
                                }
                                stdSamples.forEach { s -> if (s != null) allLabsForWb.add(s.lab) }
                                val (wbA, wbB) = ColorScience.estimateWhitePointShift(allLabsForWb)

                                val rawClassified = LabColorResolver.classifyFaceWithLiveCenter(
                                    puzzleId = pid,
                                    face = face,
                                    standardOrderedSamples = stdSamples,
                                    baseLivePalette = livePal,
                                    wbShiftA = wbA,
                                    wbShiftB = wbB
                                )
                                val smoothedCols = modeFilter.pushFrame(rawClassified)
                                filteredColors = smoothedCols
                                capturedSamples = stdSamples.toList()
                            } else if (snap.state == DetectionLockState.SEARCHING) {
                                modeFilter.reset()
                            }
                        }

                        if (telemetryEnabled) {
                            val prevBox = prevRawBoxRef.getAndSet(rawDet?.uprightBox)
                            val iouPrev = if (prevBox != null && rawDet != null) prevBox.iouWith(rawDet.uprightBox) else 0f
                            telemetryRing.record(
                                ScanFrameMetric(
                                    elapsedMs = now,
                                    frameSeq = telemetrySeq.incrementAndGet(),
                                    rawConf = rawDet?.confidence ?: 0f,
                                    iouToPrev = iouPrev,
                                    lockState = snap.state,
                                    boxFresh = snap.boxFresh,
                                    coasting = snap.coasting,
                                    continueAllowed = snap.continueAllowed,
                                    inferMs = inferMs,
                                    rotDeg = imageProxy.imageInfo.rotationDegrees,
                                    rawW = imageProxy.width,
                                    rawH = imageProxy.height,
                                    viewW = vw.roundToInt(),
                                    viewH = vh.roundToInt(),
                                    evIdx = currentEvIndexRef.get(),
                                    wbLocked = draftNow.wbLocked
                                )
                            )
                        }

                        consecutiveAnalyzeErrors.set(0)

                        ContextCompat.getMainExecutor(context).execute {
                            if (generation != captureGeneration.get() || pausedFlag.get() ||
                                pressedScan.get() != null || face != latestActiveFace) return@execute
                            val samples = capturedSamples
                            val colors = filteredColors
                            visibleScan = if (snap.boxFresh && samples != null && colors != null)
                                VisibleScanFrame(face, generation, samples, colors.toList()) else null
                            lockState = snap.state
                            isBoxFresh = snap.boxFresh
                            isCoasting = snap.coasting
                            isContinueAllowed = snap.continueAllowed
                            smoothedViewBox = snap.smoothedViewBox
                            if (snap.state == DetectionLockState.SEARCHING) {
                                liveSmoothedColors = null
                            } else if (snap.boxFresh) {
                                liveSmoothedColors = filteredColors
                            }
                            hasOverexposed = overExp
                        }
                    } catch (t: Throwable) {
                        Log.w("KubeP0Scan", "Analyze frame failed", t)
                        if (telemetryEnabled) {
                            telemetryRing.record(
                                ScanFrameMetric(
                                    elapsedMs = now,
                                    frameSeq = telemetrySeq.incrementAndGet(),
                                    rawConf = 0f,
                                    iouToPrev = 0f,
                                    lockState = stateMachine.currentState,
                                    boxFresh = false,
                                    coasting = false,
                                    continueAllowed = false,
                                    inferMs = -1,
                                    rotDeg = imageProxy.imageInfo.rotationDegrees,
                                    rawW = imageProxy.width,
                                    rawH = imageProxy.height,
                                    viewW = latestPreviewSize.width,
                                    viewH = latestPreviewSize.height,
                                    evIdx = currentEvIndexRef.get(),
                                    wbLocked = latestDraft.wbLocked,
                                    note = "err:${t.javaClass.simpleName}"
                                )
                            )
                        }
                        if (consecutiveAnalyzeErrors.incrementAndGet() >= 5) {
                            consecutiveAnalyzeErrors.set(0)
                            if (telemetryEnabled) {
                                Log.i("KubeP0Diag", telemetryRing.exportCompactJson(30, "analyze_error_recovery"))
                            }
                            ContextCompat.getMainExecutor(context).execute {
                                if (autoRecoveryAttempts.incrementAndGet() <= 2) {
                                    detectorReloadNonce++
                                } else {
                                    detectorError = "扫描引擎异常（${t.javaClass.simpleName}），点此重试恢复"
                                }
                            }
                        }
                    } finally {
                        imageProxy.close()
                    }
                },
                modifier = Modifier.fillMaxSize().clipToBounds()
            )

            // 纯净细线网格取景框（已彻底移除 9 个调试小白圈，Void 中心格保持挖空）
            PureViewfinderOverlay(
                puzzleId = puzzleId,
                camRows = camRows,
                camCols = camCols,
                isLocked = isLocked,
                lockedViewBox = smoothedViewBox,
                isCoasting = isCoasting,
                modifier = Modifier.fillMaxSize()
            )

            // 左上极简胶囊：进度 + 小撤销
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .background(KiriColors.Ink.copy(alpha = 0.80f))
                        .border(
                            1.4.dp,
                            when {
                                isLocked -> LockedOrangeColor
                                else -> IdleCyanColor
                            }
                        )
                        .let { baseMod ->
                            if (telemetryEnabled) {
                                baseMod.combinedClickable(
                                    onClick = {},
                                    onLongClick = {
                                        val json = telemetryRing.exportCompactJson(60, "long_press")
                                        Log.i("KubeP0Diag", json)
                                        try {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            cm?.setPrimaryClip(ClipData.newPlainText("KubeP0Diag", json))
                                            diagToastText = "已复制 P0 诊断日志（${telemetryRing.size()} 帧）"
                                        } catch (_: Throwable) {
                                            diagToastText = "已输出 P0 诊断日志至 Logcat (KubeP0Diag)"
                                        }
                                    }
                                )
                            } else baseMod
                        }
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "${draft.scannedFaces.size}/6 · ${ScanRouteGuide.shortFaceTag(activeFace)}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Black,
                        color = KiriColors.White
                    )
                }

                if (draft.undoStack.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .background(KiriColors.Ink.copy(alpha = 0.74f))
                            .border(1.dp, Color.White.copy(alpha = 0.55f))
                            .clickable(role = Role.Button) {
                                lastFlipTransition = null
                                invalidateCapture()
                                onUndoLastFace()
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "撤销",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = KiriColors.White
                        )
                    }
                }

                if (showCompactResetAction && (draft.scannedFaces.isNotEmpty() || draft.filledCellCount > 0)) {
                    Box(
                        modifier = Modifier
                            .background(KiriColors.Ink.copy(alpha = 0.74f))
                            .border(1.dp, KiriColors.Crimson.copy(alpha = 0.85f))
                            .clickable(role = Role.Button) {
                                lastFlipTransition = null
                                invalidateCapture()
                                onResetScan()
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "重置",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = KiriColors.White
                        )
                    }
                }
            }

            // 右上极简工具：仅保留「6面校准」（已彻底移除闪光灯）
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
                    .height(32.dp)
                    .background(KiriColors.Ink.copy(alpha = 0.78f))
                    .border(
                        1.2.dp,
                        if (colorConfig.isCameraCalibrated) Color(0xFF53F27C) else Color.White.copy(alpha = 0.65f)
                    )
                    .clickable(role = Role.Button, onClick = onOpenColorConfig)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (colorConfig.isCameraCalibrated) "已校准" else "6面校准",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Black,
                    color = KiriColors.White
                )
            }

            // 取景区下方状态提示
            val hintText = when {
                diagToastText != null -> diagToastText!!
                detectorError != null -> "${detectorError!!} · 点击重试"
                isLocked && isCoasting -> "目标短暂丢失，请稳住魔方"
                isLocked && !isContinueAllowed -> "正在稳帧对准，请稍稳住魔方"
                hasOverexposed && isLocked -> "局部反光略强，红橙微偏无需死磕，扫完 6 面自动纠偏"
                isLocked -> "已锁定魔方 · 红橙微偏无需死磕，扫完 6 面自动纠偏"
                else -> ScanRouteGuide.stepPrompt(activeFace, draft.scannedFaces.size)
            }
            val bannerBg = when {
                detectorError != null -> KiriColors.Crimson.copy(alpha = 0.86f)
                else -> KiriColors.Ink.copy(alpha = 0.72f)
            }
            val bannerModifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(bannerBg)
                .let { baseMod ->
                    if (detectorError != null) {
                        baseMod.clickable(role = Role.Button) {
                            autoRecoveryAttempts.set(0)
                            autoRebindAttempts.set(0)
                            consecutiveAnalyzeErrors.set(0)
                            detectorError = null
                            synchronized(stateLockObj) {
                                stateMachine.resetToSearching(SystemClock.elapsedRealtime())
                                modeFilter.reset()
                            }
                            lockState = DetectionLockState.SEARCHING
                            isBoxFresh = false
                            isCoasting = false
                            isContinueAllowed = false
                            smoothedViewBox = null
                            liveSmoothedColors = null
                            invalidateCapture()
                            detectorReloadNonce++
                            cameraRestartNonce++
                        }
                    } else baseMod
                }
                .padding(horizontal = 12.dp, vertical = 7.dp)
            Box(modifier = bannerModifier) {
                Text(
                    text = hintText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Black,
                    color = KiriColors.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    // 2. 超大饱满同源 OpenGL ES 3.0 Florian Cut 高定 3D 魔方区（严格 50% 区域）
    val cubeStagePane: @Composable (Modifier) -> Unit = { mod ->
        val showFlipGuideBanner = !isLocked && draft.scannedFaces.isNotEmpty()
        val guideDir = lastFlipTransition?.direction ?: ScanRouteGuide.flipDirectionForTargetFace(activeFace)
        val guideHeadline = lastFlipTransition?.headline ?: ScanRouteGuide.directionHeadlineForTargetFace(activeFace)

        Box(
            modifier = mod
                .clipToBounds()
                .background(KiriColors.Canvas)
        ) {
            InputCube3DCanvas(
                puzzleId = puzzleId,
                faces = draft.faces,
                customHexColors = colorConfig.customHexColors,
                selectedCell = editingCellIdx?.let { idx -> CellKey(activeFace, idx / stdCols, idx % stdCols) },
                highlightCells = emptyList(),
                focusFace = activeFace,
                focusNonce = focusNonce,
                finishMode = finishMode,
                activeScanFace = activeFace,
                liveFaceColors = mergedLiveColors,
                faceOutlineColor = when {
                    isLocked -> LockedOrangeColor
                    else -> IdleCyanColor
                },
                flipTransition = lastFlipTransition,
                flipTransitionNonce = flipTransitionNonce,
                cameraRotateDurationMs = cameraRotateDurationMs,
                directionBannerDirection = guideDir,
                directionBannerText = guideHeadline,
                showDirectionBanner = showFlipGuideBanner,
                interactive = true,
                allowCellClick = isLocked,
                onlyClickFace = activeFace,
                onCellClick = { cell ->
                    if (isLocked && cell.face == activeFace) {
                        val idx = cell.row * stdCols + cell.col
                        editingCellIdx = if (editingCellIdx == idx) null else idx
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            // 左上轻角标：状态 + 回正 + 「重播翻面」
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .background(KiriColors.White)
                        .border(
                            1.5.dp,
                            when {
                                isLocked -> LockedOrangeColor
                                else -> IdleCyanColor
                            }
                        )
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = when {
                            isLocked -> "实时锁定 · ${ScanRouteGuide.shortFaceTag(activeFace)}"
                            else -> "待机搜寻 · ${ScanRouteGuide.shortFaceTag(activeFace)}"
                        },
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Black,
                        color = KiriColors.Ink
                    )
                }

                Box(
                    modifier = Modifier
                        .background(KiriColors.White)
                        .border(1.5.dp, KiriColors.Ink)
                        .clickable(role = Role.Button) { focusNonce = maxOf(focusNonce, flipTransitionNonce) + 1 }
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = "回正",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Black,
                        color = KiriColors.Ink
                    )
                }

                if (lastFlipTransition != null) {
                    Box(
                        modifier = Modifier
                            .background(KiriColors.Ink)
                            .border(1.5.dp, LockedOrangeColor)
                            .clickable(role = Role.Button) {
                                // 重播时同样按当前全局最新速度同步慢放
                                val cur = lastFlipTransition
                                if (cur != null) {
                                    lastFlipTransition = cur.copy(totalMoveMs = cameraRotateDurationMs.coerceAtLeast(650f))
                                }
                                flipTransitionNonce++
                            }
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = "重播翻面",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Black,
                            color = KiriColors.White
                        )
                    }
                }
            }

            // 锁定态点击 3D 魔方当前面任意单格弹出紧凑 6 色微调条
            val activeEditIdx = editingCellIdx
            if (isLocked && activeEditIdx != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .background(KiriColors.White)
                        .border(1.8.dp, KiriColors.Ink)
                        .padding(horizontal = 6.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StickerColor.entries.forEach { sc ->
                        val hex = colorConfig.customHexColors[sc] ?: sc.defaultHex
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .background(Color(ColorScience.hexToRgbInt(hex)))
                                .border(1.5.dp, KiriColors.Ink)
                                .clickable(role = Role.Button) {
                                    faceManualOverrides[activeEditIdx] = sc
                                    editingCellIdx = null
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = sc.zhName,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Black,
                                color = if (sc.darkText) KiriColors.Ink else KiriColors.White
                            )
                        }
                    }
                }
            }

            // 直板机保留原有左/下半区底部悬浮切角实体键「继续 ↻」；折叠屏展开态彻底移除左半区占位，使 3D 预览垂直居中更饱满
            if (!isWideLayout) {
                AnimatedVisibility(
                    visible = isLocked,
                    enter = fadeIn() + slideInVertically { it / 2 },
                    exit = fadeOut() + slideOutVertically { it / 2 },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                ) {
                    val isLastFace = draft.scannedFaces.size >= 5 && activeFace !in draft.scannedFaces
                    KiriChamferKey(
                        modifier = Modifier.width(196.dp).then(freezeOnPress),
                        dark = true,
                        showCrimsonTriangle = canContinue,
                        enabled = canContinue,
                        height = 50.dp,
                        contentDesc = if (isLastFace) "确认最后一面并自动纠偏求解" else "锁定当前面并继续翻面",
                        onClick = onConfirmContinue
                    ) {
                        Text(
                            text = when {
                                isLastFace -> "完成求解 ↻"
                                else -> "继续 ↻"
                            },
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 1.2.sp,
                            color = KiriColors.White
                        )
                    }
                }
            }
        }
    }

    // 双形态严格 50:50 布局：
    // - 折叠屏展开态（Galaxy Z Fold5 横向大屏）：左半 50% 饱满居中 3D 魔方 + 右半 50% 上方相机取景窗 / 下方居中「继续 ↻」按钮
    // - 直板机（竖屏）：上半 50% 相机取景窗 + 下半 50% 3D 魔方（零改动）
    if (isWideLayout) {
        val isLastFace = draft.scannedFaces.size >= 5 && activeFace !in draft.scannedFaces
        Row(modifier = modifier.fillMaxSize()) {
            cubeStagePane(Modifier.weight(1f).fillMaxHeight())
            Box(modifier = Modifier.width(2.dp).fillMaxHeight().background(KiriColors.Ink))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(KiriColors.Canvas)
            ) {
                cameraPane(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.5.dp)
                        .background(KiriColors.Ink)
                )
                // 右半区取景窗正下方固定高度操作槽（防取景窗尺寸跳变），水平居中放置 -6° 切角「继续 ↻」键，留足左侧铰链安全边距与底部间距
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(80.dp)
                        .background(KiriColors.Canvas)
                        .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (isLocked) {
                        KiriChamferKey(
                            modifier = Modifier.width(196.dp).then(freezeOnPress),
                            dark = true,
                            showCrimsonTriangle = canContinue,
                            enabled = canContinue,
                            height = 50.dp,
                            contentDesc = if (isLastFace) "确认最后一面并自动纠偏求解" else "锁定当前面并继续翻面",
                            onClick = onConfirmContinue
                        ) {
                            Text(
                                text = when {
                                    isLastFace -> "完成求解 ↻"
                                    else -> "继续 ↻"
                                },
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Black,
                                letterSpacing = 1.2.sp,
                                color = KiriColors.White
                            )
                        }
                    } else {
                        Text(
                            text = "对准取景框 · 锁定后点击此处继续",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = KiriColors.InkSub,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    } else {
        Column(modifier = modifier.fillMaxSize()) {
            cameraPane(Modifier.weight(1f).fillMaxWidth())
            Box(modifier = Modifier.fillMaxWidth().height(2.dp).background(KiriColors.Ink))
            cubeStagePane(Modifier.weight(1f).fillMaxWidth())
        }
    }
}

/**
 * 纯净细线网格取景框（零 9 个调试小白圈，Void 中心格保持挖空）。
 */
@Composable
private fun PureViewfinderOverlay(
    puzzleId: PuzzleId,
    camRows: Int,
    camCols: Int,
    isLocked: Boolean,
    lockedViewBox: NormRect?,
    isCoasting: Boolean = false,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current.density.coerceAtLeast(1f)
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w < 32f || h < 32f) return@Canvas

        val guideRect = computeViewfinderRect(w, h, camRows, camCols)

        val activeRect = if (isLocked && lockedViewBox != null && lockedViewBox.width > 24f && lockedViewBox.height > 24f) {
            val cropped = lockedViewBox.cropToAspect(camCols.toFloat() / camRows.toFloat())
            val inset = cropped.insetByFraction(0.12f)
            Rect(
                left = inset.left.coerceIn(4f, w - 24f),
                top = inset.top.coerceIn(4f, h - 24f),
                right = inset.right.coerceIn(28f, w - 4f),
                bottom = inset.bottom.coerceIn(28f, h - 4f)
            )
        } else {
            guideRect
        }

        val maskCol = Color(0x520C0D10)
        drawRect(maskCol, Offset.Zero, Size(w, activeRect.top))
        drawRect(maskCol, Offset(0f, activeRect.bottom), Size(w, (h - activeRect.bottom).coerceAtLeast(0f)))
        drawRect(maskCol, Offset(0f, activeRect.top), Size(activeRect.left, activeRect.height))
        drawRect(maskCol, Offset(activeRect.right, activeRect.top), Size((w - activeRect.right).coerceAtLeast(0f), activeRect.height))

        val lineColor = when {
            isLocked && isCoasting -> LockedOrangeColor.copy(alpha = 0.45f)
            isLocked -> LockedOrangeColor
            else -> IdleCyanColor
        }
        val cellW = activeRect.width / camCols.toFloat()
        val cellH = activeRect.height / camRows.toFloat()

        for (c in 1 until camCols) {
            val x = activeRect.left + c * cellW
            drawLine(
                color = lineColor.copy(alpha = if (isLocked) 0.78f else 0.48f),
                start = Offset(x, activeRect.top),
                end = Offset(x, activeRect.bottom),
                strokeWidth = 1.25f * density
            )
        }
        for (r in 1 until camRows) {
            val y = activeRect.top + r * cellH
            drawLine(
                color = lineColor.copy(alpha = if (isLocked) 0.78f else 0.48f),
                start = Offset(activeRect.left, y),
                end = Offset(activeRect.right, y),
                strokeWidth = 1.25f * density
            )
        }

        if (puzzleId.isVoid && camRows == 3 && camCols == 3) {
            val vx0 = activeRect.left + cellW
            val vy0 = activeRect.top + cellH
            drawLine(lineColor.copy(alpha = 0.65f), Offset(vx0 + 5f * density, vy0 + 5f * density), Offset(vx0 + cellW - 5f * density, vy0 + cellH - 5f * density), 1.4f * density)
            drawLine(lineColor.copy(alpha = 0.65f), Offset(vx0 + cellW - 5f * density, vy0 + 5f * density), Offset(vx0 + 5f * density, vy0 + cellH - 5f * density), 1.4f * density)
        }

        if ((puzzleId == PuzzleId.CUBE_3X3 || puzzleId == PuzzleId.CUBOID_3X3X2) && camRows == 3 && camCols == 3) {
            val cx = activeRect.left + 1.5f * cellW
            val cy = activeRect.top + 1.5f * cellH
            val lw = cellW * 0.45f
            val lh = cellH * 0.45f
            drawRect(
                color = lineColor.copy(alpha = 0.55f),
                topLeft = Offset(cx - lw * 0.5f, cy - lh * 0.5f),
                size = Size(lw, lh),
                style = Stroke(width = 1.0f * density, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f * density, 4f * density), 0f))
            )
        }

        drawRect(
            color = lineColor,
            topLeft = activeRect.topLeft,
            size = activeRect.size,
            style = Stroke(width = (if (isLocked) 2.4f else 1.8f) * density)
        )

        val cornerLen = min(activeRect.width, activeRect.height) * 0.14f
        val cornerW = 3.4f * density
        drawLine(lineColor, Offset(activeRect.left, activeRect.top), Offset(activeRect.left + cornerLen, activeRect.top), cornerW, StrokeCap.Square)
        drawLine(lineColor, Offset(activeRect.left, activeRect.top), Offset(activeRect.left, activeRect.top + cornerLen), cornerW, StrokeCap.Square)
        drawLine(lineColor, Offset(activeRect.right, activeRect.top), Offset(activeRect.right - cornerLen, activeRect.top), cornerW, StrokeCap.Square)
        drawLine(lineColor, Offset(activeRect.right, activeRect.top), Offset(activeRect.right, activeRect.top + cornerLen), cornerW, StrokeCap.Square)
        drawLine(lineColor, Offset(activeRect.left, activeRect.bottom), Offset(activeRect.left + cornerLen, activeRect.bottom), cornerW, StrokeCap.Square)
        drawLine(lineColor, Offset(activeRect.left, activeRect.bottom), Offset(activeRect.left, activeRect.bottom - cornerLen), cornerW, StrokeCap.Square)
        drawLine(lineColor, Offset(activeRect.right, activeRect.bottom), Offset(activeRect.right - cornerLen, activeRect.bottom), cornerW, StrokeCap.Square)
        drawLine(lineColor, Offset(activeRect.right, activeRect.bottom), Offset(activeRect.right, activeRect.bottom - cornerLen), cornerW, StrokeCap.Square)
    }
}

internal fun computeViewfinderRect(
    viewW: Float,
    viewH: Float,
    rows: Int,
    cols: Int
): Rect {
    val maxBoxW = viewW * 0.64f
    val maxBoxH = viewH * 0.64f
    val cellSize = min(maxBoxW / cols.toFloat(), maxBoxH / rows.toFloat()).coerceAtLeast(16f)
    val fw = cellSize * cols
    val fh = cellSize * rows
    val left = (viewW - fw) * 0.5f
    val top = (viewH - fh) * 0.5f
    return Rect(left, top, left + fw, top + fh)
}

/**
 * CameraX PreviewView（强制 COMPATIBLE + clipToOutline=true + FILL_CENTER），彻底杜绝视频流溢出遮挡顶部亮白栏。
 */
@Composable
fun CameraXCompatPreview(
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    executor: java.util.concurrent.Executor,
    sessionKey: Int = 0,
    onCameraBound: (Camera) -> Unit,
    onAnalyzeFrame: (androidx.camera.core.ImageProxy) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val latestAnalyze by rememberUpdatedState(onAnalyzeFrame)
    val latestOnBound by rememberUpdatedState(onCameraBound)

    val previewView = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
            clipToOutline = true
        }
    }

    DisposableEffect(lifecycleOwner, sessionKey) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        var boundProvider: ProcessCameraProvider? = null
        var disposed = false
        val listener = Runnable {
            previewView.post {
                try {
                    val provider = providerFuture.get()
                    if (disposed) {
                        provider.unbindAll()
                        return@post
                    }
                    boundProvider = provider
                    val sharedResolutionSelector = ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .build()
                    val preview = Preview.Builder()
                        .setResolutionSelector(sharedResolutionSelector)
                        .build()
                        .also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }
                    val analysis = ImageAnalysis.Builder()
                        .setResolutionSelector(sharedResolutionSelector)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                        .also { ia ->
                            ia.setAnalyzer(executor) { proxy ->
                                if (disposed) {
                                    proxy.close()
                                } else {
                                    latestAnalyze(proxy)
                                }
                            }
                        }

                    provider.unbindAll()
                    val groupBuilder = UseCaseGroup.Builder()
                        .addUseCase(preview)
                        .addUseCase(analysis)
                    previewView.viewPort?.let { groupBuilder.setViewPort(it) }
                    val cam = provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        groupBuilder.build()
                    )
                    latestOnBound(cam)
                } catch (t: Throwable) {
                    Log.w("KubeP0Scan", "CameraX bind failed", t)
                }
            }
        }
        providerFuture.addListener(listener, ContextCompat.getMainExecutor(context))

        onDispose {
            disposed = true
            try {
                boundProvider?.unbindAll()
            } catch (_: Throwable) {
            }
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier.clipToBounds()
    )
}

@Composable
private fun CameraPermissionGate(
    onRequest: () -> Unit,
    onSwitchManual: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(KiriColors.White)
                .border(2.dp, KiriColors.Ink)
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "需要相机权限以启用端侧实时扫色",
                fontSize = 15.sp,
                fontWeight = FontWeight.Black,
                color = KiriColors.Ink
            )
            Text(
                text = "《磁方》100% 离线运行，端侧 TFLite 检测与色度计算仅在本地内存完成，不联网、不保存照片。",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = KiriColors.InkSub
            )
            KiriChamferKey(
                modifier = Modifier.fillMaxWidth(),
                dark = true,
                showCrimsonTriangle = true,
                height = 46.dp,
                onClick = onRequest
            ) {
                Text("授予相机权限", fontSize = 13.sp, fontWeight = FontWeight.Black, color = KiriColors.White)
            }
            KiriChamferKey(
                modifier = Modifier.fillMaxWidth(),
                dark = false,
                height = 44.dp,
                onClick = onSwitchManual
            ) {
                Text("改用 3D 型号 / 折纸手动录入", fontSize = 12.5.sp, fontWeight = FontWeight.Black, color = KiriColors.Ink)
            }
        }
    }
}
