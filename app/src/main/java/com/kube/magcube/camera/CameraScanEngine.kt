package com.kube.magcube.camera

import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.IntOrtho
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.PuzzleModel
import com.kube.magcube.core.model.Quat
import com.kube.magcube.core.model.StandardCubeState
import com.kube.magcube.core.model.StickerColor
import com.kube.magcube.render.InputCubeGLRenderer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 扫描框四角与内部每格在图像坐标系下的仿射采样基。
 */
data class ImageCellBasis(
    val row: Int,
    val col: Int,
    val cx: Float,
    val cy: Float,
    val ux: Float,
    val uy: Float,
    val vx: Float,
    val vy: Float,
    val excludeCenterLogo: Boolean,
    val targetCell: CellKey? = null
)

/**
 * View 取景框 (PreviewView FILL_CENTER) -> CameraX RGBA_8888 原始缓冲区的精确坐标反投工具。
 */
object ViewToImageMapper {

    fun mapViewPointToImage(
        vx: Float,
        vy: Float,
        viewWidth: Float,
        viewHeight: Float,
        imageWidth: Int,
        imageHeight: Int,
        rotationDegrees: Int
    ): Pair<Float, Float> {
        if (viewWidth <= 1f || viewHeight <= 1f || imageWidth <= 0 || imageHeight <= 0) {
            return 0f to 0f
        }
        val rot = ((rotationDegrees % 360) + 360) % 360
        val rotated = (rot == 90 || rot == 270)
        val dispW = if (rotated) imageHeight.toFloat() else imageWidth.toFloat()
        val dispH = if (rotated) imageWidth.toFloat() else imageHeight.toFloat()

        val scale = max(viewWidth / dispW, viewHeight / dispH)
        val offX = (viewWidth - dispW * scale) * 0.5f
        val offY = (viewHeight - dispH * scale) * 0.5f

        val dx = (vx - offX) / scale
        val dy = (vy - offY) / scale

        return when (rot) {
            90 -> dy to (imageHeight - 1f - dx)
            180 -> (imageWidth - 1f - dx) to (imageHeight - 1f - dy)
            270 -> (imageWidth - 1f - dy) to dx
            else -> dx to dy
        }
    }

    fun mapImagePointToView(
        ix: Float,
        iy: Float,
        viewWidth: Float,
        viewHeight: Float,
        imageWidth: Int,
        imageHeight: Int,
        rotationDegrees: Int
    ): Pair<Float, Float> {
        val rot = ((rotationDegrees % 360) + 360) % 360
        val rotated = (rot == 90 || rot == 270)
        val dispW = if (rotated) imageHeight.toFloat() else imageWidth.toFloat()
        val dispH = if (rotated) imageWidth.toFloat() else imageHeight.toFloat()

        val (dx, dy) = when (rot) {
            90 -> (imageHeight - 1f - iy) to ix
            180 -> (imageWidth - 1f - ix) to (imageHeight - 1f - iy)
            270 -> iy to (imageWidth - 1f - ix)
            else -> ix to iy
        }

        val scale = max(viewWidth / dispW, viewHeight / dispH)
        val offX = (viewWidth - dispW * scale) * 0.5f
        val offY = (viewHeight - dispH * scale) * 0.5f
        return (dx * scale + offX) to (dy * scale + offY)
    }

