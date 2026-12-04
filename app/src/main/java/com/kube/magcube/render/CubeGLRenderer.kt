package com.kube.magcube.render

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.Mat4
import com.kube.magcube.core.model.Move
import com.kube.magcube.core.model.PuzzleModel
import com.kube.magcube.core.model.Quat
import com.kube.magcube.core.model.StickerColor
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.tan

enum class FinishMode(val id: String, val label: String) {
    MATTE("matte", "赛级微润雾面"),
    UV("uv", "旗舰 UV 高光");

    companion object {
        fun fromId(id: String?): FinishMode = entries.firstOrNull { it.id == id } ?: MATTE
    }
}

enum class RenderQuality(val id: String, val label: String, val dprCap: Float) {
    Q_1080P("1080p", "1080P 流畅", 1.5f),
    Q_2K("2k", "2K 超清", 2.0f),
    Q_4K("4k", "4K 极致", 3.0f);

    companion object {
        fun fromId(id: String?): RenderQuality = entries.firstOrNull { it.id == id } ?: Q_2K
    }
}

enum class FoldLayoutMode(val id: String, val label: String) {
    SPLIT("split", "左右 6:4"),
    CENTER("center", "居中上下");

    companion object {
        fun fromId(id: String?): FoldLayoutMode = entries.firstOrNull { it.id == id } ?: SPLIT
    }
}

/**
 * 舞台几何参数（以逻辑像素 px 传入，供离轴移轴投影计算）。
 */
data class StageViewport(
    val appW: Float = 1080f,
    val appH: Float = 2400f,
    val stageLeft: Float = 0f,
    val stageTop: Float = 160f,
    val stageW: Float = 1080f,
    val stageH: Float = 1700f,
    val isFoldSplit: Boolean = false,
    val isFoldCenter: Boolean = false
)

/**
 * 导出给 Compose Canvas 绘制 3D 空间弧形引导箭头的帧投影快照。
 */
data class ArrowProjectionSnapshot(
    val mvp: FloatArray,
    val appW: Float,
    val appH: Float,
    val activeMove: Move?,
    val isAnimating: Boolean
)

/**
 * 单层旋转动画状态（带 animToken 并发锁，支持自由态跟手搓层起点补间与回弹）。
 */
class LayerAnimation(
    val move: Move,
    val axis: FloatArray,
    val startRad: Float = 0f,
    val targetRad: Float,
    val durationMs: Float,
    val token: Long,
    val commitOnFinish: Boolean = true,
    val onFinished: (Long) -> Unit
) {
    var elapsedMs: Float = 0f
    var currentRad: Float = startRad
}

/**
 * 自由态手指搓层的实时跟手旋转状态。
 */
private data class InteractiveLayerTurn(
    val move: Move,
    val axis: FloatArray,
    var currentRad: Float = 0f
)

/**
 * 主舞台零残影 OpenGL ES 3.0 渲染器（配合 RENDERMODE_WHEN_DIRTY 静止零 GPU 占用）。
 */
