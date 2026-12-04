package com.kube.magcube

import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.Mat4
import com.kube.magcube.core.model.Move
import com.kube.magcube.core.model.MoveNotation
import com.kube.magcube.core.model.PatternCatalog
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.PuzzleModel
import com.kube.magcube.core.model.Quat
import com.kube.magcube.core.model.StandardCubeState
import com.kube.magcube.core.solver.PatternDirectSolver
import com.kube.magcube.core.solver.PuzzleSolver
import com.kube.magcube.core.solver.StateValidator
import com.kube.magcube.render.CubeLayerSwipePicker
import com.kube.magcube.render.StageCameraSnapshot
import com.kube.magcube.render.StageViewport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.random.Random

class Round3FeaturesTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun warmup() {
            val cacheFile = File(System.getProperty("java.io.tmpdir"), "kube_test_min2phase_v1.bin")
            PuzzleSolver.warmup3x3Tables(cacheFile)
        }
    }

    @Test
    fun testPatternCatalogGenerationAndValidation() {
        assertEquals(11, PatternCatalog.forPuzzle(PuzzleId.CUBE_3X3).size)
        assertEquals(3, PatternCatalog.forPuzzle(PuzzleId.CUBE_2X2).size)
        assertEquals(3, PatternCatalog.forPuzzle(PuzzleId.VOID_3X3).size)

        // 长方体不支持花式图鉴
        assertTrue(PatternCatalog.forPuzzle(PuzzleId.CUBOID_2X2X3).isEmpty())
        assertTrue(PatternCatalog.forPuzzle(PuzzleId.CUBOID_3X2X1).isEmpty())
        assertTrue(PatternCatalog.forPuzzle(PuzzleId.CUBOID_3X3X2).isEmpty())

        for (entry in PatternCatalog.ALL) {
            val vr = StateValidator.validate(entry.targetState)
            assertTrue("Pattern ${entry.id} must pass StateValidator: ${vr.message}", vr.isValid)
            assertFalse("Pattern ${entry.id} must not be solved uniform state", entry.targetState.isUniformFaces())
            assertEquals(MoveNotation.parse(entry.formula), entry.moves)
        }
        println("[PASS] All 16 offline patterns generated procedurally and verified by StateValidator")
    }

    @Test
    fun testDirectSolve3x3And2x2AndVoidIncludingParityFallback() {
        val rng = Random(20261204)

        // 1. 3×3 全部 10 款花式：从随机打乱态直达
        for (pat in PatternCatalog.PATTERNS_3X3) {
            val startModel = PuzzleModel(PuzzleId.CUBE_3X3).apply {
                applyMoves(MoveNotation.makeScramble(PuzzleId.CUBE_3X3, rng, length = 18))
            }
            val startState = startModel.exportStandardState()
            val res = PatternDirectSolver.solveDirectToPattern(startState, pat)
            assertTrue("3x3 direct solve failed for ${pat.id}: ${res.errorMessage}", res.success)
            assertFalse("3x3 should use group-theory direct solver for ${pat.id}", res.usedFallback)
            startModel.applyMoves(res.moves)
            assertEquals(
                "3x3 final state mismatch for ${pat.id}",
                pat.targetState.toKociembaString(),
                startModel.exportStandardState().toKociembaString()
            )
        }

        // 2. 2×2 全部 3 款花式：从多次随机打乱态直达
        for (pat in PatternCatalog.PATTERNS_2X2) {
            repeat(8) { idx ->
                val startModel = PuzzleModel(PuzzleId.CUBE_2X2).apply {
                    applyMoves(MoveNotation.makeScramble(PuzzleId.CUBE_2X2, rng, length = 12))
                }
                val startState = startModel.exportStandardState()
                val res = PatternDirectSolver.solveDirectToPattern(startState, pat)
                assertTrue("2x2 direct solve failed for ${pat.id}#$idx: ${res.errorMessage}", res.success)
                startModel.applyMoves(res.moves)
                assertTrue(
                    "2x2 final state mismatch for ${pat.id}#$idx",
                    PatternDirectSolver.isMatchingTarget(startModel.exportStandardState(), pat.targetState)
                )
            }
        }

        // 3. Void 全部 3 款花式：既测试普通打乱态，也测试显式 Void 奇偶冲突态（验证无缝兜底与步序合并化简）
        val solvedVoid = PuzzleModel(PuzzleId.VOID_3X3).exportStandardState()
        val parityVoidBase = swapVoidTwoEdges(solvedVoid)
        assertTrue(StateValidator.validate(parityVoidBase).hasVoidParity)

        for (pat in PatternCatalog.PATTERNS_VOID) {
            // 普通打乱态
            val normalModel = PuzzleModel(PuzzleId.VOID_3X3).apply {
                applyMoves(MoveNotation.makeScramble(PuzzleId.VOID_3X3, rng, length = 16))
            }
            val resNormal = PatternDirectSolver.solveDirectToPattern(normalModel.exportStandardState(), pat)
            assertTrue("Void normal direct failed for ${pat.id}: ${resNormal.errorMessage}", resNormal.success)
            normalModel.applyMoves(resNormal.moves)
            assertTrue(
                "Void normal mismatch for ${pat.id}",
                PatternDirectSolver.isMatchingTarget(normalModel.exportStandardState(), pat.targetState)
            )

            // 奇偶冲突态（必须自动无缝兜底 + 合并化简并 100% 合法达成）
            val parityModel = PuzzleModel(PuzzleId.VOID_3X3).apply {
                assertTrue(loadFromStandardState(parityVoidBase))
                applyMoves(MoveNotation.makeScramble(PuzzleId.VOID_3X3, rng, length = 10))
            }
            val resParity = PatternDirectSolver.solveDirectToPattern(parityModel.exportStandardState(), pat)
            assertTrue("Void parity fallback failed for ${pat.id}: ${resParity.errorMessage}", resParity.success)
            parityModel.applyMoves(resParity.moves)
            assertTrue(
                "Void parity final mismatch for ${pat.id}",
                PatternDirectSolver.isMatchingTarget(parityModel.exportStandardState(), pat.targetState)
            )
        }

        // 4. 合并化简边界验证：R + R -> R2，R + R' 抵消，U R R' U -> U2
        assertEquals(
            listOf(Move(Face.R, 2)),
            PatternDirectSolver.simplifyFully(listOf(Move(Face.R, 1), Move(Face.R, 1)))
        )
        assertTrue(
            PatternDirectSolver.simplifyFully(listOf(Move(Face.R, 1), Move(Face.R, 3))).isEmpty()
        )
        assertEquals(
            listOf(Move(Face.U, 2)),
            PatternDirectSolver.simplifyFully(
                listOf(Move(Face.U, 1), Move(Face.R, 1), Move(Face.R, 3), Move(Face.U, 1))
            )
        )
        println("[PASS] Direct pattern solving verified across 3x3, 2x2, Void (normal + parity fallback) & full simplification")
    }

    @Test
    fun test3DRayPickingAndAntiReversalAcrossAllOrientations() {
        val viewport = StageViewport(
            appW = 1080f,
            appH = 2400f,
            stageLeft = 0f,
            stageTop = 180f,
            stageW = 1080f,
            stageH = 1600f,
            isFoldSplit = false,
            isFoldCenter = false
        )

        // 覆盖经典正面、倒置 180°、俯视、仰视、背面、左侧、任意斜角等 8 种旋转姿态
        val testQuats = listOf(
            "HOME" to Quat.HOME_Q,
            "UPSIDE_DOWN_180" to (Quat.fromAxisAngle(0f, 0f, 1f, PI.toFloat()) * Quat.HOME_Q).normalized(),
            "LOOK_FROM_BACK" to (Quat.fromAxisAngle(0f, 1f, 0f, 2.65f) * Quat.fromAxisAngle(1f, 0f, 0f, 0.35f)).normalized(),
            "LOOK_FROM_BOTTOM" to (Quat.fromAxisAngle(1f, 0f, 0f, -0.85f) * Quat.fromAxisAngle(0f, 1f, 0f, 0.55f)).normalized(),
            "LOOK_FROM_TOP" to (Quat.fromAxisAngle(1f, 0f, 0f, 1.15f) * Quat.fromAxisAngle(0f, 1f, 0f, -0.40f)).normalized(),
            "LOOK_FROM_LEFT" to (Quat.fromAxisAngle(0f, 1f, 0f, 1.10f) * Quat.fromAxisAngle(1f, 0f, 0f, 0.25f)).normalized(),
            "TILT_ARBITRARY_1" to (Quat.fromAxisAngle(1f, 1f, 0.5f, 1.72f)).normalized(),
            "TILT_ARBITRARY_2" to (Quat.fromAxisAngle(-0.4f, 0.9f, -0.7f, 2.31f)).normalized()
        )

        var verifiedSwipeCases = 0
        for (pid in listOf(PuzzleId.CUBE_3X3, PuzzleId.CUBE_2X2, PuzzleId.VOID_3X3)) {
            val model = PuzzleModel(pid)
            val maxG = pid.nx - 1
            val half = model.unit * 0.5f

            for ((qName, q) in testQuats) {
                val cam = StageCameraSnapshot.build(viewport, q)
                val rot = cam.rotCam

                // 枚举当前相机可见的所有外表面，并在外围角块中心发起射线拾取 + 4 个方向滑动防转反验证
                for (face in Face.STANDARD_ORDER) {
                    val nzCam = rot[2] * face.ax + rot[6] * face.ay + rot[10] * face.az
                    if (nzCam < 0.35f) continue // 仅测试清晰朝向相机的面

                    // 找该面上的一个角块
                    val corner = model.pieces.first { pc ->
                        val onFace = when (face) {
                            Face.R -> pc.gx == maxG
                            Face.L -> pc.gx == -maxG
                            Face.U -> pc.gy == maxG
                            Face.D -> pc.gy == -maxG
                            Face.F -> pc.gz == maxG
                            Face.B -> pc.gz == -maxG
                        }
                        onFace && kotlin.math.abs(pc.gx) == maxG && kotlin.math.abs(pc.gy) == maxG && kotlin.math.abs(pc.gz) == maxG
                    }

                    // 精确投影该角块外露面的中心点到屏幕
                    val faceCenterLocal = floatArrayOf(
                        corner.pos[0] + face.ax * half,
                        corner.pos[1] + face.ay * half,
                        corner.pos[2] + face.az * half
                    )
                    val screenPt = Mat4.project(cam.mvpWorld, faceCenterLocal, cam.appW, cam.appH)
                    val stageX = screenPt[0] - cam.stageLeft
                    val stageY = screenPt[1] - cam.stageTop

                    val hit = CubeLayerSwipePicker.pickCubieFace(stageX, stageY, cam, model)
                    assertNotNull("Expected hit on $pid $qName face=$face", hit)
                    assertEquals("Wrong face picked on $pid $qName", face, hit!!.hitFace)
                    assertEquals(corner.gx, hit.gx)
                    assertEquals(corner.gy, hit.gy)
                    assertEquals(corner.gz, hit.gz)

                    // 对屏幕 4 个方向（右、左、下、上）发起划动，验证解算出的 Move 施加微转动后的 2D 屏幕运动方向绝不与手指划动反向！
                    val screenSwipes = listOf(
                        60f to 0f,
                        -60f to 0f,
                        0f to 60f,
                        0f to -60f
                    )
                    for ((dx, dy) in screenSwipes) {
                        val resolved = CubeLayerSwipePicker.resolveSwipeMove(hit, cam, dx, dy)
                            ?: continue

                        // 1) 验证面外法线处切向速度 ω × N 在屏幕上的投影方向与手指划动严格同向（绝对防转反）
                        val faceHalfDist = pid.nx * 0.5f * model.unit
                        val faceMidPoint = floatArrayOf(
                            face.ax * faceHalfDist,
                            face.ay * faceHalfDist,
                            face.az * faceHalfDist
                        )
                        val smallAngle = if (resolved.targetRad > 0f) 0.08f else -0.08f
                        val movedFaceMid = Mat4.rotVec(faceMidPoint, resolved.move.face.axisFloat, smallAngle)
                        val p0 = Mat4.project(cam.mvpWorld, faceMidPoint, cam.appW, cam.appH)
                        val p1 = Mat4.project(cam.mvpWorld, movedFaceMid, cam.appW, cam.appH)
                        val mvx = p1[0] - p0[0]
                        val mvy = p1[1] - p0[1]
                        val mLen = hypot(mvx.toDouble(), mvy.toDouble()).toFloat()
                        val dLen = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                        val alignment = (mvx * dx + mvy * dy) / (mLen * dLen)

                        assertTrue(
                            "REVERSAL DETECTED! pid=$pid quat=$qName face=$face swipe=($dx,$dy) move=${resolved.move} alignment=$alignment",
                            alignment > 0.20f
                        )

                        // 2) 验证对称反方向划动 (-dx, -dy) 严格解算出精确逆步 move.inverse()
                        val revResolved = CubeLayerSwipePicker.resolveSwipeMove(hit, cam, -dx, -dy)
                        assertNotNull("Opposite swipe must resolve on $pid $qName face=$face", revResolved)
                        assertEquals(
                            "Opposite swipe must yield exact inverse move",
                            resolved.move.inverse(),
                            revResolved!!.move
                        )

                        // 3) 验证跟手屏幕正向向量 (screenForwardX, screenForwardY) 与实际面切向投影方向高度一致（点积 > 0.99）
                        val fwdAlign = (mvx * resolved.screenForwardX + mvy * resolved.screenForwardY) / mLen
                        assertTrue(
                            "screenForward misaligned with actual layer turn! pid=$pid quat=$qName face=$face fwdAlign=$fwdAlign",
                            fwdAlign > 0.95f
                        )
                        verifiedSwipeCases++
                    }
                }
            }
        }

        // 验证物理硬隔离边界：长方体必返回 null；Void 中心空洞返回 null；3×3 中心块划动返回 null（优雅转视角）
        val homeCam = StageCameraSnapshot.build(viewport, Quat.HOME_Q)
        for (cuboid in listOf(PuzzleId.CUBOID_2X2X3, PuzzleId.CUBOID_3X2X1, PuzzleId.CUBOID_3X3X2)) {
            val m = PuzzleModel(cuboid)
            val centerPt = Mat4.project(homeCam.mvpWorld, floatArrayOf(0f, 0f, m.unit), homeCam.appW, homeCam.appH)
            assertNull(
                "Cuboid $cuboid must return null from picker",
                CubeLayerSwipePicker.pickCubieFace(centerPt[0] - homeCam.stageLeft, centerPt[1] - homeCam.stageTop, homeCam, m)
            )
        }

        // Void 魔方正视 F 面中心镂空点：必须返回 null（不搓空气/内壁）
        val frontCam = StageCameraSnapshot.build(viewport, Quat.IDENTITY)
        val voidModel = PuzzleModel(PuzzleId.VOID_3X3)
        val voidCenterPt = Mat4.project(frontCam.mvpWorld, floatArrayOf(0f, 0f, 1.5f * voidModel.unit), frontCam.appW, frontCam.appH)
        assertNull(
            "Void center hole must not be picked as outer face",
            CubeLayerSwipePicker.pickCubieFace(voidCenterPt[0] - frontCam.stageLeft, voidCenterPt[1] - frontCam.stageTop, frontCam, voidModel)
        )

        // 3×3 正视 F 面中心块 (0, 0, +2)：命中 F 面中心，但划动无对应外层 Move 应返回 null 交还视角旋转
        val model3 = PuzzleModel(PuzzleId.CUBE_3X3)
        val center3Pt = Mat4.project(frontCam.mvpWorld, floatArrayOf(0f, 0f, 1.5f * model3.unit), frontCam.appW, frontCam.appH)
        val hitCenter3 = CubeLayerSwipePicker.pickCubieFace(center3Pt[0] - frontCam.stageLeft, center3Pt[1] - frontCam.stageTop, frontCam, model3)
        assertNotNull(hitCenter3)
        assertNull(CubeLayerSwipePicker.resolveSwipeMove(hitCenter3!!, frontCam, 80f, 0f))
        assertNull(CubeLayerSwipePicker.resolveSwipeMove(hitCenter3, frontCam, 0f, -80f))

        assertTrue("Expected > 200 anti-reversal swipe checks, got $verifiedSwipeCases", verifiedSwipeCases > 200)
        println("[PASS] 3D ray picking & anti-reversal vector projection verified across $verifiedSwipeCases orientation/swipe cases")
    }

    private fun swapVoidTwoEdges(state: StandardCubeState): StandardCubeState {
        // 交换 UF (U7, F1) 与 UR (U5, R1) 构成标准 Void 奇偶冲突态
        val map = state.faces.mapValues { it.value.toMutableList() }.toMutableMap()
        val u7 = map[Face.U]!![7]
        val f1 = map[Face.F]!![1]
        val u5 = map[Face.U]!![5]
        val r1 = map[Face.R]!![1]
        map[Face.U]!![7] = u5
        map[Face.F]!![1] = r1
        map[Face.U]!![5] = u7
        map[Face.R]!![1] = f1
        return StandardCubeState(state.puzzleId, map)
    }
}