    fun buildCellBases(
        puzzleId: PuzzleId,
        rows: Int,
        cols: Int,
        frameLeft: Float,
        frameTop: Float,
        frameWidth: Float,
        frameHeight: Float,
        viewWidth: Float,
        viewHeight: Float,
        imageWidth: Int,
        imageHeight: Int,
        rotationDegrees: Int
    ): List<ImageCellBasis?> {
        val cellW = frameWidth / cols.toFloat()
        val cellH = frameHeight / rows.toFloat()

        val (oIx, oIy) = mapViewPointToImage(
            frameLeft, frameTop,
            viewWidth, viewHeight, imageWidth, imageHeight, rotationDegrees
        )
        val (uIx, uIy) = mapViewPointToImage(
            frameLeft + cellW, frameTop,
            viewWidth, viewHeight, imageWidth, imageHeight, rotationDegrees
        )
        val (vIx, vIy) = mapViewPointToImage(
            frameLeft, frameTop + cellH,
            viewWidth, viewHeight, imageWidth, imageHeight, rotationDegrees
        )
        val ux = uIx - oIx
        val uy = uIy - oIy
        val vx = vIx - oIx
        val vy = vIy - oIy

        val result = ArrayList<ImageCellBasis?>(rows * cols)
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                if (LabColorResolver.isVoidCenter(puzzleId, r, c)) {
                    result.add(null)
                    continue
                }
                val viewCx = frameLeft + (c + 0.5f) * cellW
                val viewCy = frameTop + (r + 0.5f) * cellH
                val (cx, cy) = mapViewPointToImage(
                    viewCx, viewCy,
                    viewWidth, viewHeight, imageWidth, imageHeight, rotationDegrees
                )
                val excludeLogo = (puzzleId == PuzzleId.CUBE_3X3 && r == 1 && c == 1)
                result.add(
                    ImageCellBasis(
                        row = r,
                        col = c,
                        cx = cx,
                        cy = cy,
                        ux = ux,
                        uy = uy,
                        vx = vx,
                        vy = vy,
                        excludeCenterLogo = excludeLogo
                    )
                )
            }
        }
        return result
    }

    /**
     * 基于 TFLite 检测框构建精确采样基（正方形核心裁切 + 12% 内缩 + 统一姿态矩阵映回标准面坐标）。
     */
    fun buildCellBasesFromUprightBox(
        puzzleId: PuzzleId,
        face: Face,
        uprightBox: NormRect,
        spec: LetterboxSpec,
        insetFraction: Float = 0.12f
    ): List<ImageCellBasis?> {
        val (camRows, camCols) = ScanRouteGuide.cameraFaceDims(puzzleId, face)
        val cropped = uprightBox.cropToAspect(camCols.toFloat() / camRows.toFloat())
        val inner = cropped.insetByFraction(insetFraction)
        val cellW = inner.width / camCols.toFloat()
        val cellH = inner.height / camRows.toFloat()

        val (oIx, oIy) = spec.uprightToRaw(inner.left, inner.top)
        val (uIx, uIy) = spec.uprightToRaw(inner.left + cellW, inner.top)
        val (vIx, vIy) = spec.uprightToRaw(inner.left, inner.top + cellH)
        val ux = uIx - oIx
        val uy = uIy - oIy
        val vx = vIx - oIx
        val vy = vIy - oIy

        val result = ArrayList<ImageCellBasis?>(camRows * camCols)
        for (camR in 0 until camRows) {
            for (camC in 0 until camCols) {
                val targetCell = ScanRouteGuide.mapCameraCellToStandardCell(puzzleId, face, camR, camC)
                if (LabColorResolver.isVoidCenter(puzzleId, targetCell.row, targetCell.col)) {
                    result.add(null)
                    continue
                }
                val uCx = inner.left + (camC + 0.5f) * cellW
                val uCy = inner.top + (camR + 0.5f) * cellH
                val (cx, cy) = spec.uprightToRaw(uCx, uCy)
                val excludeLogo = (puzzleId == PuzzleId.CUBE_3X3 && targetCell.row == 1 && targetCell.col == 1) ||
                    (puzzleId == PuzzleId.CUBOID_3X3X2 && (face == Face.U || face == Face.D) && targetCell.row == 1 && targetCell.col == 1)
                result.add(
                    ImageCellBasis(
                        row = targetCell.row,
                        col = targetCell.col,
                        cx = cx,
                        cy = cy,
                        ux = ux,
                        uy = uy,
                        vx = vx,
                        vy = vy,
                        excludeCenterLogo = excludeLogo,
                        targetCell = targetCell
                    )
                )
            }
        }
        return result
    }
}

