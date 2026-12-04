package com.kube.magcube.render

import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.Mat4
import com.kube.magcube.core.model.Move
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.PuzzleModel
import com.kube.magcube.core.model.Quat
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 主舞台离轴相机投影参数快照（与 CubeGLRenderer.onDrawFrame 100% 同源，供精确射线反投影与切向向量投影使用）。
 */
data class StageCameraSnapshot(
    val appW: Float,
    val appH: Float,
    val stageLeft: Float,
    val stageTop: Float,
    val stageW: Float,
    val stageH: Float,
    val camDist: Float,
    val fyScale: Float,
    val pxScale: Float,
    val ndcOffX: Float,
    val ndcOffY: Float,
    val rotCam: FloatArray,
    val mvpWorld: FloatArray
) {
    companion object {
        fun build(vpCfg: StageViewport, curQuat: Quat): StageCameraSnapshot {
            val appW = max(120f, vpCfg.appW)
            val appH = max(120f, vpCfg.appH)
            val sw = max(120f, vpCfg.stageW)
            val sh = max(120f, vpCfg.stageH)
            val stageAsp = sw / sh
            val fovStage = (32.0 * PI / 180.0).toFloat()

            val baseDist = when {
                vpCfg.isFoldSplit -> 9.3f
                vpCfg.isFoldCenter -> 9.2f
                else -> 9.9f
            }
            val camDist = if (stageAsp < 1f) baseDist / stageAsp else baseDist
            val cx = vpCfg.stageLeft + sw * 0.5f
            val cy = vpCfg.stageTop + sh * 0.5f
            val ndcOffX = (cx / appW) * 2f - 1f
            val ndcOffY = 1f - (cy / appH) * 2f
            val fyScale = (sh / appH) / tan(fovStage * 0.5f)
            val pxScale = fyScale * (appH / appW)

            val projM = Mat4.offAxisPerspective(fyScale, appW, appH, 0.5f, 50f, ndcOffX, ndcOffY)
            val vp = Mat4.mul(projM, Mat4.translation(0f, 0f, -camDist))
            val rotCam = curQuat.toMat4()
            val mvpWorld = Mat4.mul(vp, rotCam)

            return StageCameraSnapshot(
                appW = appW,
                appH = appH,
                stageLeft = vpCfg.stageLeft,
                stageTop = vpCfg.stageTop,
                stageW = sw,
                stageH = sh,
                camDist = camDist,
                fyScale = fyScale,
                pxScale = pxScale,
                ndcOffX = ndcOffX,
                ndcOffY = ndcOffY,
                rotCam = rotCam,
                mvpWorld = mvpWorld
            )
        }
    }
}

/**
 * ACTION_DOWN 3D 射线拾取命中信息（记录命中块整数网格坐标、命中的魔方外表面法线与局部交点）。
 */
data class LayerHitInfo(
    val puzzleId: PuzzleId,
    val gx: Int,
    val gy: Int,
    val gz: Int,
    val hitFace: Face,
    val hitLocal: FloatArray,
    val unit: Float
)

/**
 * ACTION_MOVE 经三维切向向量投影与右手叉积解析出的目标单层旋转方案。
 */
data class ResolvedLayerSwipe(
    val move: Move,
    val screenForwardX: Float,
    val screenForwardY: Float,
    val targetRad: Float
)

/**
 * 纯数学 3D 射线拾取与视角无关防转反搓层解算器：
 * 1. ACTION_DOWN：解析反投影 off-axis 透视矩阵得到魔方局部空间射线，与各实体块 AABB 求最近交点，确定命中块与外表面法线 N（天然跳过 Void 中心镂空）。
 * 2. ACTION_MOVE：将命中面的两条正交局部切向基轴 T1/T2 投影到屏幕 2D 空间，与手指划动向量点积取最大投影方向得局部拨动方向 D；
 *    由右手叉积 ω = N × D 唯一确定旋转轴与正负方向，进而映射到对应外层 Face 与 turns(1=顺时针 / 3=逆时针)。
 *    任意 360° 视角（含倒置、仰视、背面）均绝对不会转反！
 */
