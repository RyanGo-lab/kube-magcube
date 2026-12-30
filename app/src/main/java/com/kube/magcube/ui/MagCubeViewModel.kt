package com.kube.magcube.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kube.magcube.camera.CellKey
import com.kube.magcube.camera.CellSampleResult
import com.kube.magcube.camera.ColorScience
import com.kube.magcube.camera.LabColor
import com.kube.magcube.camera.LabColorResolver
import com.kube.magcube.camera.ScanRouteGuide
import com.kube.magcube.core.audio.AudioMode
import com.kube.magcube.core.audio.KiriAudioEngine
import com.kube.magcube.core.model.CubePattern
import com.kube.magcube.core.model.CubePatterns
import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.Move
import com.kube.magcube.core.model.MoveNotation
import com.kube.magcube.core.model.PatternEntry
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.PuzzleModel
import com.kube.magcube.core.model.StandardCubeState
import com.kube.magcube.core.model.StickerColor
import com.kube.magcube.core.solver.PatternDirectSolver
import com.kube.magcube.core.solver.PuzzleSolver
import com.kube.magcube.core.solver.min2phase.Min2PhaseEngine
import com.kube.magcube.render.ArrowProjectionSnapshot
import com.kube.magcube.render.CubeGLRenderer
import com.kube.magcube.render.FinishMode
import com.kube.magcube.render.FoldLayoutMode
import com.kube.magcube.render.GalleryThumbBundle
import com.kube.magcube.render.OffscreenThumbRenderer
import com.kube.magcube.render.RenderQuality
import com.kube.magcube.ui.input.ColorPaletteConfig
import com.kube.magcube.ui.input.InputDraftState
import com.kube.magcube.ui.input.InputDraftStore
import com.kube.magcube.ui.input.InputMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

enum class BeginnerSpeed(
    val id: String,
    val label: String,
    val turn90Ms: Float,
    val turn180Ms: Float,
    val cameraRotMs: Float,
    val gapMs: Long
) {
    HIGH("high", "高速", 750f, 1300f, 750f, 420L),
    MEDIUM("medium", "中速", 1050f, 1750f, 1050f, 560L),
    LOW("low", "低速", 1400f, 2300f, 1400f, 700L);

    companion object {
        fun fromId(id: String?): BeginnerSpeed = entries.firstOrNull { it.id == id } ?: LOW
    }
}

enum class PlaySpeed(
    val id: String,
    val label: String,
    val durMs: Float,
    val dur180Ms: Float,
    val cameraRotMs: Float,
    val gapMs: Long
) {
    SLOW("slow", "慢速", 720f, 1300f, 720f, 420L),
    NORMAL("normal", "标准", 260f, 440f, 360f, 195L),
    FAST("fast", "极速", 145f, 240f, 240f, 80L);

    companion object {
        fun fromId(id: String?): PlaySpeed = entries.firstOrNull { it.id == id } ?: NORMAL
    }
}

/**
 * 全局统一动效节奏快照（驱动单层 90°/180° 拧动、主舞台镜头自动跟转与扫描 3D 翻面动画同步调速）。
 */
data class EffectiveMotionTiming(
    val turn90Ms: Float,
    val turn180Ms: Float,
    val cameraRotMs: Float,
    val autoPlayGapMs: Long
) {
    fun moveDurationMs(turns: Int): Float = if (turns == 2) turn180Ms else turn90Ms

    companion object {
        fun resolve(
            beginnerMode: Boolean,
            beginnerSpeed: BeginnerSpeed,
            playSpeed: PlaySpeed
        ): EffectiveMotionTiming = if (beginnerMode) {
            EffectiveMotionTiming(
                turn90Ms = beginnerSpeed.turn90Ms,
                turn180Ms = beginnerSpeed.turn180Ms,
                cameraRotMs = beginnerSpeed.cameraRotMs,
                autoPlayGapMs = beginnerSpeed.gapMs
            )
        } else {
            EffectiveMotionTiming(
                turn90Ms = playSpeed.durMs,
                turn180Ms = playSpeed.dur180Ms,
                cameraRotMs = playSpeed.cameraRotMs,
                autoPlayGapMs = playSpeed.gapMs
            )
        }
    }
}

data class MagCubeUiState(
    val puzzleId: PuzzleId = PuzzleId.CUBE_3X3,
    val finishMode: FinishMode = FinishMode.MATTE,
    val renderQuality: RenderQuality = RenderQuality.Q_4K,
    val foldLayoutMode: FoldLayoutMode = FoldLayoutMode.SPLIT,
    val audioMode: AudioMode = AudioMode.MAGNET,
    val playSpeed: PlaySpeed = PlaySpeed.NORMAL,
    val beginnerMode: Boolean = true,
    val beginnerSpeed: BeginnerSpeed = BeginnerSpeed.LOW,
    val layerSwipeEnabled: Boolean = true,
    val autoCam: Boolean = false,
    val isScrambled: Boolean = false,
    val scrambleMoveCount: Int = 0,
    val isScrambling: Boolean = false,
    val isSolving: Boolean = false,
    val isGuiding: Boolean = false,
    val isPlaying: Boolean = false,
    val plan: List<Move> = emptyList(),
    val stepIndex: Int = 0,
    val popNonce: Int = 0,
    val previewingPattern: PatternEntry? = null,
    val guideTargetPatternName: String? = null,
    val scanTargetPattern: PatternEntry? = null,
    val galleryOpen: Boolean = false,
    val settingsOpen: Boolean = false,
    val inputOpen: Boolean = false,
    val inputSessionNonce: Int = 0,
    val colorConfigDialogOpen: Boolean = false,
    val inputDraft: InputDraftState = InputDraftState(),
    val colorConfig: ColorPaletteConfig = ColorPaletteConfig(),
    val solverTablesReady: Boolean = false,
    val toastMessage: String? = null,
    val galleryThumbs: GalleryThumbBundle? = null
) {
    fun effectiveMotionTiming(): EffectiveMotionTiming =
        EffectiveMotionTiming.resolve(beginnerMode, beginnerSpeed, playSpeed)
}

/**
 * 《磁方 · KUBE》唯一状态托管中枢（防折叠屏开合失忆 + animToken 并发锁 + 真离线求解调度）。
 */
class MagCubeViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences("kube_magcube_cfg_v1", Context.MODE_PRIVATE)
    private val cacheFile = File(application.filesDir, "min2phase_tables_v1.bin")

    val audioEngine = KiriAudioEngine()
    val modelRef = AtomicReference(PuzzleModel(PuzzleId.CUBE_3X3))

    private val _uiState = MutableStateFlow(loadInitialState())
    val uiState: StateFlow<MagCubeUiState> = _uiState.asStateFlow()

    private val _arrowSnapshot = MutableStateFlow<ArrowProjectionSnapshot?>(null)
    val arrowSnapshot: StateFlow<ArrowProjectionSnapshot?> = _arrowSnapshot.asStateFlow()

    private val animToken = AtomicLong(0L)
    private var autoPlayJob: Job? = null
    private var toastJob: Job? = null
    private var planStartState: StandardCubeState? = null
    private var previewBackupState: StandardCubeState? = null
    private var previewBackupScrambled: Boolean = false
    private var renderer: CubeGLRenderer? = null
    private var renderRequester: (() -> Unit)? = null

    init {
        val initSt = _uiState.value
        audioEngine.mode = initSt.audioMode
        modelRef.set(PuzzleModel(initSt.puzzleId))

        // 后台异步预热 min2phase 剪枝表并缓存到内部存储（不阻塞首帧渲染）
        viewModelScope.launch(Dispatchers.Default) {
            PuzzleSolver.warmup3x3Tables(cacheFile)
            _uiState.update { it.copy(solverTablesReady = Min2PhaseEngine.isReady()) }
        }
    }

    fun attachRenderer(glRenderer: CubeGLRenderer, requestRender: () -> Unit) {
        renderer = glRenderer
        renderRequester = requestRender
        val st = _uiState.value
        glRenderer.finishMode = st.finishMode
        glRenderer.customHexColors = st.colorConfig.customHexColors
        glRenderer.cameraTweenDurationMs = st.effectiveMotionTiming().cameraRotMs
        glRenderer.guideMove = if (st.isGuiding) st.plan.getOrNull(st.stepIndex) else null
        requestRender()
    }

    fun onArrowSnapshotFromGL(snapshot: ArrowProjectionSnapshot) {
        _arrowSnapshot.value = snapshot
    }

    private fun loadInitialState(): MagCubeUiState {
        val pid = PuzzleId.fromId(prefs.getString("puzzleId", "3x3"))
        val colorCfg = InputDraftStore.loadColorConfig(prefs)
        val draft = InputDraftStore.loadDraft(prefs, pid)
        return MagCubeUiState(
            puzzleId = pid,
            finishMode = FinishMode.fromId(prefs.getString("finish", "matte")),
            renderQuality = RenderQuality.fromId(prefs.getString("quality", "4k")),
            foldLayoutMode = FoldLayoutMode.fromId(prefs.getString("foldLayout", "split")),
            audioMode = AudioMode.fromId(prefs.getString("audio", "magnet")),
            playSpeed = PlaySpeed.fromId(prefs.getString("speed", "normal")),
            beginnerMode = prefs.getBoolean("beginnerMode", true),
            beginnerSpeed = BeginnerSpeed.fromId(prefs.getString("beginnerSpeed", "low")),
            layerSwipeEnabled = prefs.getBoolean("layerSwipeEnabled", true),
            autoCam = prefs.getBoolean("autoCam", false),
            inputDraft = draft,
            colorConfig = colorCfg,
            solverTablesReady = Min2PhaseEngine.isReady()
        )
    }

    private fun savePrefs(st: MagCubeUiState) {
        prefs.edit()
            .putString("puzzleId", st.puzzleId.id)
            .putString("finish", st.finishMode.id)
            .putString("quality", st.renderQuality.id)
            .putString("foldLayout", st.foldLayoutMode.id)
            .putString("audio", st.audioMode.id)
            .putString("speed", st.playSpeed.id)
            .putBoolean("beginnerMode", st.beginnerMode)
            .putString("beginnerSpeed", st.beginnerSpeed.id)
            .putBoolean("layerSwipeEnabled", st.layerSwipeEnabled)
            .putBoolean("autoCam", st.autoCam)
            .apply()
    }

    fun showToast(msg: String, durationMs: Long = 2200L) {
        toastJob?.cancel()
        _uiState.update { it.copy(toastMessage = msg) }
        toastJob = viewModelScope.launch {
            delay(durationMs)
            _uiState.update { if (it.toastMessage == msg) it.copy(toastMessage = null) else it }
        }
    }

    private fun cancelActiveAnim(commit: Boolean): Long {
        val newToken = animToken.incrementAndGet()
        autoPlayJob?.cancel()
        autoPlayJob = null
        renderer?.cancelAnimation(commit)
        return newToken
    }

    fun stopPlaying() {
        autoPlayJob?.cancel()
        autoPlayJob = null
        _uiState.update { it.copy(isPlaying = false) }
    }

    /**
     * 切后台时立即停止演播定时器、取消进行中动画（并安全落地已开始的转动）、持久化录入草稿并释放音频资源。
     */
    fun onAppBackground() {
        stopPlaying()
        if (_uiState.value.isScrambling) {
            cancelActiveAnim(commit = true)
            _uiState.update { it.copy(isScrambling = false, isScrambled = !modelRef.get().isSolved()) }
        }
        InputDraftStore.saveDraft(prefs, _uiState.value.inputDraft)
        audioEngine.releaseActive()
    }

    /**
     * 完整重置录入会话：清空全部已扫面、原始 Lab、诊断与高亮，重置进度 0/6、3D 至第 1 面微斜正面、检测锁回青色待机。
     */
    private fun createFreshInputDraft(puzzleId: PuzzleId, mode: InputMode = InputMode.CAMERA, paintColor: StickerColor = StickerColor.W): InputDraftState {
        // 相机模式起手全空面，确保扫哪面涂哪面、未扫面干净浅石膏灰不干扰空间方位判断
        val emptyFaces = LinkedHashMap<Face, List<StickerColor?>>(6).apply {
            for (face in Face.STANDARD_ORDER) {
                val (r, c) = puzzleId.faceDims(face)
                put(face, List(r * c) { null })
            }
        }
        return InputDraftState(
            puzzleId = puzzleId,
            activeMode = mode,
            faces = emptyFaces,
            rawSamples = InputDraftState.emptyRawSamples(puzzleId),
            manualEditedCells = emptySet(),
            scannedFaces = emptySet(),
            activeScanFace = ScanRouteGuide.FIRST_FACE,
            selectedCell = InputDraftState.firstEditableCell(puzzleId),
            activePaintColor = paintColor,
            undoStack = emptyList(),
            auditResult = null,
            isAuditing = false,
            wbLocked = false
        )
    }

    /**
     * Round 2 修复 5：每次从主舞台重新进入录入工作台时，100% 自动执行 resetSession() 全量重置，
     * 仅在录入工作台内部切换「照相机 ↔ 型号 ↔ 折纸」三个 Tab 时保留当前进度。
     */
    fun openInput() {
        val st = _uiState.value
        if (st.isScrambling || st.isSolving) return
        if (st.previewingPattern != null) {
            exitPatternPreview(silent = true)
        }
        audioEngine.playClick()
        stopPlaying()
        cancelActiveAnim(commit = true)
        val freshDraft = createFreshInputDraft(
            puzzleId = _uiState.value.puzzleId,
            mode = InputMode.CAMERA,
            paintColor = _uiState.value.inputDraft.activePaintColor
        )
        InputDraftStore.clearDraft(prefs, _uiState.value.puzzleId)
        _uiState.update {
            it.copy(
                inputOpen = true,
                inputSessionNonce = it.inputSessionNonce + 1,
                galleryOpen = false,
                settingsOpen = false,
                colorConfigDialogOpen = false,
                guideTargetPatternName = null,
                scanTargetPattern = null,
                inputDraft = freshDraft
            )
        }
    }

    /**
     * 展厅短按「扫描实物直达」：携带目标花式进入相机扫码识别流程（保留主舞台原魔方状态，供中途点「当前态直达」无缝兜底）。
     */
    fun openInputForPattern(pattern: PatternEntry) {
        val st = _uiState.value
        if (st.isScrambling || st.isSolving) return
        if (st.previewingPattern != null) {
            exitPatternPreview(silent = true)
        }
        audioEngine.playClick()
        stopPlaying()
        cancelActiveAnim(commit = true)
        val freshDraft = createFreshInputDraft(
            puzzleId = pattern.puzzleId,
            mode = InputMode.CAMERA,
            paintColor = _uiState.value.inputDraft.activePaintColor
        )
        InputDraftStore.clearDraft(prefs, pattern.puzzleId)
        _uiState.update {
            it.copy(
                inputOpen = true,
                inputSessionNonce = it.inputSessionNonce + 1,
                galleryOpen = false,
                settingsOpen = false,
                colorConfigDialogOpen = false,
                guideTargetPatternName = null,
                scanTargetPattern = pattern,
                inputDraft = freshDraft
            )
        }
    }

    /**
     * 相机扫码页兜底按钮「当前态直达」：立即关闭并释放相机预览，直接携带目标花式走原本「从当前态直达」计算与引导流程。
     */
    fun fallbackDirectFromScan() {
        val target = _uiState.value.scanTargetPattern ?: return
        val draftPid = _uiState.value.inputDraft.puzzleId
        InputDraftStore.clearDraft(prefs, draftPid)
        val freshDraft = createFreshInputDraft(_uiState.value.puzzleId)
        _uiState.update {
            it.copy(
                inputOpen = false,
                colorConfigDialogOpen = false,
                scanTargetPattern = null,
                inputDraft = freshDraft
            )
        }
        solveDirectToPattern(target)
    }

    fun closeInput() {
        audioEngine.playClick()
        val pid = _uiState.value.puzzleId
        InputDraftStore.clearDraft(prefs, _uiState.value.inputDraft.puzzleId)
        val freshDraft = createFreshInputDraft(pid)
        _uiState.update {
            it.copy(
                inputOpen = false,
                colorConfigDialogOpen = false,
                scanTargetPattern = null,
                inputDraft = freshDraft
            )
        }
        renderRequester?.invoke()
    }

    fun setInputMode(mode: InputMode) {
        if (_uiState.value.inputDraft.activeMode == mode) return
        audioEngine.playClick()
        _uiState.update { st ->
            val updated = st.inputDraft.copy(activeMode = mode)
            InputDraftStore.saveDraft(prefs, updated)
            st.copy(inputDraft = updated)
        }
    }

    fun selectInputCell(cell: CellKey) {
        val pid = _uiState.value.inputDraft.puzzleId
        if (LabColorResolver.isVoidCenter(pid, cell.row, cell.col)) return
        audioEngine.playClick()
        _uiState.update { st ->
            val updated = st.inputDraft.copy(selectedCell = cell)
            InputDraftStore.saveDraft(prefs, updated)
            st.copy(inputDraft = updated)
        }
    }

    fun setActivePaintColor(color: StickerColor) {
        audioEngine.playClick()
        _uiState.update { st ->
            val updated = st.inputDraft.copy(activePaintColor = color)
            InputDraftStore.saveDraft(prefs, updated)
            st.copy(inputDraft = updated)
        }
    }

    fun selectScanFace(face: Face) {
        audioEngine.playClick()
        _uiState.update { st ->
            val updated = st.inputDraft.copy(
                activeScanFace = face,
                selectedCell = CellKey(face, 0, 0)
            )
            InputDraftStore.saveDraft(prefs, updated)
            st.copy(inputDraft = updated)
        }
    }

    /**
     * 在「型号」3D 或「折纸」2D 模式下对指定格填色（支持自动步进与撤销栈持久化）。
     */
    fun paintCell(
        cell: CellKey,
        color: StickerColor,
        autoAdvance: Boolean = true,
        reverifyImmediately: Boolean = false
    ) {
        val currentDraft = _uiState.value.inputDraft
        val pid = currentDraft.puzzleId
        if (LabColorResolver.isVoidCenter(pid, cell.row, cell.col)) return

        audioEngine.playClick()
        val (rows, cols) = pid.faceDims(cell.face)
        val idx = cell.row * cols + cell.col
        if (idx !in 0 until rows * cols) return

        val prevSnap = currentDraft.snapshot()
        val newUndo = (currentDraft.undoStack + prevSnap).takeLast(60)
        val newFaces = currentDraft.faces.toMutableMap()
        val faceList = (newFaces[cell.face] ?: List(rows * cols) { null }).toMutableList()
        faceList[idx] = color
        newFaces[cell.face] = faceList

        val newManual = currentDraft.manualEditedCells + cell
        val nextSelected = if (autoAdvance) {
            InputDraftState.nextAutoAdvanceCell(pid, newFaces, cell)
        } else {
            cell
        }

        val updated = currentDraft.copy(
            faces = newFaces,
            manualEditedCells = newManual,
            selectedCell = nextSelected,
            activePaintColor = color,
            undoStack = newUndo,
            auditResult = if (reverifyImmediately) currentDraft.auditResult else null
        )
        InputDraftStore.saveDraft(prefs, updated)
        _uiState.update { it.copy(inputDraft = updated) }

        if (reverifyImmediately || (updated.isAllFilled && currentDraft.auditResult != null)) {
            runInputAuditAndSolve(autoSwitchToModelOnError = false)
        }
    }

    fun paintSelectedCell(color: StickerColor) {
        val cell = _uiState.value.inputDraft.selectedCell
        paintCell(cell = cell, color = color, autoAdvance = true, reverifyImmediately = false)
    }

    /**
     * 人话诊断卡片一键双色快修：改完立刻重验，通过直接进入 Round 1 求解器。
     */
    fun applyQuickFixColor(cell: CellKey, color: StickerColor) {
        paintCell(cell = cell, color = color, autoAdvance = false, reverifyImmediately = true)
    }

    /**
     * Round 2 纯手动「继续 ↻」确认锁定单面回调：
     * 保存原始 CIE Lab 与用户的单格手改覆写供终审，同步 3D 预览并推至下一待扫面；第 6 面确认后自动触发全局 CIE Lab 终审。
     */
    fun onCameraFaceCaptured(
        face: Face,
        samples: List<CellSampleResult?>,
        manualColorOverrides: Map<Int, StickerColor> = emptyMap(),
        frozenPreview: List<StickerColor?>? = null
    ) {
        val st = _uiState.value
        val draft = st.inputDraft
        val pid = draft.puzzleId
        val (rows, cols) = pid.faceDims(face)
        if (draft.isAuditing || draft.activeScanFace != face || samples.size != rows * cols ||
            (frozenPreview != null && frozenPreview.size != rows * cols)) return

        audioEngine.playClick()
        val prevSnap = draft.snapshot()
        val newUndo = (draft.undoStack + prevSnap).takeLast(60)

        val liveClassified = frozenPreview ?: run {
            val basePalette = if (st.colorConfig.isCameraCalibrated) {
                st.colorConfig.calibratedLabs
            } else {
                ColorScience.stickerlessReferenceLabPalette()
            }
            val livePalette = LabColorResolver.buildLivePaletteFromLockedCenters(
                puzzleId = pid,
                basePalette = basePalette,
                scannedFaces = draft.scannedFaces,
                rawSamples = draft.rawSamples,
                faces = draft.faces
            )
            val allLabsForWb = ArrayList<LabColor>(64)
            for (f in draft.scannedFaces) {
                draft.rawSamples[f]?.forEach { s -> if (s != null) allLabsForWb.add(s.lab) }
            }
            samples.forEach { s -> if (s != null) allLabsForWb.add(s.lab) }
            val (wbA, wbB) = ColorScience.estimateWhitePointShift(allLabsForWb)

            LabColorResolver.classifyFaceWithLiveCenter(
                puzzleId = pid,
                face = face,
                standardOrderedSamples = samples,
                baseLivePalette = livePalette,
                wbShiftA = wbA,
                wbShiftB = wbB
            )
        }

        val previewFaceColors = MutableList<StickerColor?>(rows * cols) { idx ->
            val r = idx / cols; val c = idx % cols
            if (LabColorResolver.isVoidCenter(pid, r, c)) {
                null
            } else {
                manualColorOverrides[idx] ?: liveClassified.getOrNull(idx)
            }
        }

        val newFaces = draft.faces.toMutableMap()
        newFaces[face] = previewFaceColors

        val newRawSamples = draft.rawSamples.toMutableMap()
        newRawSamples[face] = samples.mapIndexed { idx, s ->
            val r = idx / cols; val c = idx % cols
            if (LabColorResolver.isVoidCenter(pid, r, c)) null else s
        }

        // 重扫该面时清除旧手动覆写，并写入本次点击「继续 ↻」前用户手改的单格
        val newManual = draft.manualEditedCells
            .filterNot { it.face == face }
            .toMutableSet()
        for (idx in manualColorOverrides.keys) {
            if (idx in 0 until rows * cols) {
                val r = idx / cols; val c = idx % cols
                if (!LabColorResolver.isVoidCenter(pid, r, c)) {
                    newManual.add(CellKey(face, r, c))
                }
            }
        }

        val newScanned = draft.scannedFaces + face
        val nextFace = ScanRouteGuide.nextUnscannedFace(newScanned, face) ?: face

        val updated = draft.copy(
            faces = newFaces,
            rawSamples = newRawSamples,
            manualEditedCells = newManual,
            scannedFaces = newScanned,
            activeScanFace = nextFace,
            selectedCell = CellKey(nextFace, 0, 0),
            undoStack = newUndo,
            auditResult = null,
            wbLocked = true // 拍完首面后自动锁定 AE/AWB 白平衡
        )
        InputDraftStore.saveDraft(prefs, updated)
        _uiState.update { it.copy(inputDraft = updated) }

        if (newScanned.size == 6 || updated.isAllFilled) {
            showToast("6 面已锁定，正在执行 CIE Lab 全局校准与物理校验…", 1600L)
            runInputAuditAndSolve(autoSwitchToModelOnError = true)
        } else {
            showToast("已锁定 ${ScanRouteGuide.shortFaceTag(face)}（${newScanned.size}/6）", 1100L)
        }
    }

    fun undoInput() {
        val draft = _uiState.value.inputDraft
        if (draft.undoStack.isEmpty()) {
            showToast("没有可撤销的步骤")
            return
        }
        audioEngine.playClick()
        val last = draft.undoStack.last()
        val updated = draft.copy(
            faces = last.faces,
            rawSamples = last.rawSamples,
            manualEditedCells = last.manualEditedCells,
            scannedFaces = last.scannedFaces,
            activeScanFace = last.activeScanFace,
            selectedCell = last.selectedCell,
            undoStack = draft.undoStack.dropLast(1),
            auditResult = null
        )
        InputDraftStore.saveDraft(prefs, updated)
        _uiState.update { it.copy(inputDraft = updated) }
    }

    fun resetInputDraft() {
        audioEngine.playClick()
        val draft = _uiState.value.inputDraft
        val pid = draft.puzzleId
        val fresh = createFreshInputDraft(
            puzzleId = pid,
            mode = draft.activeMode,
            paintColor = draft.activePaintColor
        )
        InputDraftStore.clearDraft(prefs, pid)
        _uiState.update { it.copy(inputDraft = fresh) }
        showToast("已重新启动并重置相机状态")
    }

    /**
     * CIE Lab L1→L4 全局终审并 100% 打通 Round 1 真离线求解器。
     */
    fun runInputAuditAndSolve(autoSwitchToModelOnError: Boolean = false) {
        val st = _uiState.value
        val draft = st.inputDraft
        if (draft.isAuditing) return

        _uiState.update { it.copy(inputDraft = it.inputDraft.copy(isAuditing = true)) }

        viewModelScope.launch {
            val audit = withContext(Dispatchers.Default) {
                val pid = draft.puzzleId
                val refPalette = st.colorConfig.calibratedLabs

                // 判断 6 面是否全部具备原始相机 Lab 样本（不含 Void 中心）
                val allLabPresent = Face.STANDARD_ORDER.all { face ->
                    val (rows, cols) = pid.faceDims(face)
                    val list = draft.rawSamples[face]
                    if (list == null || list.size != rows * cols) false
                    else (0 until rows * cols).all { idx ->
                        val r = idx / cols; val c = idx % cols
                        LabColorResolver.isVoidCenter(pid, r, c) || list[idx] != null
                    }
                }

                if (allLabPresent) {
                    val manualMap = LinkedHashMap<CellKey, StickerColor>()
                    for (key in draft.manualEditedCells) {
                        val col = draft.faces[key.face]?.getOrNull(key.linearIndex(pid))
                        if (col != null) manualMap[key] = col
                    }
                    LabColorResolver.auditScannedCube(
                        puzzleId = pid,
                        rawSamples = draft.rawSamples,
                        referencePalette = refPalette,
                        manualOverrides = manualMap
                    )
                } else {
                    val flatSamples = LinkedHashMap<CellKey, CellSampleResult>()
                    for (face in Face.STANDARD_ORDER) {
                        val (rows, cols) = pid.faceDims(face)
                        val list = draft.rawSamples[face] ?: continue
                        for (r in 0 until rows) {
                            for (c in 0 until cols) {
                                val s = list.getOrNull(r * cols + c) ?: continue
                                flatSamples[CellKey(face, r, c)] = s
                            }
                        }
                    }
                    LabColorResolver.auditManualState(
                        state = draft.toStandardCubeState(),
                        rawSamples = flatSamples,
                        referencePalette = refPalette
                    )
                }
            }

            if (audit.passed) {
                val pid = draft.puzzleId
                // 第 6 面扫完跳回主舞台：全对称魔方（3×3、2×2、Void）将第 6 面直接重映射为主舞台正面 F，零寻找直接跟拧第一步！
                val cameFromCameraSixFaces = draft.scannedFaces.size >= 6 || draft.hasAnyScannedLab
                val finalState = if (cameFromCameraSixFaces && !pid.isCuboid) {
                    ScanRouteGuide.remapStateLastFaceAsFront(audit.resolvedState)
                } else {
                    audit.resolvedState
                }
                val rebuilt = PuzzleModel(pid)
                val loaded = rebuilt.loadFromStandardState(finalState)
                if (!loaded) {
                    val fallbackAudit = LabColorResolver.auditManualState(audit.resolvedState)
                    _uiState.update {
                        it.copy(
                            inputDraft = it.inputDraft.copy(
                                faces = audit.resolvedState.faces,
                                auditResult = fallbackAudit,
                                isAuditing = false
                            )
                        )
                    }
                    showToast("3D 块体姿态重建失败，请复核高亮格")
                    return@launch
                }

                // 同步终审后的真实色态至主舞台 3D 模型，并将主舞台视角对准正面（即用户手里刚扫完的第 6 面）
                cancelActiveAnim(commit = false)
                planStartState = null
                modelRef.set(rebuilt)
                renderer?.guideMove = null
                if (cameFromCameraSixFaces) {
                    if (pid.isCuboid) {
                        renderer?.tweenToHome(_uiState.value.effectiveMotionTiming().cameraRotMs)
                    } else {
                        renderer?.snapToHome()
                    }
                }

                val clearedDraft = createFreshInputDraft(pid, mode = draft.activeMode, paintColor = draft.activePaintColor)
                InputDraftStore.clearDraft(prefs, pid)

                val targetPattern = _uiState.value.scanTargetPattern
                val solvedNow = rebuilt.isSolved()
                _uiState.update {
                    it.copy(
                        puzzleId = pid,
                        inputOpen = false,
                        colorConfigDialogOpen = false,
                        scanTargetPattern = null,
                        isScrambled = !solvedNow,
                        isGuiding = false,
                        isPlaying = false,
                        plan = emptyList(),
                        stepIndex = 0,
                        inputDraft = clearedDraft
                    )
                }
                if (pid != st.puzzleId) {
                    savePrefs(_uiState.value)
                }
                renderRequester?.invoke()

                if (targetPattern != null) {
                    // 展厅携带目标花式扫码完成：直接计算从实物当前态到目标花式的变换步骤并进入引导（即使实物为复原态也照常求解）
                    if (audit.autoCorrectedCells.isNotEmpty()) {
                        showToast("L3 自动纠偏 ${audit.autoCorrectedCells.size} 格，正在计算直达「${targetPattern.name}」…", 1800L)
                    }
                    solveCurrentModelToPattern(finalState, targetPattern)
                } else if (solvedNow) {
                    audioEngine.playSolvedDual()
                    showToast("录入色态已处于复原态")
                } else {
                    if (audit.autoCorrectedCells.isNotEmpty()) {
                        showToast("L3 自动纠偏 ${audit.autoCorrectedCells.size} 格，正在求解…", 1800L)
                    }
                    // 100% 打通 Round 1 真离线求解器并进入分步引导
                    enterSolve()
                }
            } else {
                // 校验未通过：100% 保留全部已录数据 + 人话诊断 + 高亮 Top 2~4 低置信度格
                val firstSuspicious = audit.diagnosis?.suspiciousCells?.firstOrNull()?.cell
                val nextMode = if (autoSwitchToModelOnError && draft.activeMode == InputMode.CAMERA) {
                    InputMode.MODEL_3D
                } else {
                    draft.activeMode
                }
                val updated = draft.copy(
                    activeMode = nextMode,
                    faces = audit.resolvedState.faces,
                    selectedCell = firstSuspicious ?: draft.selectedCell,
                    auditResult = audit,
                    isAuditing = false
                )
                InputDraftStore.saveDraft(prefs, updated)
                _uiState.update { it.copy(inputDraft = updated) }
            }
        }
    }

    fun dismissAuditDiagnosis() {
        _uiState.update { st ->
            st.copy(inputDraft = st.inputDraft.copy(auditResult = null))
        }
    }

    // ---- 配置颜色弹窗与相机实拍吸色校准 ----
    fun openColorConfigDialog() {
        audioEngine.playClick()
        _uiState.update { it.copy(colorConfigDialogOpen = true) }
    }

    fun closeColorConfigDialog() {
        audioEngine.playClick()
        _uiState.update { it.copy(colorConfigDialogOpen = false) }
    }

    fun updateSingleColorHex(color: StickerColor, hex: String) {
        audioEngine.playClick()
        val cur = _uiState.value.colorConfig
        val newHex = cur.customHexColors.toMutableMap().apply { put(color, hex) }
        val newLab = cur.calibratedLabs.toMutableMap().apply { put(color, ColorScience.hexToLab(hex)) }
        val nextCfg = cur.copy(customHexColors = newHex, calibratedLabs = newLab)
        applyColorConfig(nextCfg)
    }

    fun applyCameraCalibratedColors(samples: Map<StickerColor, CellSampleResult>) {
        if (samples.isEmpty()) return
        audioEngine.playSolvedDual()
        val cur = _uiState.value.colorConfig
        val newHex = cur.customHexColors.toMutableMap()
        val newLab = cur.calibratedLabs.toMutableMap()
        for ((color, sample) in samples) {
            newLab[color] = sample.lab
            newHex[color] = ColorScience.rgbIntToHex(sample.previewRgb)
        }
        val nextCfg = ColorPaletteConfig(
            customHexColors = newHex,
            calibratedLabs = newLab,
            isCameraCalibrated = true
        )
        applyColorConfig(nextCfg)
        showToast("已完成 6 面中心实拍吸色校准")
    }

    fun resetColorConfigToDefault() {
        audioEngine.playClick()
        applyColorConfig(ColorPaletteConfig())
        showToast("已恢复赛级标准 6 色")
    }

    private fun applyColorConfig(cfg: ColorPaletteConfig) {
        InputDraftStore.saveColorConfig(prefs, cfg)
        renderer?.customHexColors = cfg.customHexColors
        renderRequester?.invoke()
        _uiState.update { it.copy(colorConfig = cfg) }
        if (_uiState.value.galleryThumbs != null) bakeGalleryThumbsIfNeeded()
    }

    fun openGallery() {
        audioEngine.playClick()
        _uiState.update { it.copy(galleryOpen = true, settingsOpen = false) }
        bakeGalleryThumbsIfNeeded()
    }

    fun closeGallery() {
        audioEngine.playClick()
        _uiState.update { it.copy(galleryOpen = false) }
    }

    fun openSettings() {
        audioEngine.playClick()
        _uiState.update { it.copy(settingsOpen = true, galleryOpen = false) }
    }

    fun closeSettings() {
        audioEngine.playClick()
        _uiState.update { it.copy(settingsOpen = false) }
    }

    fun updateGalleryVisiblePatternIds(patternIds: Collection<String>) {
        OffscreenThumbRenderer.updateVisiblePatternIds(patternIds)
    }

    private fun bakeGalleryThumbsIfNeeded() {
        val st = _uiState.value
        val colors = st.colorConfig.customHexColors
        // 优先同步命中内存 LRU，第二次起 0ms 瞬显零白块
        OffscreenThumbRenderer.peekMemoryBundle(st.finishMode, colors)?.let { memSnap ->
            _uiState.update { it.copy(galleryThumbs = memSnap) }
        }
        val app = getApplication<Application>()
        OffscreenThumbRenderer.loadAndWarmupAsync(
            finishMode = st.finishMode,
            customHexColors = colors,
            filesDir = app.filesDir,
            legacyCacheDir = app.cacheDir,
            priorityPuzzleId = st.puzzleId
        ) { bundle ->
            _uiState.update { it.copy(galleryThumbs = bundle) }
        }
    }

    fun selectPuzzle(id: PuzzleId, silent: Boolean = false, closeGalleryAfter: Boolean = true) {
        if (!silent) audioEngine.playClick()
        cancelActiveAnim(commit = false)
        planStartState = null
        previewBackupState = null
        previewBackupScrambled = false
        InputDraftStore.saveDraft(prefs, _uiState.value.inputDraft)
        val nextDraft = InputDraftStore.loadDraft(prefs, id)
        modelRef.set(PuzzleModel(id))
        renderer?.guideMove = null
        renderRequester?.invoke()
        _uiState.update {
            it.copy(
                puzzleId = id,
                isScrambled = false,
                scrambleMoveCount = 0,
                isScrambling = false,
                isSolving = false,
                isGuiding = false,
                isPlaying = false,
                plan = emptyList(),
                stepIndex = 0,
                previewingPattern = null,
                guideTargetPatternName = null,
                galleryOpen = if (closeGalleryAfter) false else it.galleryOpen,
                inputDraft = nextDraft
            )
        }
        savePrefs(_uiState.value)
        if (!silent) showToast("切换至 ${id.displayName}")
    }

    fun selectPuzzleKeepGallery(id: PuzzleId) {
        selectPuzzle(id = id, silent = false, closeGalleryAfter = false)
    }

    /**
     * 花式双模式①「试看效果」：无损备份用户当前魔方状态，在主舞台临时展示目标花式，
     * 点顶部提示条「返回原状」或系统返回键立即无损恢复（支持从长方体态临时试看 3×3 花式并无损返回原长方体）。
     */
    fun previewPattern(pattern: PatternEntry) {
        val st = _uiState.value
        if (st.isScrambling || st.isSolving) return

        audioEngine.playClick()
        stopPlaying()
        cancelActiveAnim(commit = true)

        // 仅在首次进入预览态时备份用户原魔方状态，连看多个花式绝不覆盖原状备份
        if (previewBackupState == null) {
            previewBackupState = modelRef.get().exportStandardState()
            previewBackupScrambled = _uiState.value.isScrambled
        }

        val previewModel = PuzzleModel(pattern.puzzleId)
        if (!previewModel.loadFromStandardState(pattern.targetState)) {
            showToast("花式预览重建失败")
            return
        }
        modelRef.set(previewModel)
        renderer?.guideMove = null
        renderer?.tweenToHome(_uiState.value.effectiveMotionTiming().cameraRotMs)
        renderRequester?.invoke()

        _uiState.update {
            it.copy(
                galleryOpen = false,
                settingsOpen = false,
                isGuiding = false,
                isPlaying = false,
                plan = emptyList(),
                stepIndex = 0,
                guideTargetPatternName = null,
                previewingPattern = pattern
            )
        }
    }

    /**
     * 无损退出花式预览，精确恢复用户原魔方状态。
     */
    fun exitPatternPreview(silent: Boolean = false) {
        if (_uiState.value.previewingPattern == null) return
        if (!silent) audioEngine.playClick()
        cancelActiveAnim(commit = false)

        val backup = previewBackupState
        val wasScrambled = previewBackupScrambled
        previewBackupState = null
        previewBackupScrambled = false

        if (backup != null) {
            val restored = PuzzleModel(backup.puzzleId)
            if (restored.loadFromStandardState(backup)) {
                modelRef.set(restored)
            }
        }
        renderer?.guideMove = null
        renderRequester?.invoke()

        _uiState.update {
            it.copy(
                puzzleId = backup?.puzzleId ?: it.puzzleId,
                previewingPattern = null,
                isScrambled = wasScrambled
            )
        }
        if (!silent) showToast("已无损恢复原魔方状态")
    }

    /**
     * 花式双模式②「从当前态直达」：
     * 以当前主舞台真实状态 C（若正在预览则先无损恢复原状 C；若当前为长方体则自动切回对应正方体型号如 3×3）为起点、目标花式 P 为终点，
     * 优先群论相对态变换求解最短直达步，Void 奇偶自动兜底复原+生成公式并合并化简，无缝接入步骤播放器与新手三档速。
     */
    fun solveDirectToPattern(pattern: PatternEntry) {
        val st = _uiState.value
        if (st.isScrambling || st.isSolving) return

        audioEngine.playClick()
        stopPlaying()
        cancelActiveAnim(commit = true)

        // 若处于预览态，先无损恢复到用户原魔方状态 C 再求解
        if (st.previewingPattern != null) {
            exitPatternPreview(silent = true)
        }

        val switchedFromCuboid = _uiState.value.puzzleId != pattern.puzzleId
        if (switchedFromCuboid) {
            selectPuzzle(pattern.puzzleId, silent = true, closeGalleryAfter = true)
        }

        val currentState = modelRef.get().exportStandardState()
        solveCurrentModelToPattern(currentState, pattern)
    }

    private fun solveCurrentModelToPattern(currentState: StandardCubeState, pattern: PatternEntry) {
        _uiState.update {
            it.copy(
                galleryOpen = false,
                settingsOpen = false,
                isSolving = true
            )
        }

        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                if (currentState.puzzleId == PuzzleId.CUBE_3X3 || currentState.puzzleId == PuzzleId.VOID_3X3) {
                    PuzzleSolver.warmup3x3Tables(cacheFile)
                }
                PatternDirectSolver.solveDirectToPattern(currentState, pattern)
            }

            if (!result.success) {
                _uiState.update { it.copy(isSolving = false, solverTablesReady = Min2PhaseEngine.isReady()) }
                showToast(result.errorMessage ?: "无法求解直达路径")
                return@launch
            }

            if (result.alreadyAtTarget || result.moves.isEmpty()) {
                _uiState.update { it.copy(isSolving = false, solverTablesReady = Min2PhaseEngine.isReady()) }
                showToast("当前魔方已处于「${pattern.name}」图案")
                return@launch
            }

            val solution = result.moves
            planStartState = currentState
            renderer?.guideMove = solution.first()
            val timing = _uiState.value.effectiveMotionTiming()
            if (_uiState.value.autoCam) {
                renderer?.ensureFaceVisible(solution.first().face, timing.cameraRotMs)
            }
            renderRequester?.invoke()

            _uiState.update {
                it.copy(
                    isSolving = false,
                    isGuiding = true,
                    isPlaying = false,
                    plan = solution,
                    stepIndex = 0,
                    guideTargetPatternName = pattern.name,
                    popNonce = it.popNonce + 1,
                    solverTablesReady = Min2PhaseEngine.isReady()
                )
            }
            showToast("直达「${pattern.name}」· 共 ${solution.size} 步")
        }
    }

    /**
     * 物理硬隔离校验：仅当开关开启 + 正方体 + 自由态（非播放/引导/打乱/求解/预览/录入/抽屉打开）时允许主舞台搓层。
     */
    fun canSwipeLayerNow(): Boolean {
        val st = _uiState.value
        return st.layerSwipeEnabled &&
            !st.puzzleId.isCuboid &&
            !st.isGuiding &&
            !st.isPlaying &&
            !st.isScrambling &&
            !st.isSolving &&
            st.previewingPattern == null &&
            !st.inputOpen &&
            !st.colorConfigDialogOpen &&
            !st.galleryOpen &&
            !st.settingsOpen
    }

    /**
     * 开始新一轮手势前，若上一步搓层吸附动画仍在收尾，立刻落地至 90° 整数正交网格以支持高速连续搓层。
     */
    fun prepareManualLayerSwipe() {
        if (renderer?.hasActiveAnimation() == true) {
            cancelActiveAnim(commit = true)
            val solvedNow = modelRef.get().isSolved()
            _uiState.update { it.copy(isScrambled = !solvedNow) }
        }
    }

    /**
     * 自由态手指搓层松手收尾：吸附至 ±90° 并提交模型，或平滑回弹回 0°。
     */
    fun commitManualLayerSwipe(commitMove: Move?, durationMs: Float) {
        val tok = animToken.incrementAndGet()
        if (commitMove != null) {
            audioEngine.playTurn(isDouble = false, isPrime = commitMove.turns == 3)
        }
        val wasScrambled = _uiState.value.isScrambled
        val r = renderer
        if (r == null) {
            if (commitMove != null) {
                modelRef.get().applyMove(commitMove)
                val solvedNow = modelRef.get().isSolved()
                _uiState.update { it.copy(isScrambled = !solvedNow) }
            }
            return
        }
        r.finishInteractiveLayer(commitMove, durationMs, tok) { finishedTok, committed ->
            viewModelScope.launch(Dispatchers.Main) {
                if (finishedTok == animToken.get() && committed) {
                    val solvedNow = modelRef.get().isSolved()
                    _uiState.update { it.copy(isScrambled = !solvedNow) }
                    if (wasScrambled && solvedNow) {
                        audioEngine.playSolvedDual()
                        showToast("SOLVED · 手动还原完成")
                    }
                }
            }
        }
    }

    fun applyPattern(pattern: CubePattern) {
        audioEngine.playClick()
        selectPuzzle(PuzzleId.CUBE_3X3, silent = true)
        val moves = MoveNotation.parse(pattern.moves)
        runMoveSequence(moves, doneMsg = "已拧出「${pattern.name}」")
    }

    fun scrambleCurrent() {
        val st = _uiState.value
        if (st.isScrambling || st.isSolving) return
        if (st.previewingPattern != null) {
            exitPatternPreview(silent = true)
        }
        audioEngine.playClick()
        val moves = MoveNotation.makeScramble(_uiState.value.puzzleId)
        runMoveSequence(moves, doneMsg = "已随机打乱 · 共 ${moves.size} 步")
    }

    private fun runMoveSequence(moves: List<Move>, doneMsg: String) {
        if (moves.isEmpty()) return
        exitGuide(silent = true)
        cancelActiveAnim(commit = true)
        _uiState.update { it.copy(isScrambling = true) }

        val queue = ArrayDeque(moves)
        fun next() {
            if (queue.isEmpty()) {
                val solvedNow = modelRef.get().isSolved()
                _uiState.update {
                    it.copy(
                        isScrambling = false,
                        isScrambled = !solvedNow,
                        scrambleMoveCount = moves.size
                    )
                }
                showToast(doneMsg)
                return
            }
            val mv = queue.removeFirst()
            val tok = cancelActiveAnim(commit = true)
            audioEngine.playTurn(isDouble = mv.turns == 2, isPrime = mv.turns == 3)
            val r = renderer
            if (r == null) {
                modelRef.get().applyMove(mv)
                next()
            } else {
                r.startLayerAnimation(mv, durationMs = 76f, token = tok) { finishedTok ->
                    viewModelScope.launch(Dispatchers.Main) {
                        if (finishedTok == animToken.get()) {
                            next()
                        }
                    }
                }
            }
        }
        next()
    }

    /**
     * 触发 100% 纯离线真求解（严禁逆序打乱冒充）：
     * 从 3D 模型导出标准色态 -> PuzzleSolver 真求解 -> 进入逐步引导模式。
     */
    fun enterSolve() {
        val st = _uiState.value
        if (st.isScrambling || st.isSolving) return
        if (st.previewingPattern != null) {
            exitPatternPreview(silent = true)
        }
        audioEngine.playClick()
        cancelActiveAnim(commit = true)

        val currentModel = modelRef.get()
        if (currentModel.isSolved()) {
            showToast("魔方已处于复原态")
            renderer?.tweenToHome()
            _uiState.update { it.copy(isScrambled = false) }
            return
        }

        val exportedState = currentModel.exportStandardState()
        _uiState.update { it.copy(isSolving = true) }

        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                if (exportedState.puzzleId == PuzzleId.CUBE_3X3 || exportedState.puzzleId == PuzzleId.VOID_3X3) {
                    PuzzleSolver.warmup3x3Tables(cacheFile)
                }
                PuzzleSolver.solve(exportedState)
            }

            if (!result.success) {
                _uiState.update { it.copy(isSolving = false, solverTablesReady = Min2PhaseEngine.isReady()) }
                showToast(result.errorMessage ?: "色态校验未通过，无法求解")
                return@launch
            }

            val solution = result.moves
            if (solution.isEmpty()) {
                _uiState.update { it.copy(isSolving = false, isScrambled = false, solverTablesReady = Min2PhaseEngine.isReady()) }
                showToast("魔方已复原")
                return@launch
            }

            planStartState = exportedState
            renderer?.guideMove = solution.first()
            val timing = _uiState.value.effectiveMotionTiming()
            if (_uiState.value.autoCam) {
                renderer?.ensureFaceVisible(solution.first().face, timing.cameraRotMs)
            }
            renderRequester?.invoke()

            _uiState.update {
                it.copy(
                    isSolving = false,
                    isGuiding = true,
                    isPlaying = false,
                    plan = solution,
                    stepIndex = 0,
                    guideTargetPatternName = null,
                    popNonce = it.popNonce + 1,
                    solverTablesReady = Min2PhaseEngine.isReady()
                )
            }
            if (result.validation.hasVoidParity) {
                showToast("已通过虚拟中心 90° 偏移消除 Void 奇偶 · 共 ${solution.size} 步")
            }
        }
    }

    fun exitGuide(silent: Boolean = false) {
        if (!silent) audioEngine.playClick()
        stopPlaying()
        cancelActiveAnim(commit = true)
        renderer?.guideMove = null
        renderRequester?.invoke()
        val solvedNow = modelRef.get().isSolved()
        _uiState.update {
            it.copy(
                isGuiding = false,
                isPlaying = false,
                guideTargetPatternName = null,
                isScrambled = !solvedNow
            )
        }
    }

    fun togglePlay() {
        val st = _uiState.value
        if (!st.isGuiding || st.stepIndex >= st.plan.size) return
        audioEngine.playClick()
        if (st.isPlaying) {
            stopPlaying()
        } else {
            _uiState.update { it.copy(isPlaying = true) }
            stepNext(autoContinue = true)
        }
    }

    fun stepNext(autoContinue: Boolean = false) {
        val st = _uiState.value
        if (!st.isGuiding) {
            stopPlaying()
            return
        }
        if (!autoContinue && st.isPlaying) {
            stopPlaying()
        }

        var currentIdx = st.stepIndex
        if (renderer?.hasActiveAnimation() == true) {
            cancelActiveAnim(commit = true)
            currentIdx = (currentIdx + 1).coerceAtMost(st.plan.size)
            _uiState.update { it.copy(stepIndex = currentIdx) }
            if (currentIdx >= st.plan.size) {
                finishSolved()
                return
            }
        }
        if (currentIdx >= st.plan.size) {
            finishSolved()
            return
        }

        val mv = st.plan[currentIdx]
        val timing = _uiState.value.effectiveMotionTiming()
        if (_uiState.value.autoCam) {
            renderer?.ensureFaceVisible(mv.face, timing.cameraRotMs)
        }
        val tok = cancelActiveAnim(commit = true)
        audioEngine.playTurn(isDouble = mv.turns == 2, isPrime = mv.turns == 3)

        val r = renderer
        if (r == null) {
            modelRef.get().applyMove(mv)
            onStepNextCompleted(currentIdx + 1, tok, autoContinue)
        } else {
            r.startLayerAnimation(mv, durationMs = timing.moveDurationMs(mv.turns), token = tok) { finishedTok ->
                viewModelScope.launch(Dispatchers.Main) {
                    onStepNextCompleted(currentIdx + 1, finishedTok, autoContinue)
                }
            }
        }
    }

    private fun onStepNextCompleted(nextIdx: Int, finishedTok: Long, autoContinue: Boolean) {
        if (finishedTok != animToken.get()) return
        val st = _uiState.value
        val clamped = nextIdx.coerceAtMost(st.plan.size)
        val nextMove = st.plan.getOrNull(clamped)
        renderer?.guideMove = nextMove
        renderRequester?.invoke()

        if (clamped >= st.plan.size) {
            finishSolved()
            return
        }
        _uiState.update { it.copy(stepIndex = clamped, popNonce = it.popNonce + 1) }

        if (autoContinue && _uiState.value.isPlaying) {
            val gap = _uiState.value.effectiveMotionTiming().autoPlayGapMs
            autoPlayJob?.cancel()
            autoPlayJob = viewModelScope.launch {
                delay(gap)
                if (_uiState.value.isPlaying && animToken.get() == finishedTok) {
                    stepNext(autoContinue = true)
                }
            }
        }
    }

    fun stepPrev() {
        stopPlaying()
        val st = _uiState.value
        if (!st.isGuiding || st.stepIndex <= 0) return
        if (renderer?.hasActiveAnimation() == true) {
            cancelActiveAnim(commit = true)
        }
        val targetIdx = (st.stepIndex - 1).coerceAtLeast(0)
        val rev = st.plan[targetIdx].inverse()
        val timing = st.effectiveMotionTiming()
        if (st.autoCam) {
            renderer?.ensureFaceVisible(rev.face, timing.cameraRotMs)
        }
        val tok = cancelActiveAnim(commit = true)
        audioEngine.playTurn(isDouble = rev.turns == 2, isPrime = rev.turns == 3)

        val dur = if (st.beginnerMode) timing.moveDurationMs(rev.turns) * 0.65f else minOf(260f, timing.moveDurationMs(rev.turns))
        val r = renderer
        if (r == null) {
            modelRef.get().applyMove(rev)
            onStepPrevCompleted(targetIdx, tok)
        } else {
            r.startLayerAnimation(rev, durationMs = dur, token = tok) { finishedTok ->
                viewModelScope.launch(Dispatchers.Main) {
                    onStepPrevCompleted(targetIdx, finishedTok)
                }
            }
        }
    }

    private fun onStepPrevCompleted(targetIdx: Int, finishedTok: Long) {
        if (finishedTok != animToken.get()) return
        val nextMove = _uiState.value.plan.getOrNull(targetIdx)
        renderer?.guideMove = nextMove
        renderRequester?.invoke()
        _uiState.update { it.copy(stepIndex = targetIdx, popNonce = it.popNonce + 1) }
    }

    fun jumpToStep(targetIndex: Int) {
        stopPlaying()
        cancelActiveAnim(commit = false)
        val st = _uiState.value
        if (!st.isGuiding) return
        val idx = targetIndex.coerceIn(0, st.plan.size)
        val startSnapshot = planStartState ?: return

        val rebuilt = PuzzleModel(st.puzzleId)
        rebuilt.loadFromStandardState(startSnapshot)
        for (i in 0 until idx) {
            rebuilt.applyMove(st.plan[i])
        }
        modelRef.set(rebuilt)
        renderer?.guideMove = st.plan.getOrNull(idx)
        renderRequester?.invoke()

        if (idx >= st.plan.size) {
            audioEngine.playSolvedDual()
            val targetPattern = st.guideTargetPatternName
            showToast(if (targetPattern != null) "花式「$targetPattern」已达成" else "SOLVED · 精准还原完成")
        }
        _uiState.update {
            it.copy(
                stepIndex = idx,
                isScrambled = !rebuilt.isSolved(),
                popNonce = it.popNonce + 1
            )
        }
    }

    private fun finishSolved() {
        stopPlaying()
        val st = _uiState.value
        val solvedNow = modelRef.get().isSolved()
        val targetPattern = st.guideTargetPatternName
        renderer?.guideMove = null
        renderRequester?.invoke()
        audioEngine.playSolvedDual()
        showToast(if (targetPattern != null) "花式「$targetPattern」已达成" else "SOLVED · 精准还原完成")
        _uiState.update {
            it.copy(
                stepIndex = st.plan.size,
                isScrambled = !solvedNow,
                isPlaying = false,
                popNonce = it.popNonce + 1
            )
        }
    }

    // ---- 设置项 ----
    fun setFinishMode(mode: FinishMode) {
        audioEngine.playClick()
        renderer?.finishMode = mode
        renderRequester?.invoke()
        _uiState.update { it.copy(finishMode = mode) }
        savePrefs(_uiState.value)
        showToast("涂装已切至「${mode.label}」")
        if (_uiState.value.galleryThumbs != null) bakeGalleryThumbsIfNeeded()
    }

    fun setRenderQuality(quality: RenderQuality) {
        audioEngine.playClick()
        _uiState.update { it.copy(renderQuality = quality) }
        savePrefs(_uiState.value)
        showToast("画质已切至 ${quality.label}")
    }

    fun setFoldLayoutMode(mode: FoldLayoutMode) {
        audioEngine.playClick()
        _uiState.update { it.copy(foldLayoutMode = mode) }
        savePrefs(_uiState.value)
    }

    fun setAudioMode(mode: AudioMode) {
        audioEngine.mode = mode
        _uiState.update { it.copy(audioMode = mode) }
        savePrefs(_uiState.value)
        if (mode != AudioMode.MUTE) audioEngine.playTurn(isDouble = false, isPrime = false)
    }

    fun setPlaySpeed(speed: PlaySpeed) {
        audioEngine.playClick()
        _uiState.update { it.copy(beginnerMode = false, playSpeed = speed) }
        val next = _uiState.value
        renderer?.cameraTweenDurationMs = next.effectiveMotionTiming().cameraRotMs
        savePrefs(next)
    }

    fun toggleBeginnerMode() {
        audioEngine.playClick()
        val enabling = !_uiState.value.beginnerMode
        _uiState.update {
            it.copy(
                beginnerMode = enabling,
                // 开启新手模式时默认选中「低速」极致从容教学速
                beginnerSpeed = if (enabling) BeginnerSpeed.LOW else it.beginnerSpeed
            )
        }
        val next = _uiState.value
        renderer?.cameraTweenDurationMs = next.effectiveMotionTiming().cameraRotMs
        savePrefs(next)
        if (enabling) {
            showToast("已开启新手模式 · 默认低速（镜头与拧动同步放慢）")
        } else {
            showToast("已关闭新手模式")
        }
    }

    fun setBeginnerSpeed(speed: BeginnerSpeed) {
        audioEngine.playClick()
        _uiState.update { it.copy(beginnerMode = true, beginnerSpeed = speed) }
        val next = _uiState.value
        renderer?.cameraTweenDurationMs = next.effectiveMotionTiming().cameraRotMs
        savePrefs(next)
        showToast("新手模式 · ${speed.label}（90° ${speed.turn90Ms.toInt()}ms / 180° ${speed.turn180Ms.toInt()}ms）")
    }

    fun toggleLayerSwipe() {
        audioEngine.playClick()
        val enabling = !_uiState.value.layerSwipeEnabled
        if (!enabling) {
            renderer?.cancelInteractiveLayer()
        }
        _uiState.update { it.copy(layerSwipeEnabled = enabling) }
        savePrefs(_uiState.value)
        showToast(if (enabling) "已开启主舞台手指搓层" else "已关闭主舞台手指搓层（仅转视角）")
    }

    fun toggleAutoCam() {
        audioEngine.playClick()
        _uiState.update { it.copy(autoCam = !it.autoCam) }
        savePrefs(_uiState.value)
    }

    override fun onCleared() {
        super.onCleared()
        audioEngine.releaseActive()
    }
}