/**
 * 翻面手部实际推动方向（全部为顺手 90° 单次翻转，零晦涩黑话）。
 */
enum class FlipArrowDirection {
    FLIP_UP_90,      // ↑ 往上翻 90°（第 1→2 步 U→F；第 5→6 步 L→D）
    TURN_LEFT_90     // ← 往左转 90°（第 2→3 步 F→R；第 3→4 步 R→B；第 4→5 步 B→L）
}

/**
 * 翻面过渡动画指令（支持与全局新手模式/镜头速度 100% 同步）。
 */
data class FlipTransitionPlan(
    val fromFace: Face,
    val toFace: Face,
    val direction: FlipArrowDirection,
    val headline: String,
    val startQuat: Quat,
    val midQuat: Quat? = null,
    val endQuat: Quat,
    val prePauseMs: Float = 150f,
    val totalMoveMs: Float = 900f
)

/**
 * 取景框外沿相邻已扫面物理对齐锚点。
 */
data class EdgeAnchorColors(
    val top: List<StickerColor?> = emptyList(),
    val bottom: List<StickerColor?> = emptyList(),
    val left: List<StickerColor?> = emptyList(),
    val right: List<StickerColor?> = emptyList()
)

/**
 * 「从顶部开始 → 下移腰带绕圈 4 面 → 最底面」全 90° 顺手物理闭环：
 * 1. U（第 1 面：顶面朝向镜头，POSE_U = RotX(+90°)）
 * 2. F（第 1→2 步：手中魔方往上翻 90°，刚扫好的顶面翻到正上方，正面 F 转至眼前，POSE_F = I）
 * 3. R（第 2→3 步：水平向左转 90°，POSE_R = RotY(-90°)）
 * 4. B（第 3→4 步：继续水平向左转 90°，POSE_B = RotY(180°)）
 * 5. L（第 4→5 步：继续水平向左转 90°，POSE_L = RotY(+90°)）
 * 6. D（第 5→6 步：手中魔方往上翻 90°，把底面 D 翻到眼前，POSE_D = RotX(-90°) * POSE_L；
 *       此时屏幕上方邻接 L、右侧邻接 F、下方邻接 R、左侧邻接 B，由统一姿态矩阵 100% 精确映射！）
 */
object ScanRouteGuide {

    // 严格锁定「顶面起步 → 腰带 4 面 → 底面收尾」顺序
    val ROUTE_ORDER: List<Face> = listOf(Face.U, Face.F, Face.R, Face.B, Face.L, Face.D)

    val FIRST_FACE: Face = Face.U

    // 统一自然微斜立体视角：俯角 16° + 水平偏角 14°，让相邻已扫面彩色边缘清晰可见
    val STEREO_TILT_Q: Quat = (
        Quat.fromAxisAngle(1f, 0f, 0f, (16.0 * PI / 180.0).toFloat()) *
            Quat.fromAxisAngle(0f, 1f, 0f, (-14.0 * PI / 180.0).toFloat())
        ).normalized()

    // 绕 +Y 轴转 -90°（把右面转到眼前 +Z，即整颗魔方水平向左转 90°）
    private val ROT_Y_LEFT_90: IntArray = IntOrtho.faceRotationMat(Face.U, 1)

    // 绕 +X 轴转 +90°（顶面 +Y 朝向眼前 +Z）
    private val ROT_X_DOWN_90: IntArray = IntOrtho.faceRotationMat(Face.R, 3)

    // 绕 +X 轴转 -90°（手中魔方往上翻 90°：底面 -Y 转到眼前 +Z，正面 +Z 翻到正上方 +Y）
    private val ROT_X_UP_90: IntArray = IntOrtho.faceRotationMat(Face.R, 1)

