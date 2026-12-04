package com.kube.magcube.render

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import com.kube.magcube.camera.CellKey
import com.kube.magcube.camera.FlipTransitionPlan
import com.kube.magcube.camera.LabColorResolver
import com.kube.magcube.core.model.CubiePiece
import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.Mat4
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.PuzzleModel
import com.kube.magcube.core.model.Quat
import com.kube.magcube.core.model.StickerColor
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.tan

/**
 * 供上层透明 Compose Canvas 绘制 3D 边框描边（青/亮橙）、选格高亮、可疑脉冲与精确点击拾取的投影快照。
 */
data class InputCubeProjectionSnapshot(
    val puzzleId: PuzzleId,
    val mvpWorld: FloatArray,
    val rotMat: FloatArray,
    val viewportW: Float,
    val viewportH: Float,
    val unit: Float
)

/**
 * 录入工作台专用同源 OpenGL ES 3.0 Florian Cut 高定 3D 渲染器：
 * - 100% 复用 Round 1 的 FlorianGLPipeline / FlorianShaders / CubeGeometry / PuzzleModel
 * - 亮瓷白 #F9F9F6 纯净画布、零地面阴影、Void 物理镂空无球轴、长方体真实比例
 * - 支持当前待扫面深石墨灰未填态、实时扫描预览涂色、380ms EaseOutCubic 阻尼四元数 90° 翻面动画
 * - 静止自动休眠（RENDERMODE_WHEN_DIRTY 零 GPU 占用）
 */