object CubeLayerSwipePicker {

    /**
     * 射线拾取正方体魔方外表面块体。
     * @param stageX 触点相对于 CubeInteractiveStage 左上角的 X 像素
     * @param stageY 触点相对于 CubeInteractiveStage 左上角的 Y 像素
     */
    fun pickCubieFace(
        stageX: Float,
        stageY: Float,
        cam: StageCameraSnapshot,
        model: PuzzleModel
    ): LayerHitInfo? {
        val pid = model.puzzleId
        if (pid.isCuboid) return null

        val rootX = cam.stageLeft + stageX
        val rootY = cam.stageTop + stageY
        val ndcX = (rootX / cam.appW) * 2f - 1f
        val ndcY = 1f - (rootY / cam.appH) * 2f

        // 精确解析反投影 offAxisPerspective（视图空间 z = -1 平面）
        val vx = (ndcX - cam.ndcOffX) / cam.pxScale
        val vy = (ndcY - cam.ndcOffY) / cam.fyScale
        val vz = -1f
        val vLen = sqrt(vx * vx + vy * vy + vz * vz).coerceAtLeast(1e-6f)
        val dvx = vx / vLen
        val dvy = vy / vLen
        val dvz = vz / vLen

        // 将视空间相机原点 (0, 0, camDist) 与射线方向 (dvx, dvy, dvz) 经 rotCam^T 变换到魔方局部空间
        val r = cam.rotCam
        val ox = r[2] * cam.camDist
        val oy = r[6] * cam.camDist
        val oz = r[10] * cam.camDist

        val dx = r[0] * dvx + r[1] * dvy + r[2] * dvz
        val dy = r[4] * dvx + r[5] * dvy + r[6] * dvz
        val dz = r[8] * dvx + r[9] * dvy + r[10] * dvz

        val unit = model.unit
        val half = unit * 0.502f
        val maxGx = pid.nx - 1
        val maxGy = pid.ny - 1
        val maxGz = pid.nz - 1

        var bestT = Float.POSITIVE_INFINITY
        var bestHit: LayerHitInfo? = null

        for (pc in model.pieces) {
            val minX = pc.pos[0] - half
            val maxX = pc.pos[0] + half
            val minY = pc.pos[1] - half
            val maxY = pc.pos[1] + half
            val minZ = pc.pos[2] - half
            val maxZ = pc.pos[2] + half

            val hitResult = intersectRayAabb(ox, oy, oz, dx, dy, dz, minX, maxX, minY, maxY, minZ, maxZ) ?: continue
            val (tHit, hitFace) = hitResult
            if (tHit <= 0.01f || tHit >= bestT) continue

            // 仅接受命中的是魔方外表面（防止 Void 射线穿过中孔命中内壁）
            if (!isOuterFaceOfPiece(hitFace, pc.gx, pc.gy, pc.gz, maxGx, maxGy, maxGz)) continue

            bestT = tHit
            bestHit = LayerHitInfo(
                puzzleId = pid,
                gx = pc.gx,
                gy = pc.gy,
                gz = pc.gz,
                hitFace = hitFace,
                hitLocal = floatArrayOf(ox + dx * tHit, oy + dy * tHit, oz + dz * tHit),
                unit = unit
            )
        }

        return bestHit
    }