    // 6 步精确 3×3 整数正交姿态矩阵 M_step（局部坐标 -> 相机世界坐标：+X右, +Y上, +Z面向镜头）
    private val POSE_U: IntArray = ROT_X_DOWN_90
    private val POSE_F: IntArray = IntOrtho.mulMat(ROT_X_UP_90, POSE_U) // == Identity
    private val POSE_R: IntArray = IntOrtho.mulMat(ROT_Y_LEFT_90, POSE_F)
    private val POSE_B: IntArray = IntOrtho.mulMat(ROT_Y_LEFT_90, POSE_R)
    private val POSE_L: IntArray = IntOrtho.mulMat(ROT_Y_LEFT_90, POSE_B)
    private val POSE_D: IntArray = IntOrtho.mulMat(ROT_X_UP_90, POSE_L)

    fun poseMatrixForFace(face: Face): IntArray = when (face) {
        Face.U -> POSE_U
        Face.F -> POSE_F
        Face.R -> POSE_R
        Face.B -> POSE_B
        Face.L -> POSE_L
        Face.D -> POSE_D
    }

    /**
     * 获取当前握持姿态下，相机视野内看到的 (camRows, camCols) 真实行列数（自动适配长方体第 6 面 90° 朝向）。
     */
    fun cameraFaceDims(puzzleId: PuzzleId, face: Face): Pair<Int, Int> {
        val m = poseMatrixForFace(face)
        val localRight = IntOrtho.mulTransposeVec(m, 1, 0, 0)
        val localDown = IntOrtho.mulTransposeVec(m, 0, -1, 0)
        val camCols = axisExtent(puzzleId, localRight)
        val camRows = axisExtent(puzzleId, localDown)
        return camRows to camCols
    }

    private fun axisExtent(puzzleId: PuzzleId, vec: IntArray): Int = when {
        abs(vec[0]) == 1 -> puzzleId.nx
        abs(vec[1]) == 1 -> puzzleId.ny
        else -> puzzleId.nz
    }

    /**
     * 将相机画面单格 (camRow, camCol) 经统一姿态矩阵精确映回标准 URFDLB 面坐标 CellKey(face, stdRow, stdCol)。
     */
    fun mapCameraCellToStandardCell(
        puzzleId: PuzzleId,
        face: Face,
        camRow: Int,
        camCol: Int
    ): CellKey {
        val m = poseMatrixForFace(face)
        val localFront = IntOrtho.mulTransposeVec(m, 0, 0, 1)
        val localRight = IntOrtho.mulTransposeVec(m, 1, 0, 0)
        val localDown = IntOrtho.mulTransposeVec(m, 0, -1, 0)

        val maxGx = puzzleId.nx - 1
        val maxGy = puzzleId.ny - 1
        val maxGz = puzzleId.nz - 1
        val (camRows, camCols) = cameraFaceDims(puzzleId, face)

        val stepC = 2 * camCol - (camCols - 1)
        val stepR = 2 * camRow - (camRows - 1)

        val gx = localFront[0] * maxGx + localRight[0] * stepC + localDown[0] * stepR
        val gy = localFront[1] * maxGy + localRight[1] * stepC + localDown[1] * stepR
        val gz = localFront[2] * maxGz + localRight[2] * stepC + localDown[2] * stepR

        val localFaceIdx = when {
            localFront[0] == 1 -> 0
            localFront[0] == -1 -> 1
            localFront[1] == 1 -> 2
            localFront[1] == -1 -> 3
            localFront[2] == 1 -> 4
            else -> 5
        }
        return InputCubeGLRenderer.gridToFaceCell(localFaceIdx, gx, gy, gz, maxGx, maxGy, maxGz)
            ?: CellKey(face, camRow, camCol)
    }

