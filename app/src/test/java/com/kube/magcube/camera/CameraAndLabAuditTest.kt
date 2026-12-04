package com.kube.magcube.camera

import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.MoveNotation
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.PuzzleModel
import com.kube.magcube.core.model.StandardCubeState
import com.kube.magcube.core.model.StickerColor
import com.kube.magcube.core.solver.PuzzleSolver
import com.kube.magcube.core.solver.ValidationErrorType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.random.Random

/**
 * Round 2 专项单元测试：
 * 1. 抗 45% Logo 环带采样 + 局部高光剔除 + 超 60% 过曝告警
 * 2. PreviewView <-> RGBA_8888 坐标逆变换矩阵（0/90/180/270° 全角往返验证）
 * 3. 连续 4 帧稳帧连拍 + 翻面防连拍锁状态机
 * 4. CIE Lab L1→L4 全局终审（暖光偏移、红橙混淆 L2 守恒 + L3 物理纠偏、6 款魔方直通 Round 1 求解器）
 * 5. L4 失败人话诊断 + Top 2~4 低置信度双色快修建议
 * 6. 相邻已扫面物理防翻错边排锚点 3D 拓扑验证
 */
class CameraAndLabAuditTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun warmupTables() {
            val cacheFile = File(System.getProperty("java.io.tmpdir"), "kube_test_min2phase_v1.bin")
            PuzzleSolver.warmup3x3Tables(cacheFile)
        }
    }

    @Test
    fun testAntiLogoRingSamplingSkipsCenter45Percent() {
        // 断言所有环带采样点严格位于中间 45% 印刷区之外 (|u| > 0.225 || |v| > 0.225)
        assertTrue(CellPixelSampler.centerRingOffsets.size >= 40)
        for ((u, v) in CellPixelSampler.centerRingOffsets) {
            val insideLogo = abs(u) <= CellPixelSampler.LOGO_EXCLUSION_HALF_SIZE &&
                abs(v) <= CellPixelSampler.LOGO_EXCLUSION_HALF_SIZE
            assertFalse("Ring offset ($u, $v) fell inside 45% Logo region!", insideLogo)
        }

        // 构造 100×100 RGBA_8888 白色中心块，中间 45×45 印满高饱和彩色品牌 Logo（L*≈40，不会被黑缝滤波器滤除）
        val w = 100
        val h = 100
        val rgba = ByteArray(w * h * 4)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = (y * w + x) * 4
                val inLogo = x in 28..72 && y in 28..72 // 45% 中心区域
                if (inLogo) {
                    rgba[idx] = 25.toByte()
                    rgba[idx + 1] = 90.toByte()
                    rgba[idx + 2] = 210.toByte()
                } else {
                    // 白色外圈纯色注塑 (#F0F1EC)
                    rgba[idx] = 240.toByte()
                    rgba[idx + 1] = 241.toByte()
                    rgba[idx + 2] = 236.toByte()
                }
                rgba[idx + 3] = 255.toByte()
            }
        }

        val ringResult = CellPixelSampler.sampleFromRgbaArray(
            rgba = rgba,
            width = w,
            height = h,
            cx = 50f,
            cy = 50f,
            ux = 100f,
            uy = 0f,
            vx = 0f,
            vy = 100f,
            excludeCenterLogo = true
        )

        val expectedWhiteLab = ColorScience.rgbToLab(240, 241, 236)
        val de = ColorScience.deltaE2000(ringResult.lab, expectedWhiteLab)
        assertTrue("Anti-Logo ring sampling should accurately recover white (dE=$de)", de < 1.5)
        assertFalse(ringResult.isOverexposed)

        // 对比未避 Logo 的普通中心采样：必定被 Logo 严重拉黑
        val naiveResult = CellPixelSampler.sampleFromRgbaArray(
            rgba = rgba,
            width = w,
            height = h,
            cx = 50f,
            cy = 50f,
            ux = 100f,
            uy = 0f,
            vx = 0f,
            vy = 100f,
            excludeCenterLogo = false
        )
        assertTrue("Naive center sampling should be polluted by Logo", ColorScience.deltaE2000(naiveResult.lab, expectedWhiteLab) > 20.0)
    }

    @Test
    fun testSpecularOverexposureRejectionAndWarning() {
        val w = 100; val h = 100
        // 场景 A：红色块局部 30% 过曝反光（255,255,255） -> 自动剔除反光并恢复真实红色，不报严重过曝
        val rgbaPartial = ByteArray(w * h * 4)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = (y * w + x) * 4
                val isGlare = x < 42 && y < 48
                if (isGlare) {
                    rgbaPartial[idx] = 255.toByte(); rgbaPartial[idx + 1] = 255.toByte(); rgbaPartial[idx + 2] = 255.toByte()
                } else {
                    rgbaPartial[idx] = 217.toByte(); rgbaPartial[idx + 1] = 36.toByte(); rgbaPartial[idx + 2] = 40.toByte()
                }
                rgbaPartial[idx + 3] = 255.toByte()
            }
        }
        val resPartial = CellPixelSampler.sampleFromRgbaArray(
            rgba = rgbaPartial, width = w, height = h,
            cx = 50f, cy = 50f, ux = 100f, uy = 0f, vx = 0f, vy = 100f,
            excludeCenterLogo = false
        )
        val trueRedLab = ColorScience.rgbToLab(217, 36, 40)
        assertFalse(resPartial.isOverexposed)
        assertTrue(
            "Partial glare should be stripped cleanly, dE=${ColorScience.deltaE2000(resPartial.lab, trueRedLab)}",
            ColorScience.deltaE2000(resPartial.lab, trueRedLab) < 2.5
        )

        // 场景 B：75% 区域严重过曝 -> 必须触发 isOverexposed == true (>60%)
        val rgbaBlown = ByteArray(w * h * 4)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = (y * w + x) * 4
                val isGlare = y < 75
                if (isGlare) {
                    rgbaBlown[idx] = 255.toByte(); rgbaBlown[idx + 1] = 255.toByte(); rgbaBlown[idx + 2] = 255.toByte()
                } else {
                    rgbaBlown[idx] = 24.toByte(); rgbaBlown[idx + 1] = 189.toByte(); rgbaBlown[idx + 2] = 66.toByte()
                }
                rgbaBlown[idx + 3] = 255.toByte()
            }
        }
        val resBlown = CellPixelSampler.sampleFromRgbaArray(
            rgba = rgbaBlown, width = w, height = h,
            cx = 50f, cy = 50f, ux = 100f, uy = 0f, vx = 0f, vy = 100f,
            excludeCenterLogo = false
        )
        assertTrue("Overexposed ratio=${resBlown.overexposedRatio}", resBlown.overexposedRatio > 0.60f)
        assertTrue(resBlown.isOverexposed)
    }

    @Test
    fun testViewToImageCoordinateMappingAllRotations() {
        val rotations = intArrayOf(0, 90, 180, 270)
        val viewSizes = listOf(1080f to 1600f, 1800f to 1200f, 720f to 720f)
        for (rot in rotations) {
            for ((vw, vh) in viewSizes) {
                val vx = vw * 0.37f
                val vy = vh * 0.62f
                val (ix, iy) = ViewToImageMapper.mapViewPointToImage(vx, vy, vw, vh, 1280, 720, rot)
                val (backVx, backVy) = ViewToImageMapper.mapImagePointToView(ix, iy, vw, vh, 1280, 720, rot)
                assertEquals("rot=$rot vw=$vw X mismatch", vx, backVx, 0.05f)
                assertEquals("rot=$rot vw=$vw Y mismatch", vy, backVy, 0.05f)
            }
        }
    }

    @Test
    fun testSteadyFrameAutoCaptureAndFlipLock() {
        val tracker = SteadyFrameTracker(requiredSteadyFrames = 4)
        val red = ColorScience.hexToLab(StickerColor.R.defaultHex)
        val blue = ColorScience.hexToLab(StickerColor.B.defaultHex)

        fun makeFace(base: LabColor, jitter: Double, overexposed: Boolean = false): List<CellSampleResult?> =
            List(9) { i ->
                val lab = LabColor(base.l + jitter * ((i % 3) - 1), base.a + jitter, base.b - jitter)
                CellSampleResult(lab, ColorScience.labToRgbInt(lab), if (overexposed) 0.75f else 0f, overexposed, 49)
            }

        // 1. 过曝时不能自动触发锁定
        val ovOut = tracker.onFrame(makeFace(red, 0.1, overexposed = true))
        assertTrue(ovOut.hasOverexposedCell)
        assertFalse(ovOut.triggeredLock)

        // 2. 连续 4 帧稳帧触发自动锁定
        assertFalse(tracker.onFrame(makeFace(red, 0.2)).triggeredLock)
        assertFalse(tracker.onFrame(makeFace(red, 0.5)).triggeredLock)
        assertFalse(tracker.onFrame(makeFace(red, 0.3)).triggeredLock)
        val lockOut = tracker.onFrame(makeFace(red, 0.4))
        assertTrue("4th steady frame must trigger auto-lock", lockOut.triggeredLock)
        assertEquals(SteadyLockPhase.JUST_LOCKED, lockOut.phase)

        // 3. 翻面防连拍锁：继续喂相同红色画面 10 帧，绝不重复触发！
        repeat(10) {
            val out = tracker.onFrame(makeFace(red, 0.3))
            assertFalse("Flip-lock must prevent duplicate capture on same face", out.triggeredLock)
            assertEquals(SteadyLockPhase.WAITING_FOR_FLIP, out.phase)
        }

        // 4. 翻到蓝色新面：2 帧变化解锁 + 再稳住 3 帧（总第 4 帧）锁定第二面
        assertFalse(tracker.onFrame(makeFace(blue, 0.2)).triggeredLock) // change streak 1
        assertFalse(tracker.onFrame(makeFace(blue, 0.3)).triggeredLock) // change streak 2 -> unlock & steady=1
        assertFalse(tracker.onFrame(makeFace(blue, 0.2)).triggeredLock) // steady=2
        assertFalse(tracker.onFrame(makeFace(blue, 0.4)).triggeredLock) // steady=3
        val secondLock = tracker.onFrame(makeFace(blue, 0.3)) // steady=4 -> lock!
        assertTrue("Should auto-lock second face after flipping and stabilizing", secondLock.triggeredLock)
    }

    @Test
    fun testLabL1ToL4WarmLightAndL3PhysicalRepair3x3() {
        val rng = Random(20261204)
        // 模拟真实暖黄室内灯色偏（全体 Lab 整体偏暖：L-3, a+5, b+14）
        fun simulateWarmSample(color: StickerColor, noiseScale: Double = 2.2): CellSampleResult {
            val base = ColorScience.hexToLab(color.defaultHex)
            val warm = LabColor(
                l = (base.l - 3.0 + (rng.nextDouble() - 0.5) * noiseScale).coerceIn(5.0, 99.0),
                a = base.a + 5.0 + (rng.nextDouble() - 0.5) * noiseScale,
                b = base.b + 14.0 + (rng.nextDouble() - 0.5) * noiseScale
            )
            return CellSampleResult(warm, ColorScience.labToRgbInt(warm), 0f, false, 49)
        }

        val model = PuzzleModel(PuzzleId.CUBE_3X3)
        model.applyMoves(MoveNotation.makeScramble(PuzzleId.CUBE_3X3, rng, length = 22))
        val truth = model.exportStandardState()

        val rawSamples = LinkedHashMap<Face, MutableList<CellSampleResult?>>()
        var redEdgeCell: Pair<Face, Int>? = null
        var orangeEdgeCell: Pair<Face, Int>? = null

        for (face in Face.STANDARD_ORDER) {
            val list = truth.faces[face]!!
            val sList = MutableList<CellSampleResult?>(9) { idx ->
                val c = list[idx]!!
                if (idx in listOf(1, 3, 5, 7)) {
                    if (c == StickerColor.R && redEdgeCell == null) redEdgeCell = face to idx
                    if (c == StickerColor.O && orangeEdgeCell == null) orangeEdgeCell = face to idx
                }
                simulateWarmSample(c)
            }
            rawSamples[face] = sList
        }

        // 故意在一条红棱和一条橙棱上制造极端红/橙边界混淆（使单纯 L2 匈牙利把这两个格判反！）
        assertNotNull(redEdgeCell)
        assertNotNull(orangeEdgeCell)
        val rLab = ColorScience.hexToLab(StickerColor.R.defaultHex)
        val oLab = ColorScience.hexToLab(StickerColor.O.defaultHex)
        // 把真实红格调到略偏橙，把真实橙格调到略偏红（处于红橙中间模糊带）
        val midRedBiasToOrange = LabColor(
            l = rLab.l * 0.44 + oLab.l * 0.56 - 3.0,
            a = rLab.a * 0.44 + oLab.a * 0.56 + 5.0,
            b = rLab.b * 0.44 + oLab.b * 0.56 + 14.0
        )
        val midOrangeBiasToRed = LabColor(
            l = rLab.l * 0.56 + oLab.l * 0.44 - 3.0,
            a = rLab.a * 0.56 + oLab.a * 0.44 + 5.0,
            b = rLab.b * 0.56 + oLab.b * 0.44 + 14.0
        )
        rawSamples[redEdgeCell!!.first]!![redEdgeCell!!.second] =
            CellSampleResult(midRedBiasToOrange, ColorScience.labToRgbInt(midRedBiasToOrange), 0.18f, false, 49)
        rawSamples[orangeEdgeCell!!.first]!![orangeEdgeCell!!.second] =
            CellSampleResult(midOrangeBiasToRed, ColorScience.labToRgbInt(midOrangeBiasToRed), 0.18f, false, 49)

        val audit = LabColorResolver.auditScannedCube(
            puzzleId = PuzzleId.CUBE_3X3,
            rawSamples = rawSamples
        )

        assertTrue("L1->L4 audit should auto-repair ambiguous R/O edge swap: ${audit.diagnosis?.summary}", audit.passed)
        assertEquals(truth, audit.resolvedState)

        // 直接送入 Round 1 求解器并验证回放 100% 复原
        val solveRes = PuzzleSolver.solve(audit.resolvedState)
        assertTrue("Solver must solve audited state: ${solveRes.errorMessage}", solveRes.success)
        val checkModel = PuzzleModel(PuzzleId.CUBE_3X3)
        assertTrue(checkModel.loadFromStandardState(audit.resolvedState))
        checkModel.applyMoves(solveRes.moves)
        assertTrue("Replayed model must be 100% solved", checkModel.isSolvedExact())
    }

    @Test
    fun testAllSixPuzzlesKMeansAndL1ToL4SolvePipeline() {
        val rng = Random(20269999)
        for (pid in PuzzleId.entries) {
            val model = PuzzleModel(pid)
            model.applyMoves(MoveNotation.makeScramble(pid, rng, length = 14))
            val truth = model.exportStandardState()

            // 模拟带暖光色温偏移（a+4, b+10）与实拍噪点的扫描样本
            val rawSamples = LinkedHashMap<Face, List<CellSampleResult?>>()
            for (face in Face.STANDARD_ORDER) {
                val (rows, cols) = pid.faceDims(face)
                val faceList = truth.faces[face]!!
                rawSamples[face] = List(rows * cols) { idx ->
                    val r = idx / cols; val c = idx % cols
                    if (LabColorResolver.isVoidCenter(pid, r, c)) {
                        null
                    } else {
                        val base = ColorScience.hexToLab(faceList[idx]!!.defaultHex)
                        val noisy = LabColor(
                            l = (base.l - 2.0 + (rng.nextDouble() - 0.5) * 3.0).coerceIn(5.0, 99.0),
                            a = base.a + 4.0 + (rng.nextDouble() - 0.5) * 3.0,
                            b = base.b + 10.0 + (rng.nextDouble() - 0.5) * 3.0
                        )
                        CellSampleResult(noisy, ColorScience.labToRgbInt(noisy), 0f, false, 49)
                    }
                }
            }

            val audit = LabColorResolver.auditScannedCube(pid, rawSamples)
            assertTrue("[$pid] L1->L4 failed: ${audit.diagnosis?.summary}", audit.passed)

            val solveRes = PuzzleSolver.solve(audit.resolvedState)
            assertTrue("[$pid] Solver failed: ${solveRes.errorMessage}", solveRes.success)

            val verifyModel = PuzzleModel(pid)
            assertTrue("[$pid] loadFromStandardState failed", verifyModel.loadFromStandardState(audit.resolvedState))
            verifyModel.applyMoves(solveRes.moves)
            assertTrue("[$pid] Replayed model not solved!", verifyModel.isSolved())
        }
    }

    @Test
    fun testHumanDiagnosisAndTopKSuggestionsOnPhysicalErrors() {
        // 1. 缺色 / 多色诊断
        val baseState = PuzzleModel(PuzzleId.CUBE_3X3).exportStandardState()
        val badCountFaces = baseState.faces.mapValues { it.value.toMutableList() }.toMutableMap()
        badCountFaces[Face.F]!![0] = StickerColor.R // 绿少 1，红多 1
        val countAudit = LabColorResolver.auditManualState(StandardCubeState(PuzzleId.CUBE_3X3, badCountFaces))
        assertFalse(countAudit.passed)
        assertEquals(ValidationErrorType.COLOR_COUNT_MISMATCH, countAudit.diagnosis?.errorType)
        assertTrue(countAudit.diagnosis!!.suspiciousCells.size in 1..4)
        for (fix in countAudit.diagnosis!!.suspiciousCells) {
            assertEquals(2, fix.candidateColors.size)
        }

        // 2. 单棱装反诊断（翻转 UF 棱）
        val flipEdgeFaces = baseState.faces.mapValues { it.value.toMutableList() }.toMutableMap()
        flipEdgeFaces[Face.U]!![7] = StickerColor.G
        flipEdgeFaces[Face.F]!![1] = StickerColor.W
        val flipAudit = LabColorResolver.auditManualState(StandardCubeState(PuzzleId.CUBE_3X3, flipEdgeFaces))
        assertFalse(flipAudit.passed)
        assertEquals(ValidationErrorType.EDGE_ORIENTATION_ERROR, flipAudit.diagnosis?.errorType)
        assertTrue(flipAudit.diagnosis!!.title.contains("单棱"))
        assertTrue(flipAudit.diagnosis!!.suspiciousCells.isNotEmpty())
        assertEquals(2, flipAudit.diagnosis!!.suspiciousCells.first().candidateColors.size)

        // 3. 单角掰转诊断（原地顺时针掰转 URF 角）
        val twistFaces = baseState.faces.mapValues { it.value.toMutableList() }.toMutableMap()
        twistFaces[Face.U]!![8] = StickerColor.G
        twistFaces[Face.R]!![0] = StickerColor.W
        twistFaces[Face.F]!![2] = StickerColor.R
        val twistAudit = LabColorResolver.auditManualState(StandardCubeState(PuzzleId.CUBE_3X3, twistFaces))
        assertFalse(twistAudit.passed)
        assertEquals(ValidationErrorType.CORNER_ORIENTATION_ERROR, twistAudit.diagnosis?.errorType)
        assertTrue(twistAudit.diagnosis!!.title.contains("单角"))
    }

    @Test
    fun testEdgeAnchorTopologyMatchesReal3DAdjacency() {
        val rng = Random(20267777)
        for (pid in listOf(PuzzleId.CUBE_3X3, PuzzleId.CUBOID_2X2X3, PuzzleId.CUBOID_3X2X1)) {
            val model = PuzzleModel(pid)
            model.applyMoves(MoveNotation.makeScramble(pid, rng, length = 12))
            val state = model.exportStandardState()
            val allScanned = Face.STANDARD_ORDER.toSet()

            // 验证扫 R 时左沿锚点 == F 的最右一列
            val anchorsR = ScanRouteGuide.computeEdgeAnchors(pid, Face.R, state.faces, allScanned)
            val (rF, cF) = pid.faceDims(Face.F)
            val expectedLeftR = (0 until rF).map { r -> state.get(Face.F, r, cF - 1) }
            assertEquals("[$pid] R left anchor must match F right column", expectedLeftR, anchorsR.left)

            // 验证扫 U 时下沿锚点 == F 的最顶一行
            val anchorsU = ScanRouteGuide.computeEdgeAnchors(pid, Face.U, state.faces, allScanned)
            val expectedBottomU = (0 until cF).map { c -> state.get(Face.F, 0, c) }
            assertEquals("[$pid] U bottom anchor must match F top row", expectedBottomU, anchorsU.bottom)

            // 验证扫 D 时上沿锚点 == F 的最底一行
            val anchorsD = ScanRouteGuide.computeEdgeAnchors(pid, Face.D, state.faces, allScanned)
            val expectedTopD = (0 until cF).map { c -> state.get(Face.F, rF - 1, c) }
            assertEquals("[$pid] D top anchor must match F bottom row", expectedTopD, anchorsD.top)
        }
    }
}