class InputCubeGLRenderer(
    initialPuzzleId: PuzzleId,
    initialQuat: Quat,
    private val requestRenderCallback: () -> Unit,
    private val onProjectionSnapshot: (InputCubeProjectionSnapshot) -> Unit
) : GLSurfaceView.Renderer {

    private val stateLock = Any()
    private var pipeline: FlorianGLPipeline? = null

    private var templateModel: PuzzleModel = PuzzleModel(initialPuzzleId)
    private var currentFaces: Map<Face, List<StickerColor?>> = emptyMap()
    private var activeScanFace: Face? = null
    private var liveFaceColors: List<StickerColor?>? = null
    private var customHexColors: Map<StickerColor, String> = StickerColor.entries.associateWith { it.defaultHex }
    private var finishMode: FinishMode = FinishMode.MATTE

    private data class QuatAnimSegment(
        val from: Quat,
        val to: Quat,
        val durationMs: Float,
        val isPause: Boolean = false
    )

    private var quat: Quat = initialQuat.normalized()
    private var velX: Float = 0f
    private var velY: Float = 0f
    private var dragging: Boolean = false

    private val animQueue = ArrayDeque<QuatAnimSegment>()
    private var activeSegment: QuatAnimSegment? = null
    private var segmentElapsedMs: Float = 0f

    private var surfaceW: Int = 1
    private var surfaceH: Int = 1
    private var lastFrameNs: Long = 0L

    // 亮瓷白 #F9F9F6
    private val clearR = 0xF9 / 255f
    private val clearG = 0xF9 / 255f
    private val clearB = 0xF6 / 255f

    // 待机态当前待扫面深石墨灰未填态
    private val activeUnfilledRgb = floatArrayOf(0.22f, 0.24f, 0.28f)

    // 其他未扫面浅石膏灰未填态
    private val idleUnfilledRgb = floatArrayOf(0.84f, 0.84f, 0.80f)

    fun updateSceneState(
        puzzleId: PuzzleId,
        faces: Map<Face, List<StickerColor?>>,
        customColors: Map<StickerColor, String>,
        finish: FinishMode,
        scanFace: Face?,
        liveColors: List<StickerColor?>?
    ) {
        synchronized(stateLock) {
            if (templateModel.puzzleId != puzzleId) {
                templateModel = PuzzleModel(puzzleId)
            }
            currentFaces = faces
            customHexColors = customColors
            finishMode = finish
            activeScanFace = scanFace
            liveFaceColors = liveColors
        }
        requestRenderCallback()
    }

    /**
     * 平滑四元数回正/切换动画（FastOutSlowIn 缓动）。
     */
    fun animateToQuat(target: Quat, durationMs: Float = 420f) {
        synchronized(stateLock) {
            velX = 0f
            velY = 0f
            animQueue.clear()
            activeSegment = QuatAnimSegment(quat, target.normalized(), durationMs.coerceAtLeast(60f), isPause = false)
            segmentElapsedMs = 0f
            lastFrameNs = System.nanoTime()
        }
        requestRenderCallback()
    }

    /**
     * 播放清晰教学级慢速翻面动画：
     * - 先停顿 150ms 让视线回到 3D 魔方（刚锁好的彩色面完整保留在正面）
     * - 90° 翻面：900ms FastOutSlowIn 慢速平滑旋转，彩色面全程真实跟着转走
     * - 180° 翻面（U→D）：1300ms 拆成清晰两拍（580ms + 140ms 微顿 + 580ms）
     */
    fun playFlipTransition(plan: FlipTransitionPlan) {
        synchronized(stateLock) {
            velX = 0f
            velY = 0f
            animQueue.clear()
            activeSegment = null
            segmentElapsedMs = 0f
            quat = plan.startQuat.normalized()

            if (plan.prePauseMs > 0f) {
                animQueue.addLast(QuatAnimSegment(quat, quat, plan.prePauseMs, isPause = true))
            }
            val mid = plan.midQuat
            if (mid != null) {
                // 两拍 90° + 微顿 + 90° = 1300ms
                val beatMs = ((plan.totalMoveMs - 140f) * 0.5f).coerceAtLeast(360f)
                animQueue.addLast(QuatAnimSegment(plan.startQuat, mid, beatMs, isPause = false))
                animQueue.addLast(QuatAnimSegment(mid, mid, 140f, isPause = true))
                animQueue.addLast(QuatAnimSegment(mid, plan.endQuat, beatMs, isPause = false))
            } else {
                animQueue.addLast(QuatAnimSegment(plan.startQuat, plan.endQuat, plan.totalMoveMs, isPause = false))
            }
            activeSegment = animQueue.removeFirstOrNull()
            lastFrameNs = System.nanoTime()
        }
        requestRenderCallback()
    }

    fun snapToQuat(target: Quat) {
        synchronized(stateLock) {
            velX = 0f
            velY = 0f
            animQueue.clear()
            activeSegment = null
            segmentElapsedMs = 0f
            quat = target.normalized()
        }
        requestRenderCallback()
    }

    fun onDragStart() {
        synchronized(stateLock) {
            dragging = true
            animQueue.clear()
            activeSegment = null
            velX = 0f
            velY = 0f
            lastFrameNs = System.nanoTime()
        }
        requestRenderCallback()
    }

    fun onDragDelta(dxDp: Float, dyDp: Float) {
        synchronized(stateLock) {
            val rx = dxDp * 0.0088f
            val ry = dyDp * 0.0088f
            val dq = Quat.fromAxisAngle(1f, 0f, 0f, ry) * Quat.fromAxisAngle(0f, 1f, 0f, rx)
            quat = (dq * quat).normalized()
            velX = rx * 0.68f
            velY = ry * 0.68f
            lastFrameNs = System.nanoTime()
        }
        requestRenderCallback()
    }

    fun onDragEnd() {
        synchronized(stateLock) {
            dragging = false
            lastFrameNs = System.nanoTime()
        }
        requestRenderCallback()
    }

    fun releaseResources() {
        pipeline?.release()
        pipeline = null
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        pipeline = FlorianGLPipeline()
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glClearColor(clearR, clearG, clearB, 1f)
        lastFrameNs = System.nanoTime()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceW = max(1, width)
        surfaceH = max(1, height)
        GLES30.glViewport(0, 0, surfaceW, surfaceH)
        requestRenderCallback()
    }

    override fun onDrawFrame(gl: GL10?) {
        val pipe = pipeline ?: return
        val nowNs = System.nanoTime()
        val rawDt = if (lastFrameNs == 0L) 0.016f else ((nowNs - lastFrameNs) / 1_000_000_000f)
        val dt = rawDt.coerceIn(0.001f, 0.05f)
        lastFrameNs = nowNs

        var needNextFrame = false
        val curQuat: Quat
        val model: PuzzleModel
        val facesSnap: Map<Face, List<StickerColor?>>
        val hexSnap: Map<StickerColor, String>
        val finishSnap: FinishMode
        val scanFaceSnap: Face?
        val liveColorsSnap: List<StickerColor?>?

        synchronized(stateLock) {
            val seg = activeSegment
            if (seg != null) {
                needNextFrame = true
                segmentElapsedMs += dt * 1000f
                val t = min(1f, segmentElapsedMs / seg.durationMs.coerceAtLeast(1f))
                if (!seg.isPause) {
                    val ease = fastOutSlowIn(t)
                    quat = Quat.slerp(seg.from, seg.to, ease)
                }
                if (t >= 1f) {
                    quat = seg.to
                    activeSegment = animQueue.removeFirstOrNull()
                    segmentElapsedMs = 0f
                }
            } else if (!dragging && (abs(velX) > 1e-4f || abs(velY) > 1e-4f)) {
                needNextFrame = true
                val dq = Quat.fromAxisAngle(1f, 0f, 0f, velY) * Quat.fromAxisAngle(0f, 1f, 0f, velX)
                quat = (dq * quat).normalized()
                val damp = 0.87f.pow(dt * 60f)
                velX *= damp
                velY *= damp
                if (abs(velX) <= 1e-4f && abs(velY) <= 1e-4f) {
                    velX = 0f; velY = 0f
                }
            }

            curQuat = quat
            model = templateModel
            facesSnap = currentFaces
            hexSnap = customHexColors
            finishSnap = finishMode
            scanFaceSnap = activeScanFace
            liveColorsSnap = liveFaceColors
        }

        GLES30.glClearColor(clearR, clearG, clearB, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glUseProgram(pipe.program)

        val vw = max(120f, surfaceW.toFloat())
        val vh = max(120f, surfaceH.toFloat())
        val asp = vw / vh
        val fov = (32.0 * PI / 180.0).toFloat()

        // 饱满展示机位：让 3D 魔方在 50:50 半屏中占据饱满大气的视觉比例，零裁边
        val baseDist = 8.15f
        val camDist = if (asp < 1f) baseDist / asp else baseDist
        val fyScale = 1f / tan(fov * 0.5f)
        val projM = Mat4.offAxisPerspective(fyScale, vw, vh, 0.5f, 50f, 0f, 0f)
        val vp = Mat4.mul(projM, Mat4.translation(0f, 0f, -camDist))
        val rotCam = curQuat.toMat4()

        GLES30.glUniform3f(pipe.uCamPos, 0f, 0f, camDist)
        GLES30.glUniform1f(pipe.uFinish, if (finishSnap == FinishMode.UV) 1f else 0f)
        GLES30.glUniform1f(pipe.uAlpha, 1f)

        val rgbLut = Array(6) { idx ->
            val sc = StickerColor.entries[idx]
            sc.toRgb01(hexSnap[sc])
        }

        val pid = model.puzzleId
        val maxGx = pid.nx - 1
        val maxGy = pid.ny - 1
        val maxGz = pid.nz - 1

        // 1. 仅 3×3 / 2×2 渲染磁力球轴（Void 严格无球轴纯镂空，长方体零穿模）
        if (pid.hasCoreSphere) {
            pipe.bindMesh(pipe.coreVbo)
            val coreScale = 1.30f
            val coreM = Mat4.mul(rotCam, Mat4.scale(coreScale))
            GLES30.glUniformMatrix4fv(pipe.uModel, 1, false, coreM, 0)
            GLES30.glUniformMatrix4fv(pipe.uMvp, 1, false, Mat4.mul(vp, coreM), 0)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, pipe.coreVertexCount)
        }

        // 2. 渲染全部 Florian Cut 离散块体，每个外露贴纸动态读取当前草稿色 / 实时预览色 / 深石墨未填态
        pipe.bindMesh(pipe.boxVbo)
        for (pc in model.pieces) {
            val localM = Mat4.mul(
                Mat4.translation(pc.pos[0], pc.pos[1], pc.pos[2]),
                Mat4.scale(pc.scale)
            )
            val modelM = Mat4.mul(rotCam, localM)
            GLES30.glUniformMatrix4fv(pipe.uModel, 1, false, modelM, 0)
            GLES30.glUniformMatrix4fv(pipe.uMvp, 1, false, Mat4.mul(vp, modelM), 0)

            for (localFaceIdx in 0 until 6) {
                val rgb = resolvePieceFaceRgb(
                    pc = pc,
                    localFaceIdx = localFaceIdx,
                    puzzleId = pid,
                    maxGx = maxGx,
                    maxGy = maxGy,
                    maxGz = maxGz,
                    faces = facesSnap,
                    scanFace = scanFaceSnap,
                    liveColors = liveColorsSnap,
                    rgbLut = rgbLut
                )
                if (rgb != null) {
                    GLES30.glUniform3f(pipe.uColors[localFaceIdx], rgb[0], rgb[1], rgb[2])
                } else {
                    GLES30.glUniform3f(pipe.uColors[localFaceIdx], -1f, -1f, -1f)
                }
                val fr = pc.florian[localFaceIdx]
                GLES30.glUniform4f(pipe.uRadii[localFaceIdx], fr[0], fr[1], fr[2], fr[3])
            }
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, pipe.boxVertexCount)
        }

        // 3. 推送投影快照给上层透明 Compose Canvas（用于青/亮橙描边、单格拾取、翻面箭头）
        val mvpWorld = Mat4.mul(vp, rotCam)
        onProjectionSnapshot(
            InputCubeProjectionSnapshot(
                puzzleId = pid,
                mvpWorld = mvpWorld,
                rotMat = rotCam,
                viewportW = vw,
                viewportH = vh,
                unit = model.unit
            )
        )

        if (needNextFrame) {
            requestRenderCallback()
        }
    }

    private fun resolvePieceFaceRgb(
        pc: CubiePiece,
        localFaceIdx: Int,
        puzzleId: PuzzleId,
        maxGx: Int,
        maxGy: Int,
        maxGz: Int,
        faces: Map<Face, List<StickerColor?>>,
        scanFace: Face?,
        liveColors: List<StickerColor?>?,
        rgbLut: Array<FloatArray>
    ): FloatArray? {
        // 仅模板中原本外露的面才渲染贴纸，内部机械面返回 null（shader 渲染深石墨内腔）
        if (pc.localColors[localFaceIdx] == null) return null

        val cell = gridToFaceCell(localFaceIdx, pc.gx, pc.gy, pc.gz, maxGx, maxGy, maxGz) ?: return null
        if (LabColorResolver.isVoidCenter(puzzleId, cell.row, cell.col)) return null

        val (_, cols) = puzzleId.faceDims(cell.face)
        val idx = cell.row * cols + cell.col

        // 相机模式：当前待扫面优先显示锁定态实时预览色；待机态（liveColors == null）显式呈深石墨灰未填态
        if (scanFace != null && cell.face == scanFace) {
            val liveCol = liveColors?.getOrNull(idx)
            if (liveCol != null) {
                return rgbLut[liveCol.ordinal]
            }
            return activeUnfilledRgb
        }

        val sticker = faces[cell.face]?.getOrNull(idx)
        return if (sticker != null) {
            rgbLut[sticker.ordinal]
        } else {
            idleUnfilledRgb
        }
    }

    companion object {
        /**
         * 将块体整数坐标 (gx, gy, gz) 与局部外露面索引 (0:+X/R, 1:-X/L, 2:+Y/U, 3:-Y/D, 4:+Z/F, 5:-Z/B)
         * 精确映射为 StandardCubeState 的 CellKey(face, row, col)（与 PuzzleModel.faceCellToGrid 100% 互逆）。
         */
        fun gridToFaceCell(
            localFaceIdx: Int,
            gx: Int,
            gy: Int,
            gz: Int,
            maxGx: Int,
            maxGy: Int,
            maxGz: Int
        ): CellKey? = when (localFaceIdx) {
            0 -> if (gx == maxGx) CellKey(Face.R, (maxGy - gy) / 2, (maxGz - gz) / 2) else null
            1 -> if (gx == -maxGx) CellKey(Face.L, (maxGy - gy) / 2, (gz + maxGz) / 2) else null
            2 -> if (gy == maxGy) CellKey(Face.U, (gz + maxGz) / 2, (gx + maxGx) / 2) else null
            3 -> if (gy == -maxGy) CellKey(Face.D, (maxGz - gz) / 2, (gx + maxGx) / 2) else null
            4 -> if (gz == maxGz) CellKey(Face.F, (maxGy - gy) / 2, (gx + maxGx) / 2) else null
            5 -> if (gz == -maxGz) CellKey(Face.B, (maxGy - gy) / 2, (maxGx - gx) / 2) else null
            else -> null
        }

        /**
         * 标准 FastOutSlowIn 三次贝塞尔缓动（CubicBezier(0.4, 0.0, 0.2, 1.0) 数值求解）。
         */
        private fun fastOutSlowIn(x: Float): Float {
            val clamped = x.coerceIn(0f, 1f)
            if (clamped <= 0f || clamped >= 1f) return clamped
            var t = clamped
            repeat(5) {
                val inv = 1f - t
                val bx = 3f * inv * inv * t * 0.4f + 3f * inv * t * t * 0.2f + t * t * t
                val dbx = 3f * inv * inv * 0.4f + 6f * inv * t * (0.2f - 0.4f) + 3f * t * t * (1f - 0.2f)
                if (abs(dbx) > 1e-5f) {
                    t = (t - (bx - clamped) / dbx).coerceIn(0f, 1f)
                }
            }
            val inv = 1f - t
            return (3f * inv * t * t * 1.0f + t * t * t).coerceIn(0f, 1f)
        }
    }
}