    fun <T> mapCameraGridToStandardFaceList(
        puzzleId: PuzzleId,
        face: Face,
        cameraGrid: List<T?>
    ): List<T?> {
        val (camRows, camCols) = cameraFaceDims(puzzleId, face)
        val (stdRows, stdCols) = puzzleId.faceDims(face)
        val out = MutableList<T?>(stdRows * stdCols) { null }
        for (cr in 0 until camRows) {
            for (cc in 0 until camCols) {
                val srcIdx = cr * camCols + cc
                if (srcIdx >= cameraGrid.size) continue
                val stdCell = mapCameraCellToStandardCell(puzzleId, face, cr, cc)
                val dstIdx = stdCell.row * stdCols + stdCell.col
                if (dstIdx in out.indices) {
                    out[dstIdx] = cameraGrid[srcIdx]
                }
            }
        }
        return out
    }

    /**
     * 第 6 面扫完跳回主舞台前的刚体坐标系重映射（Cube Rotation Remap）：
     * - 全对称魔方（3×3、2×2、Void）：将第 6 步正对镜头的底面 D（按当前屏幕正立朝向）重定义为新的主舞台正面 F，
     *   屏幕正上方邻接的原 L 面重定义为新的顶面 U，其余 4 面按右手系严格同步重映射。
     * - 非对称长方体（2×2×3、3×2×1、3×3×2）：不可破坏物理长轴，原样返回。
     */
    fun remapStateLastFaceAsFront(state: StandardCubeState): StandardCubeState {
        if (state.puzzleId.isCuboid) return state
        val rot = POSE_D
        val model = PuzzleModel(state.puzzleId)
        if (!model.loadFromStandardState(state)) return state
        for (pc in model.pieces) {
            val np = IntOrtho.mulVec(rot, pc.gx, pc.gy, pc.gz)
            pc.gx = np[0]
            pc.gy = np[1]
            pc.gz = np[2]
            pc.rotMat = IntOrtho.mulMat(rot, pc.rotMat)
            pc.syncRenderTransform(model.unit)
        }
        return model.exportStandardState()
    }

    fun nextUnscannedFace(scanned: Set<Face>, current: Face): Face? {
        val startIdx = ROUTE_ORDER.indexOf(current).coerceAtLeast(0)
        for (step in 1..ROUTE_ORDER.size) {
            val cand = ROUTE_ORDER[(startIdx + step) % ROUTE_ORDER.size]
            if (cand !in scanned) return cand
        }
        return null
    }

    fun faceViewQuat(face: Face): Quat =
        (STEREO_TILT_Q * Quat.fromIntRotMat3(poseMatrixForFace(face))).normalized()

    /**
     * 生成从 fromFace 翻到 toFace 的 90° 慢速翻面计划（动画时长与当前全局速度配置 100% 同步）。
     */
    fun buildFlipTransition(
        fromFace: Face,
        toFace: Face,
        moveDurationMs: Float = 900f
    ): FlipTransitionPlan {
        val startQ = faceViewQuat(fromFace)
        val endQ = faceViewQuat(toFace)
        val dur = moveDurationMs.coerceAtLeast(360f)
        return when {
            fromFace == Face.U && toFace == Face.F -> FlipTransitionPlan(
                fromFace = fromFace,
                toFace = toFace,
                direction = FlipArrowDirection.FLIP_UP_90,
                headline = "往上翻 90°（转到腰带正面）",
                startQuat = startQ,
                endQuat = endQ,
                prePauseMs = 150f,
                totalMoveMs = dur
            )
            fromFace == Face.L && toFace == Face.D -> FlipTransitionPlan(
                fromFace = fromFace,
                toFace = toFace,
                direction = FlipArrowDirection.FLIP_UP_90,
                headline = "往上翻 90°（看最底面）",
                startQuat = startQ,
                endQuat = endQ,
                prePauseMs = 150f,
                totalMoveMs = dur
            )
            else -> FlipTransitionPlan(
                fromFace = fromFace,
                toFace = toFace,
                direction = FlipArrowDirection.TURN_LEFT_90,
                headline = "往左转 90°（绕腰带下一面）",
                startQuat = startQ,
                endQuat = endQ,
                prePauseMs = 150f,
                totalMoveMs = dur
            )
        }
    }