class CubeGLRenderer(
    private val modelRef: AtomicReference<PuzzleModel>,
    private val requestRenderCallback: () -> Unit,
    private val onArrowSnapshot: (ArrowProjectionSnapshot) -> Unit
) : GLSurfaceView.Renderer {

    private val stateLock = Any()
    private var pipeline: FlorianGLPipeline? = null

    @Volatile
    var finishMode: FinishMode = FinishMode.MATTE

    @Volatile
    var customHexColors: Map<StickerColor, String> = StickerColor.entries.associateWith { it.defaultHex }

    @Volatile
    var stageViewport: StageViewport = StageViewport()

    @Volatile
    var guideMove: Move? = null

    @Volatile
    var cameraTweenDurationMs: Float = 360f

    private var quat: Quat = Quat.HOME_Q
    private var velX: Float = 0f
    private var velY: Float = 0f
    private var dragging: Boolean = false

    private var tweenFrom: Quat? = null
    private var tweenTo: Quat? = null
    private var tweenElapsedMs: Float = 0f
    private var tweenDurationMs: Float = 360f

    private var currentAnim: LayerAnimation? = null
    private var interactiveTurn: InteractiveLayerTurn? = null
    private var lastFrameNs: Long = 0L

    // 亮瓷白底 #F9F9F6
    private val clearR = 0xF9 / 255f
    private val clearG = 0xF9 / 255f
    private val clearB = 0xF6 / 255f

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        pipeline = FlorianGLPipeline()
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glClearColor(clearR, clearG, clearB, 1f)
        lastFrameNs = System.nanoTime()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, max(1, width), max(1, height))
        requestRenderCallback()
    }

    fun onDragStart() {
        synchronized(stateLock) {
            dragging = true
            tweenFrom = null
            tweenTo = null
            velX = 0f
            velY = 0f
            lastFrameNs = System.nanoTime()
        }
        requestRenderCallback()
    }

    fun onDragDelta(dxDp: Float, dyDp: Float) {
        synchronized(stateLock) {
            val rx = dxDp * 0.0085f
            val ry = dyDp * 0.0085f
            val dq = Quat.fromAxisAngle(1f, 0f, 0f, ry) * Quat.fromAxisAngle(0f, 1f, 0f, rx)
            quat = (dq * quat).normalized()
            velX = rx * 0.72f
            velY = ry * 0.72f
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

    fun tweenToHome(durationMs: Float = cameraTweenDurationMs) {
        tweenTo(Quat.HOME_Q, durationMs)
    }

    fun snapToHome() {
        synchronized(stateLock) {
            velX = 0f
            velY = 0f
            tweenFrom = null
            tweenTo = null
            quat = Quat.HOME_Q
        }
        requestRenderCallback()
    }

    fun tweenTo(target: Quat, durationMs: Float = cameraTweenDurationMs) {
        synchronized(stateLock) {
            velX = 0f
            velY = 0f
            tweenFrom = quat
            tweenTo = target.normalized()
            tweenElapsedMs = 0f
            tweenDurationMs = durationMs.coerceAtLeast(160f)
            lastFrameNs = System.nanoTime()
        }
        requestRenderCallback()
    }

    /**
     * 镜头自动跟转：若当前步的目标面背对镜头，则按全局速度配置（含新手低速 1400ms）平滑切至最佳视角。
     */
    fun ensureFaceVisible(face: Face, durationMs: Float = cameraTweenDurationMs) {
        synchronized(stateLock) {
            val m = quat.toMat4()
            val dotZ = m[2] * face.ax + m[6] * face.ay + m[10] * face.az
            if (dotZ > 0.22f) return
            val target = when (face) {
                Face.B -> (Quat.fromAxisAngle(1f, 0f, 0f, 0.44f) * Quat.fromAxisAngle(0f, 1f, 0f, 2.52f)).normalized()
                Face.L -> (Quat.fromAxisAngle(1f, 0f, 0f, 0.44f) * Quat.fromAxisAngle(0f, 1f, 0f, 0.65f)).normalized()
                Face.D -> (Quat.fromAxisAngle(1f, 0f, 0f, -0.52f) * Quat.fromAxisAngle(0f, 1f, 0f, -0.60f)).normalized()
                else -> Quat.HOME_Q
            }
            velX = 0f; velY = 0f
            tweenFrom = quat
            tweenTo = target
            tweenElapsedMs = 0f
            tweenDurationMs = durationMs.coerceAtLeast(160f)
            lastFrameNs = System.nanoTime()
        }
        requestRenderCallback()
    }

    fun computeCameraSnapshot(): StageCameraSnapshot {
        val curQuat = synchronized(stateLock) { quat }
        return StageCameraSnapshot.build(stageViewport, curQuat)
    }

    fun beginInteractiveLayer(move: Move) {
        synchronized(stateLock) {
            velX = 0f
            velY = 0f
            tweenFrom = null
            tweenTo = null
            interactiveTurn = InteractiveLayerTurn(
                move = move,
                axis = move.face.axisFloat,
                currentRad = 0f
            )
            lastFrameNs = System.nanoTime()
        }
        requestRenderCallback()
    }

    fun updateInteractiveLayerAngle(rad: Float) {
        synchronized(stateLock) {
            val turn = interactiveTurn ?: return
            turn.currentRad = rad.coerceIn(-1.75f, 1.75f)
            lastFrameNs = System.nanoTime()
        }
        requestRenderCallback()
    }

    /**
     * 结束自由态跟手搓层：
     * - commitMove != null：从当前跟手角度平滑吸附至 ±90° 并落地 applyMove；
     * - commitMove == null：从当前跟手角度平滑回弹至 0° 且不改变魔方状态。
     */
    fun finishInteractiveLayer(
        commitMove: Move?,
        durationMs: Float,
        token: Long,
        onFinished: (Long, Boolean) -> Unit
    ) {
        synchronized(stateLock) {
            val turn = interactiveTurn ?: return
            interactiveTurn = null
            val startRad = turn.currentRad
            val moveForAnim = commitMove ?: turn.move
            val targetRad = commitMove?.radAngle() ?: 0f
            val shouldCommit = commitMove != null
            currentAnim = LayerAnimation(
                move = moveForAnim,
                axis = moveForAnim.face.axisFloat,
                startRad = startRad,
                targetRad = targetRad,
                durationMs = durationMs.coerceAtLeast(45f),
                token = token,
                commitOnFinish = shouldCommit,
                onFinished = { tok -> onFinished(tok, shouldCommit) }
            )
            lastFrameNs = System.nanoTime()
        }
        requestRenderCallback()
    }

    fun cancelInteractiveLayer() {
        synchronized(stateLock) {
            interactiveTurn = null
        }
        requestRenderCallback()
    }

    fun startLayerAnimation(
        move: Move,
        durationMs: Float,
        token: Long,
        onFinished: (Long) -> Unit
    ) {
        synchronized(stateLock) {
            interactiveTurn = null
            currentAnim = LayerAnimation(
                move = move,
                axis = move.face.axisFloat,
                startRad = 0f,
                targetRad = move.radAngle(),
                durationMs = durationMs.coerceAtLeast(30f),
                token = token,
                commitOnFinish = true,
                onFinished = onFinished
            )
            lastFrameNs = System.nanoTime()
        }
        requestRenderCallback()
    }

    /**
     * 取消当前动画；若 commit = true，则立刻将正在转动的该层吸附落地到 90° 正交整数网格。
     */
    fun cancelAnimation(commit: Boolean): Move? {
        val committedMove: Move?
        synchronized(stateLock) {
            interactiveTurn = null
            val a = currentAnim
            currentAnim = null
            if (a != null && commit && a.commitOnFinish) {
                modelRef.get().applyMove(a.move)
                committedMove = a.move
            } else {
                committedMove = null
            }
        }
        requestRenderCallback()
        return committedMove
    }

    fun hasActiveAnimation(): Boolean = synchronized(stateLock) { currentAnim != null || interactiveTurn != null }

    fun releaseResources() {
        pipeline?.release()
        pipeline = null
    }

    override fun onDrawFrame(gl: GL10?) {
        val pipe = pipeline ?: return
        val nowNs = System.nanoTime()
        val rawDt = if (lastFrameNs == 0L) 0.016f else ((nowNs - lastFrameNs) / 1_000_000_000f)
        val dt = rawDt.coerceIn(0.001f, 0.05f)
        lastFrameNs = nowNs

        var needNextFrame = false
        var finishedAnim: LayerAnimation? = null
        val curQuat: Quat
        val animSnapshot: LayerAnimation?
        val interactiveMoveSnap: Move?
        val interactiveAxisSnap: FloatArray?
        val interactiveRadSnap: Float

        synchronized(stateLock) {
            // 1. 镜头补间（与全局速度配置同步的 FastOutSlowIn 缓动）或惯性旋转
            val tFrom = tweenFrom
            val tTo = tweenTo
            if (tFrom != null && tTo != null) {
                needNextFrame = true
                tweenElapsedMs += dt * 1000f
                val t = min(1f, tweenElapsedMs / tweenDurationMs.coerceAtLeast(1f))
                val ease = fastOutSlowIn(t)
                quat = Quat.slerp(tFrom, tTo, ease)
                if (t >= 1f) {
                    quat = tTo
                    tweenFrom = null
                    tweenTo = null
                }
            } else if (!dragging && (abs(velX) > 1e-4f || abs(velY) > 1e-4f)) {
                needNextFrame = true
                val dq = Quat.fromAxisAngle(1f, 0f, 0f, velY) * Quat.fromAxisAngle(0f, 1f, 0f, velX)
                quat = (dq * quat).normalized()
                val damp = 0.88f.pow(dt * 60f)
                velX *= damp
                velY *= damp
                if (abs(velX) <= 1e-4f && abs(velY) <= 1e-4f) {
                    velX = 0f; velY = 0f
                }
            }

            // 2. 单层动画步进（FastOutSlowIn 起步轻、中段匀、落位稳）与落地 90° 精确吸附
            val anim = currentAnim
            if (anim != null) {
                needNextFrame = true
                anim.elapsedMs += dt * 1000f
                val t = min(1f, anim.elapsedMs / anim.durationMs)
                val ease = if (t >= 1f) 1f else fastOutSlowIn(t)
                anim.currentRad = anim.startRad + (anim.targetRad - anim.startRad) * ease
                if (t >= 1f) {
                    currentAnim = null
                    if (anim.commitOnFinish) {
                        modelRef.get().applyMove(anim.move)
                    }
                    finishedAnim = anim
                }
            }

            curQuat = quat
            animSnapshot = currentAnim
            val iturn = interactiveTurn
            interactiveMoveSnap = iturn?.move
            interactiveAxisSnap = iturn?.axis
            interactiveRadSnap = iturn?.currentRad ?: 0f
        }

        // 3. 渲染纯白背景 + 离轴移轴零裁切 3D 实体（与射线拾取 100% 同源相机矩阵）
        GLES30.glClearColor(clearR, clearG, clearB, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glUseProgram(pipe.program)

        val camSnap = StageCameraSnapshot.build(stageViewport, curQuat)
        val appW = camSnap.appW
        val appH = camSnap.appH
        val camDist = camSnap.camDist
        val projM = Mat4.offAxisPerspective(camSnap.fyScale, appW, appH, 0.5f, 50f, camSnap.ndcOffX, camSnap.ndcOffY)
        val vp = Mat4.mul(projM, Mat4.translation(0f, 0f, -camDist))
        val rotCam = camSnap.rotCam

        GLES30.glUniform3f(pipe.uCamPos, 0f, 0f, camDist)
        GLES30.glUniform1f(pipe.uFinish, if (finishMode == FinishMode.UV) 1f else 0f)
        GLES30.glUniform1f(pipe.uAlpha, 1f)

        val colorMap = customHexColors
        val rgbLut = Array(6) { idx ->
            val sc = StickerColor.entries[idx]
            sc.toRgb01(colorMap[sc])
        }

        val model = modelRef.get()
        val activeLayerMove: Move? = animSnapshot?.move ?: interactiveMoveSnap
        val animM: FloatArray? = when {
            animSnapshot != null -> Quat.fromAxisAngle(
                animSnapshot.axis[0], animSnapshot.axis[1], animSnapshot.axis[2], animSnapshot.currentRad
            ).toMat4()
            interactiveAxisSnap != null -> Quat.fromAxisAngle(
                interactiveAxisSnap[0], interactiveAxisSnap[1], interactiveAxisSnap[2], interactiveRadSnap
            ).toMat4()
            else -> null
        }

        // (1) 深石墨磁力球轴仅在 3×3 / 2×2 / Void 渲染，长方体零穿模
        if (model.puzzleId.hasCoreSphere) {
            pipe.bindMesh(pipe.coreVbo)
            val coreScale = if (model.puzzleId.isVoid) 1.15f else 1.30f
            val coreM = Mat4.mul(rotCam, Mat4.scale(coreScale))
            GLES30.glUniformMatrix4fv(pipe.uModel, 1, false, coreM, 0)
            GLES30.glUniformMatrix4fv(pipe.uMvp, 1, false, Mat4.mul(vp, coreM), 0)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, pipe.coreVertexCount)
        }

        // (2) 100% 纯净不透明 Florian Cut 实体块渲染（零运动残影、零地面阴影）
        pipe.bindMesh(pipe.boxVbo)
        val piecesSnapshot = model.pieces.toList()
        for (pc in piecesSnapshot) {
            var localM = Mat4.mul(
                Mat4.translation(pc.pos[0], pc.pos[1], pc.pos[2]),
                Mat4.mul(pc.quat.toMat4(), Mat4.scale(pc.scale))
            )
            if (activeLayerMove != null && animM != null && model.isInMoveLayer(pc, activeLayerMove)) {
                localM = Mat4.mul(animM, localM)
            }
            val modelM = Mat4.mul(rotCam, localM)
            GLES30.glUniformMatrix4fv(pipe.uModel, 1, false, modelM, 0)
            GLES30.glUniformMatrix4fv(pipe.uMvp, 1, false, Mat4.mul(vp, modelM), 0)

            for (i in 0 until 6) {
                val ck = pc.localColors[i]
                if (ck != null) {
                    val rgb = rgbLut[ck.ordinal]
                    GLES30.glUniform3f(pipe.uColors[i], rgb[0], rgb[1], rgb[2])
                } else {
                    GLES30.glUniform3f(pipe.uColors[i], -1f, -1f, -1f)
                }
                val fr = pc.florian[i]
                GLES30.glUniform4f(pipe.uRadii[i], fr[0], fr[1], fr[2], fr[3])
            }
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, pipe.boxVertexCount)
        }

        // 4. 推送 3D 弧形引导箭头投影矩阵快照给 Compose 上层 Canvas
        val mvpWorld = camSnap.mvpWorld
        onArrowSnapshot(
            ArrowProjectionSnapshot(
                mvp = mvpWorld,
                appW = appW,
                appH = appH,
                activeMove = guideMove,
                isAnimating = activeLayerMove != null
            )
        )

        // 5. 动画落地后回调主线程控制流
        finishedAnim?.let { done ->
            done.onFinished(done.token)
        }

        // 6. 仅当有动态运动时才继续请求下一帧；静止瞬间自动归零 GPU 占用
        if (needNextFrame) {
            requestRenderCallback()
        }
    }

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