    /**
     * 基于命中点、当前相机矩阵与屏幕划动位移 (dragDxPx, dragDyPx)，
     * 通过切向基轴屏幕投影点积 + 右手叉积 ω = N × D 解算出防转反的目标单层旋转。
     * 若划动对应 3×3 中层（无对应外层 Move）或投影退化，返回 null（优雅交还视角旋转）。
     */
    fun resolveSwipeMove(
        hit: LayerHitInfo,
        cam: StageCameraSnapshot,
        dragDxPx: Float,
        dragDyPx: Float
    ): ResolvedLayerSwipe? {
        val dragLen = hypot(dragDxPx.toDouble(), dragDyPx.toDouble()).toFloat()
        if (dragLen < 1e-3f) return null
        val ux = dragDxPx / dragLen
        val uy = dragDyPx / dragLen

        val n = hit.hitFace
        val nx = n.ax.toFloat()
        val ny = n.ay.toFloat()
        val nz = n.az.toFloat()

        // 命中面内两条正交单位切向轴 T1, T2
        val (t1, t2) = tangentAxesForFace(n)
        val step = hit.unit * 0.45f
        val p0 = Mat4.project(cam.mvpWorld, hit.hitLocal, cam.appW, cam.appH)
        val p1 = Mat4.project(
            cam.mvpWorld,
            floatArrayOf(hit.hitLocal[0] + t1[0] * step, hit.hitLocal[1] + t1[1] * step, hit.hitLocal[2] + t1[2] * step),
            cam.appW,
            cam.appH
        )
        val p2 = Mat4.project(
            cam.mvpWorld,
            floatArrayOf(hit.hitLocal[0] + t2[0] * step, hit.hitLocal[1] + t2[1] * step, hit.hitLocal[2] + t2[2] * step),
            cam.appW,
            cam.appH
        )

        val v1x = p1[0] - p0[0]
        val v1y = p1[1] - p0[1]
        val l1 = hypot(v1x.toDouble(), v1y.toDouble()).toFloat()

        val v2x = p2[0] - p0[0]
        val v2y = p2[1] - p0[1]
        val l2 = hypot(v2x.toDouble(), v2y.toDouble()).toFloat()

        if (l1 < 1e-3f && l2 < 1e-3f) return null

        val s1x = if (l1 >= 1e-3f) v1x / l1 else 0f
        val s1y = if (l1 >= 1e-3f) v1y / l1 else 0f
        val s2x = if (l2 >= 1e-3f) v2x / l2 else 0f
        val s2y = if (l2 >= 1e-3f) v2y / l2 else 0f

        val dot1 = if (l1 >= 1e-3f) (ux * s1x + uy * s1y) else 0f
        val dot2 = if (l2 >= 1e-3f) (ux * s2x + uy * s2y) else 0f

        val bestAbs = max(abs(dot1), abs(dot2))
        if (bestAbs < 0.25f) return null

        val dVec: FloatArray
        val screenFwdX: Float
        val screenFwdY: Float
        if (abs(dot1) >= abs(dot2)) {
            val sgn = if (dot1 >= 0f) 1f else -1f
            dVec = floatArrayOf(t1[0] * sgn, t1[1] * sgn, t1[2] * sgn)
            screenFwdX = s1x * sgn
            screenFwdY = s1y * sgn
        } else {
            val sgn = if (dot2 >= 0f) 1f else -1f
            dVec = floatArrayOf(t2[0] * sgn, t2[1] * sgn, t2[2] * sgn)
            screenFwdX = s2x * sgn
            screenFwdY = s2y * sgn
        }

        // 右手定则角速度轴：ω = N × D，满足 ω × N = +D
        val wx = ny * dVec[2] - nz * dVec[1]
        val wy = nz * dVec[0] - nx * dVec[2]
        val wz = nx * dVec[1] - ny * dVec[0]

        val maxGx = hit.puzzleId.nx - 1
        val maxGy = hit.puzzleId.ny - 1
        val maxGz = hit.puzzleId.nz - 1

        val targetFace: Face = when {
            abs(wx) > 0.5f -> when (hit.gx) {
                maxGx -> Face.R
                -maxGx -> Face.L
                else -> return null // 3×3 / Void 中层 M 无外层 Move，交还视角旋转
            }
            abs(wy) > 0.5f -> when (hit.gy) {
                maxGy -> Face.U
                -maxGy -> Face.D
                else -> return null // 中层 E
            }
            abs(wz) > 0.5f -> when (hit.gz) {
                maxGz -> Face.F
                -maxGz -> Face.B
                else -> return null // 中层 S
            }
            else -> return null
        }

        // 校验 ω 与外法线 face.axis 同向或反向：
        // Move(face, 1) 顺时针 90° 对应绕 +axis 旋转 -π/2（即 ω 反向于 +axis）
        // Move(face, 3) 逆时针 90° 对应绕 +axis 旋转 +π/2（即 ω 同向于 +axis）
        val omegaDotFace = wx * targetFace.ax + wy * targetFace.ay + wz * targetFace.az
        val turns = if (omegaDotFace < 0f) 1 else 3
        val move = Move(targetFace, turns)

        return ResolvedLayerSwipe(
            move = move,
            screenForwardX = screenFwdX,
            screenForwardY = screenFwdY,
            targetRad = move.radAngle()
        )
    }