    fun flipDirectionForTargetFace(targetFace: Face): FlipArrowDirection? = when (targetFace) {
        Face.U -> null
        Face.F, Face.D -> FlipArrowDirection.FLIP_UP_90
        Face.R, Face.B, Face.L -> FlipArrowDirection.TURN_LEFT_90
    }

    fun directionHeadlineForTargetFace(targetFace: Face): String? = when (targetFace) {
        Face.U -> null
        Face.F -> "往上翻 90°（转到腰带正面）"
        Face.R, Face.B, Face.L -> "往左转 90°（绕腰带下一面）"
        Face.D -> "往上翻 90°（看最底面）"
    }

    fun stepPrompt(face: Face, scannedCount: Int): String = when (face) {
        Face.U -> "第 1/6 面 · 先对准顶面（红橙微偏无需死磕，扫完自动纠偏）"
        Face.F -> "第 2/6 面 · 往上翻 90° 对准腰带正面（红橙微偏扫完自动纠偏）"
        Face.R -> "第 3/6 面 · 往左转 90° 扫描腰带右侧面（红橙微偏扫完自动纠偏）"
        Face.B -> "第 4/6 面 · 继续往左转 90° 扫描腰带背面（红橙微偏扫完自动纠偏）"
        Face.L -> "第 5/6 面 · 继续往左转 90° 扫描腰带最后侧面（红橙微偏扫完自动纠偏）"
        Face.D -> "第 6/6 面 · 往上翻 90° 扫描最底面，扫完即刻原位开解"
    }

    fun shortFaceTag(face: Face): String = when (face) {
        Face.U -> "第1面 顶"
        Face.F -> "第2面 正"
        Face.R -> "第3面 右"
        Face.B -> "第4面 背"
        Face.L -> "第5面 左"
        Face.D -> "第6面 底"
    }

    fun computeEdgeAnchors(
        puzzleId: PuzzleId,
        currentFace: Face,
        faces: Map<Face, List<StickerColor?>>,
        scannedFaces: Set<Face>
    ): EdgeAnchorColors {
        fun cell(f: Face, r: Int, c: Int): StickerColor? {
            if (f !in scannedFaces) return null
            val (_, cols) = puzzleId.faceDims(f)
            return faces[f]?.getOrNull(r * cols + c)
        }

        val (rU, cU) = puzzleId.faceDims(Face.U)
        val (rR, cR) = puzzleId.faceDims(Face.R)
        val (rF, cF) = puzzleId.faceDims(Face.F)
        val (rD, cD) = puzzleId.faceDims(Face.D)
        val (rL, cL) = puzzleId.faceDims(Face.L)
        val (rB, cB) = puzzleId.faceDims(Face.B)

        fun onlyIfScanned(f: Face, build: () -> List<StickerColor?>): List<StickerColor?> =
            if (f in scannedFaces) build() else emptyList()

        return when (currentFace) {
            Face.F -> EdgeAnchorColors(
                top = onlyIfScanned(Face.U) { (0 until cU).map { c -> cell(Face.U, rU - 1, c) } },
                bottom = onlyIfScanned(Face.D) { (0 until cD).map { c -> cell(Face.D, 0, c) } },
                left = onlyIfScanned(Face.L) { (0 until rL).map { r -> cell(Face.L, r, cL - 1) } },
                right = onlyIfScanned(Face.R) { (0 until rR).map { r -> cell(Face.R, r, 0) } }
            )
            Face.R -> EdgeAnchorColors(
                top = onlyIfScanned(Face.U) { (rU - 1 downTo 0).map { r -> cell(Face.U, r, cU - 1) } },
                bottom = onlyIfScanned(Face.D) { (0 until rD).map { r -> cell(Face.D, r, cD - 1) } },
                left = onlyIfScanned(Face.F) { (0 until rF).map { r -> cell(Face.F, r, cF - 1) } },
                right = onlyIfScanned(Face.B) { (0 until rB).map { r -> cell(Face.B, r, 0) } }
            )
            Face.B -> EdgeAnchorColors(
                top = onlyIfScanned(Face.U) { (cU - 1 downTo 0).map { c -> cell(Face.U, 0, c) } },
                bottom = onlyIfScanned(Face.D) { (cD - 1 downTo 0).map { c -> cell(Face.D, rD - 1, c) } },
                left = onlyIfScanned(Face.R) { (0 until rR).map { r -> cell(Face.R, r, cR - 1) } },
                right = onlyIfScanned(Face.L) { (0 until rL).map { r -> cell(Face.L, r, 0) } }
            )
            Face.L -> EdgeAnchorColors(
                top = onlyIfScanned(Face.U) { (0 until rU).map { r -> cell(Face.U, r, 0) } },
                bottom = onlyIfScanned(Face.D) { (rD - 1 downTo 0).map { r -> cell(Face.D, r, 0) } },
                left = onlyIfScanned(Face.B) { (0 until rB).map { r -> cell(Face.B, r, cB - 1) } },
                right = onlyIfScanned(Face.F) { (0 until rF).map { r -> cell(Face.F, r, 0) } }
            )
            Face.U -> EdgeAnchorColors(
                top = onlyIfScanned(Face.B) { (cB - 1 downTo 0).map { c -> cell(Face.B, 0, c) } },
                bottom = onlyIfScanned(Face.F) { (0 until cF).map { c -> cell(Face.F, 0, c) } },
                left = onlyIfScanned(Face.L) { (0 until cL).map { c -> cell(Face.L, 0, c) } },
                right = onlyIfScanned(Face.R) { (cR - 1 downTo 0).map { c -> cell(Face.R, 0, c) } }
            )
            Face.D -> EdgeAnchorColors(
                top = onlyIfScanned(Face.F) { (0 until cF).map { c -> cell(Face.F, rF - 1, c) } },
                bottom = onlyIfScanned(Face.B) { (cB - 1 downTo 0).map { c -> cell(Face.B, rB - 1, c) } },
                left = onlyIfScanned(Face.L) { (cL - 1 downTo 0).map { c -> cell(Face.L, rL - 1, c) } },
                right = onlyIfScanned(Face.R) { (0 until cR).map { c -> cell(Face.R, rR - 1, c) } }
            )
        }
    }
}

enum class SteadyLockPhase {
    TRACKING_STEADY,
    WAITING_FOR_FLIP,
    JUST_LOCKED
}

data class SteadyFrameOutput(
    val phase: SteadyLockPhase,
    val steadyFrames: Int,
    val requiredFrames: Int,
    val triggeredLock: Boolean,
    val hasOverexposedCell: Boolean
)