    private fun tangentAxesForFace(face: Face): Pair<FloatArray, FloatArray> = when (face) {
        Face.R, Face.L -> floatArrayOf(0f, 1f, 0f) to floatArrayOf(0f, 0f, 1f)
        Face.U, Face.D -> floatArrayOf(1f, 0f, 0f) to floatArrayOf(0f, 0f, 1f)
        Face.F, Face.B -> floatArrayOf(1f, 0f, 0f) to floatArrayOf(0f, 1f, 0f)
    }

    private fun isOuterFaceOfPiece(
        face: Face,
        gx: Int,
        gy: Int,
        gz: Int,
        maxGx: Int,
        maxGy: Int,
        maxGz: Int
    ): Boolean = when (face) {
        Face.R -> gx == maxGx
        Face.L -> gx == -maxGx
        Face.U -> gy == maxGy
        Face.D -> gy == -maxGy
        Face.F -> gz == maxGz
        Face.B -> gz == -maxGz
    }

    private fun intersectRayAabb(
        ox: Float, oy: Float, oz: Float,
        dx: Float, dy: Float, dz: Float,
        minX: Float, maxX: Float,
        minY: Float, maxY: Float,
        minZ: Float, maxZ: Float
    ): Pair<Float, Face>? {
        var tMin = Float.NEGATIVE_INFINITY
        var tMax = Float.POSITIVE_INFINITY
        var hitFace: Face? = null

        // X slab
        if (abs(dx) < 1e-7f) {
            if (ox < minX || ox > maxX) return null
        } else {
            val invD = 1f / dx
            var t1 = (minX - ox) * invD
            var t2 = (maxX - ox) * invD
            var fNear = Face.L
            if (t1 > t2) {
                val tmp = t1; t1 = t2; t2 = tmp
                fNear = Face.R
            }
            if (t1 > tMin) {
                tMin = t1
                hitFace = fNear
            }
            tMax = min(tMax, t2)
            if (tMin > tMax) return null
        }

        // Y slab
        if (abs(dy) < 1e-7f) {
            if (oy < minY || oy > maxY) return null
        } else {
            val invD = 1f / dy
            var t1 = (minY - oy) * invD
            var t2 = (maxY - oy) * invD
            var fNear = Face.D
            if (t1 > t2) {
                val tmp = t1; t1 = t2; t2 = tmp
                fNear = Face.U
            }
            if (t1 > tMin) {
                tMin = t1
                hitFace = fNear
            }
            tMax = min(tMax, t2)
            if (tMin > tMax) return null
        }

        // Z slab
        if (abs(dz) < 1e-7f) {
            if (oz < minZ || oz > maxZ) return null
        } else {
            val invD = 1f / dz
            var t1 = (minZ - oz) * invD
            var t2 = (maxZ - oz) * invD
            var fNear = Face.B
            if (t1 > t2) {
                val tmp = t1; t1 = t2; t2 = tmp
                fNear = Face.F
            }
            if (t1 > tMin) {
                tMin = t1
                hitFace = fNear
            }
            tMax = min(tMax, t2)
            if (tMin > tMax) return null
        }

        val face = hitFace ?: return null
        if (tMin <= 0f) return null
        return tMin to face
    }
}