class SteadyFrameTracker(
    val requiredSteadyFrames: Int = 4,
    private val maxSingleCellSteadyDe: Double = 7.8,
    private val maxMeanSteadyDe: Double = 4.6,
    private val flipMeanChangeDe: Double = 13.0,
    private val flipCellChangeDe: Double = 17.0
) {
    private var waitingForFlip = false
    private var lockedSnapshot: List<LabColor?>? = null
    private var flipChangedStreak = 0

    private var anchorLabs: List<LabColor?>? = null
    private var steadyCount = 0

    fun reset(unlockFlipLock: Boolean = true) {
        if (unlockFlipLock) {
            waitingForFlip = false
            lockedSnapshot = null
            flipChangedStreak = 0
        }
        anchorLabs = null
        steadyCount = 0
    }

    fun engageFlipLock(captured: List<CellSampleResult?>) {
        waitingForFlip = true
        lockedSnapshot = captured.map { it?.lab }
        flipChangedStreak = 0
        anchorLabs = null
        steadyCount = 0
    }

    fun onFrame(samples: List<CellSampleResult?>): SteadyFrameOutput {
        val hasOverexposed = samples.any { it?.isOverexposed == true }
        val currentLabs = samples.map { it?.lab }
        val validCount = currentLabs.count { it != null }
        if (validCount == 0) {
            return SteadyFrameOutput(SteadyLockPhase.TRACKING_STEADY, 0, requiredSteadyFrames, false, false)
        }

        if (waitingForFlip) {
            val prevLock = lockedSnapshot
            if (prevLock != null && prevLock.size == currentLabs.size) {
                val (meanDe, _, changedRatio) = compareLabGrids(prevLock, currentLabs, flipCellChangeDe)
                if (meanDe >= flipMeanChangeDe || changedRatio >= 0.34) {
                    flipChangedStreak++
                    if (flipChangedStreak >= 2) {
                        waitingForFlip = false
                        lockedSnapshot = null
                        flipChangedStreak = 0
                        anchorLabs = currentLabs
                        steadyCount = if (hasOverexposed) 0 else 1
                        return SteadyFrameOutput(
                            phase = SteadyLockPhase.TRACKING_STEADY,
                            steadyFrames = steadyCount,
                            requiredFrames = requiredSteadyFrames,
                            triggeredLock = false,
                            hasOverexposedCell = hasOverexposed
                        )
                    }
                } else {
                    flipChangedStreak = 0
                }
            } else {
                waitingForFlip = false
            }
            if (waitingForFlip) {
                return SteadyFrameOutput(
                    phase = SteadyLockPhase.WAITING_FOR_FLIP,
                    steadyFrames = 0,
                    requiredFrames = requiredSteadyFrames,
                    triggeredLock = false,
                    hasOverexposedCell = hasOverexposed
                )
            }
        }

        if (hasOverexposed) {
            anchorLabs = currentLabs
            steadyCount = 0
            return SteadyFrameOutput(
                phase = SteadyLockPhase.TRACKING_STEADY,
                steadyFrames = 0,
                requiredFrames = requiredSteadyFrames,
                triggeredLock = false,
                hasOverexposedCell = true
            )
        }

        val anchor = anchorLabs
        if (anchor == null || anchor.size != currentLabs.size) {
            anchorLabs = currentLabs
            steadyCount = 1
        } else {
            val (meanDe, maxDe, _) = compareLabGrids(anchor, currentLabs, maxSingleCellSteadyDe)
            if (maxDe <= maxSingleCellSteadyDe && meanDe <= maxMeanSteadyDe) {
                steadyCount++
            } else {
                anchorLabs = currentLabs
                steadyCount = 1
            }
        }

        if (steadyCount >= requiredSteadyFrames) {
            engageFlipLock(samples)
            return SteadyFrameOutput(
                phase = SteadyLockPhase.JUST_LOCKED,
                steadyFrames = requiredSteadyFrames,
                requiredFrames = requiredSteadyFrames,
                triggeredLock = true,
                hasOverexposedCell = false
            )
        }

        return SteadyFrameOutput(
            phase = SteadyLockPhase.TRACKING_STEADY,
            steadyFrames = min(steadyCount, requiredSteadyFrames),
            requiredFrames = requiredSteadyFrames,
            triggeredLock = false,
            hasOverexposedCell = false
        )
    }

    private fun compareLabGrids(
        a: List<LabColor?>,
        b: List<LabColor?>,
        changeThreshold: Double
    ): Triple<Double, Double, Double> {
        var sum = 0.0
        var maxDe = 0.0
        var changed = 0
        var n = 0
        for (i in a.indices) {
            val la = a[i] ?: continue
            val lb = b[i] ?: continue
            val de = ColorScience.deltaE76(la, lb)
            sum += de
            if (de > maxDe) maxDe = de
            if (de >= changeThreshold) changed++
            n++
        }
        if (n == 0) return Triple(0.0, 0.0, 0.0)
        return Triple(sum / n, maxDe, changed.toDouble() / n)
    }
}
