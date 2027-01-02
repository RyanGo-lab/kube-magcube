package com.kube.magcube.camera

import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.IntOrtho
import com.kube.magcube.core.model.MoveNotation
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.PuzzleModel
import com.kube.magcube.core.model.StandardCubeState
import com.kube.magcube.core.model.StickerColor
import com.kube.magcube.core.solver.PuzzleSolver
import com.kube.magcube.core.solver.StateValidator
import com.kube.magcube.render.InputCubeGLRenderer
import com.kube.magcube.ui.BeginnerSpeed
import com.kube.magcube.ui.EffectiveMotionTiming
import com.kube.magcube.ui.PlaySpeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random

/**
 * Round 2 端侧 TFLite 检测引擎 + 5 大硬伤根治 + 红橙黄光学色度重构专项单元测试：
 * - 测试 A：三维旋转闭环真值测试（F→左转90°R→左转90°B→左转90°L→下翻90°U→上翻180°D 还原映射 100% 逐格一致 + 中心去重拦截）
 * - 测试 B：红橙自动自愈 Auto-Heal 测试（1 对与 2 对红/橙颠倒导致重块报错，< 50ms 自动纠回 100% 原始真状态）
 * - 测试 C：冷光阴影白块测试（RGB(135,148,168) 与 RGB(238,242,248) 100% 判白而非蓝）
 * - 测试 D：荧光黄 vs 亮橘橙 vs 偏暗正橙 vs 鲜红 vs 冷光高光白强对比测试
 * - 测试 E：同面活体中心纠偏测试（暖黄台灯 b*+18 色偏下，真黄中心接管活体锚点后亮橘橙 100% 判橙不漂黄）
 * - 测试 F：sRGB→XYZ→CIE Lab 标准 D65 理论值校验 + RGBA_8888 字节序防 R/B 颠倒校验
 * - 以及 Letterbox 正逆映射、[1,2100,5] 几何过滤、3 帧锁 + 650ms 迟滞防抖、正方形裁切 + 12% 内缩与环带去 Logo 测试
 */
class CubeDetectorAndRound2Test {

    companion object {
        @JvmStatic
        @BeforeClass
        fun warmupTables() {
            val cacheFile = File(System.getProperty("java.io.tmpdir"), "kube_test_min2phase_v1.bin")
            PuzzleSolver.warmup3x3Tables(cacheFile)
        }
    }

    /**
     * 测试 A（新扫描序列 U→F→R→B→L→D 闭环真值测试）：
     * 构造一颗已知打乱态 3×3 魔方，严格按「顶面 U 起步 → 向上翻90°(F) → 左转90°(R) → 左转90°(B) → 左转90°(L) → 向上翻90°(D)」
     * 生成 6 张模拟相机视角图并经统一姿态矩阵还原映射回标准 Kociemba 串，
     * 断言 54 格 100% 逐格一致（重点校验第 6 面 D 无 90° 朝向错位）、6 中心互不重复，且中心去重防呆生效。
     */
    @Test
    fun testA_3DRotationSequenceClosedLoopTruthAndDuplicateCenterGuard() {
        val rng = Random(20261205)
        val truthModel = PuzzleModel(PuzzleId.CUBE_3X3)
        truthModel.applyMoves(MoveNotation.makeScramble(PuzzleId.CUBE_3X3, rng, length = 25))
        val truthState = truthModel.exportStandardState()

        val rotXDown90 = IntOrtho.faceRotationMat(Face.R, 3)  // 初始把顶面 U 面向镜头 (+Z)
        val rotXUp90 = IntOrtho.faceRotationMat(Face.R, 1)    // 手中魔方往上翻 90°（U→F 与 L→D）
        val rotYLeft90 = IntOrtho.faceRotationMat(Face.U, 1)  // 手中魔方水平向左转 90°（F→R→B→L）

        fun rotateWholeModel(model: PuzzleModel, rot: IntArray) {
            for (pc in model.pieces) {
                val np = IntOrtho.mulVec(rot, pc.gx, pc.gy, pc.gz)
                pc.gx = np[0]; pc.gy = np[1]; pc.gz = np[2]
                pc.rotMat = IntOrtho.mulMat(rot, pc.rotMat)
            }
        }

        fun captureCamera3x3Front(model: PuzzleModel): List<StickerColor?> {
            val out = ArrayList<StickerColor?>(9)
            for (camR in 0 until 3) {
                val gy = 2 - 2 * camR
                for (camC in 0 until 3) {
                    val gx = -2 + 2 * camC
                    val pc = model.pieces.first { it.gx == gx && it.gy == gy && it.gz == 2 }
                    out.add(pc.worldColor(0, 0, 1))
                }
            }
            return out
        }

        val physicalCube = truthModel.copy()
        val reconstructedFaces = LinkedHashMap<Face, List<StickerColor?>>(6)
        val seenCenters = HashSet<StickerColor>(6)
        var lastCameraDGrid: List<StickerColor?> = emptyList()

        // 严格顺序：U → F → R → B → L → D（每步仅 90°）
        assertEquals(listOf(Face.U, Face.F, Face.R, Face.B, Face.L, Face.D), ScanRouteGuide.ROUTE_ORDER)
        val stepRotations = listOf(
            rotXDown90, // Step 1: 顶面 U 面向镜头
            rotXUp90,   // Step 2: 往上翻 90° -> F
            rotYLeft90, // Step 3: 往左转 90° -> R
            rotYLeft90, // Step 4: 往左转 90° -> B
            rotYLeft90, // Step 5: 往左转 90° -> L
            rotXUp90    // Step 6: 往上翻 90° -> D（上邻L, 右邻F, 下邻R, 左邻B）
        )

        for (stepIdx in ScanRouteGuide.ROUTE_ORDER.indices) {
            rotateWholeModel(physicalCube, stepRotations[stepIdx])
            val expectedFace = ScanRouteGuide.ROUTE_ORDER[stepIdx]
            val cameraImg = captureCamera3x3Front(physicalCube)
            if (expectedFace == Face.D) lastCameraDGrid = cameraImg
            val mappedStd = ScanRouteGuide.mapCameraGridToStandardFaceList(PuzzleId.CUBE_3X3, expectedFace, cameraImg)
            reconstructedFaces[expectedFace] = mappedStd
            seenCenters.add(mappedStd[4]!!)
        }

        assertEquals("All 6 centers must be distinct", 6, seenCenters.size)
        val rebuiltState = StandardCubeState(PuzzleId.CUBE_3X3, reconstructedFaces)
        assertEquals("Reconstructed Kociemba string must 100% match truth", truthState.toKociembaString(), rebuiltState.toKociembaString())
        assertEquals("Reconstructed 54 stickers must 100% match truth cell-by-cell", truthState, rebuiltState)

        // 校验第 6 面刚体坐标系重映射（测试 B 核心验证）：重映射后新正面 F == 第 6 步相机看到的 D 面正立画面！
        val remapped = ScanRouteGuide.remapStateLastFaceAsFront(rebuiltState)
        assertEquals("Remapped main-stage front F must equal 6th-face upright camera view", lastCameraDGrid, remapped.faces[Face.F])
        assertTrue("Remapped state must pass StateValidator", StateValidator.validate(remapped).isValid)

        val solveRemapped = PuzzleSolver.solve(remapped)
        assertTrue("min2phase must solve remapped state: ${solveRemapped.errorMessage}", solveRemapped.success)
        val verifyRemapped = PuzzleModel(PuzzleId.CUBE_3X3)
        assertTrue(verifyRemapped.loadFromStandardState(remapped))
        verifyRemapped.applyMoves(solveRemapped.moves)
        assertTrue("Applying solution to remapped state must yield 6 uniform solved faces", verifyRemapped.isSolved())

        // 同时验证 2×2 与 Void 执行第 6 面重映射后同样 100% 合法可解
        for (symPid in listOf(PuzzleId.CUBE_2X2, PuzzleId.VOID_3X3)) {
            val m = PuzzleModel(symPid)
            m.applyMoves(MoveNotation.makeScramble(symPid, rng, length = 12))
            val rem = ScanRouteGuide.remapStateLastFaceAsFront(m.exportStandardState())
            assertTrue("[$symPid] Remapped state must be valid", StateValidator.validate(rem).isValid)
            val sol = PuzzleSolver.solve(rem)
            assertTrue("[$symPid] Remapped state must be solvable: ${sol.errorMessage}", sol.success)
            val chk = PuzzleModel(symPid)
            assertTrue(chk.loadFromStandardState(rem))
            chk.applyMoves(sol.moves)
            assertTrue("[$symPid] Replayed remapped model must be solved", chk.isSolved())
        }


    }

    /**
     * 测试 C（新手模式三档速度参数映射 + 原有慢速同步放慢校验）：
     * 验证新手模式 高/中/低 三档与原有慢速对 90°、180° 双转及镜头/翻面旋转时长的映射 100% 精确。
     */
    @Test
    fun testBeginnerModeThreeTierTimingAndCameraSync() {
        val high = EffectiveMotionTiming.resolve(beginnerMode = true, beginnerSpeed = BeginnerSpeed.HIGH, playSpeed = PlaySpeed.FAST)
        assertEquals(750f, high.moveDurationMs(1), 1e-3f)
        assertEquals(750f, high.moveDurationMs(3), 1e-3f)
        assertEquals(1300f, high.moveDurationMs(2), 1e-3f)
        assertEquals(750f, high.cameraRotMs, 1e-3f)

        val med = EffectiveMotionTiming.resolve(beginnerMode = true, beginnerSpeed = BeginnerSpeed.MEDIUM, playSpeed = PlaySpeed.FAST)
        assertEquals(1050f, med.moveDurationMs(1), 1e-3f)
        assertEquals(1750f, med.moveDurationMs(2), 1e-3f)
        assertEquals(1050f, med.cameraRotMs, 1e-3f)

        val low = EffectiveMotionTiming.resolve(beginnerMode = true, beginnerSpeed = BeginnerSpeed.LOW, playSpeed = PlaySpeed.FAST)
        assertEquals(1400f, low.moveDurationMs(1), 1e-3f)
        assertEquals(2300f, low.moveDurationMs(2), 1e-3f)
        assertEquals(1400f, low.cameraRotMs, 1e-3f)

        // 原有慢速（未开启新手模式）同步放慢：90° = 720ms, 180° = 1300ms, 镜头 = 720ms
        val normalSlow = EffectiveMotionTiming.resolve(beginnerMode = false, beginnerSpeed = BeginnerSpeed.LOW, playSpeed = PlaySpeed.SLOW)
        assertEquals(720f, normalSlow.moveDurationMs(1), 1e-3f)
        assertEquals(1300f, normalSlow.moveDurationMs(2), 1e-3f)
        assertEquals(720f, normalSlow.cameraRotMs, 1e-3f)
    }

    /**
     * 测试 B（红橙自动自愈 Auto-Heal 测试）：
     * 在合法打乱态的模拟 Lab 数据中，人为制造 1 对与 2 对红/橙色块识别颠倒（导致重块报错），
     * 断言 Auto-Heal 算法在 < 50ms 内自动纠回 100% 正确的原始魔方状态并通过求解器验证！
     */
    @Test
    fun testB_AutoHealRepairsOneAndTwoSwappedRedOrangePairsUnder50ms() {
        val rng = Random(20261206)
        val palette = ColorScience.stickerlessReferenceLabPalette()
        val rProto = palette[StickerColor.R]!!
        val oProto = palette[StickerColor.O]!!

        // 验证 1 对与 2 对红/橙边界互换均在 50ms 内无感自愈
        for (swapPairs in listOf(1, 2)) {
            val model = PuzzleModel(PuzzleId.CUBE_3X3)
            model.applyMoves(MoveNotation.makeScramble(PuzzleId.CUBE_3X3, rng, length = 20))
            val truth = model.exportStandardState()

            val redCells = ArrayList<Pair<Face, Int>>()
            val orangeCells = ArrayList<Pair<Face, Int>>()
            val rawSamples = LinkedHashMap<Face, MutableList<CellSampleResult?>>()

            for (face in Face.STANDARD_ORDER) {
                val list = truth.faces[face]!!
                val sList = MutableList<CellSampleResult?>(9) { idx ->
                    val col = list[idx]!!
                    if (idx != 4) {
                        if (col == StickerColor.R) redCells.add(face to idx)
                        if (col == StickerColor.O) orangeCells.add(face to idx)
                    }
                    val p = palette[col]!!
                    val jitter = LabColor(
                        p.l + (rng.nextDouble() - 0.5) * 2.0,
                        p.a + (rng.nextDouble() - 0.5) * 2.0,
                        p.b + (rng.nextDouble() - 0.5) * 2.0
                    )
                    CellSampleResult(jitter, ColorScience.labToRgbInt(jitter), 0f, false, 49)
                }
                rawSamples[face] = sList
            }

            // 人为制造 swapPairs 对红/橙高度模糊且偏向反色的样本（让纯阶段 1 匈牙利把它们判反，触发重块/奇偶错误）
            val rBiasToO = LabColor(
                rProto.l * 0.44 + oProto.l * 0.56,
                rProto.a * 0.44 + oProto.a * 0.56,
                rProto.b * 0.44 + oProto.b * 0.56
            )
            val oBiasToR = LabColor(
                rProto.l * 0.56 + oProto.l * 0.44,
                rProto.a * 0.56 + oProto.a * 0.44,
                rProto.b * 0.56 + oProto.b * 0.44
            )
            for (k in 0 until swapPairs) {
                val rc = redCells[k]
                val oc = orangeCells[k]
                rawSamples[rc.first]!![rc.second] = CellSampleResult(rBiasToO, ColorScience.labToRgbInt(rBiasToO), 0.1f, false, 49)
                rawSamples[oc.first]!![oc.second] = CellSampleResult(oBiasToR, ColorScience.labToRgbInt(oBiasToR), 0.1f, false, 49)
            }

            val t0 = System.nanoTime()
            val audit = LabColorResolver.auditScannedCube(PuzzleId.CUBE_3X3, rawSamples, palette)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0

            assertTrue("Auto-Heal ($swapPairs pairs) must succeed: ${audit.diagnosis?.summary}", audit.passed)
            assertEquals("Auto-Heal ($swapPairs pairs) must recover exact original state", truth, audit.resolvedState)
            assertTrue("Auto-Heal ($swapPairs pairs) took ${elapsedMs}ms, expected < 50ms", elapsedMs < 50.0)
        }
    }

    /**
     * 测试 C（冷光阴影白块测试）：
     * 输入冷偏蓝暗白样本 RGB(135, 148, 168) 与冷光高光白 RGB(238, 242, 248)，断言 100% 判为白色而非蓝色。
     */
    @Test
    fun testC_CoolShadowWhiteClassifiedAsWhiteNotBlue() {
        val palette = ColorScience.stickerlessReferenceLabPalette()
        val coolShadowWhite = ColorScience.rgbToLab(135, 148, 168)
        assertEquals(
            "Cool shadow white RGB(135,148,168) must be classified as WHITE",
            StickerColor.W,
            LabColorResolver.classifyPreviewColor(coolShadowWhite, palette)
        )

        val coolHighlightWhite = ColorScience.rgbToLab(238, 242, 248)
        assertEquals(
            "Cool highlight white RGB(238,242,248) must be classified as WHITE",
            StickerColor.W,
            LabColorResolver.classifyPreviewColor(coolHighlightWhite, palette)
        )

        // 对照：真正魔方蓝色绝不能被误判为白色
        val realBlue = ColorScience.rgbToLab(24, 92, 212)
        assertEquals(StickerColor.B, LabColorResolver.classifyPreviewColor(realBlue, palette))
    }

    /**
     * 测试 D（荧光黄 vs 亮橘橙 vs 偏暗正橙 vs 鲜红 vs 冷光高光白强对比测试）：
     * 直接采用实拍典型 RGB 值，断言 100% 零混淆区分黄、橙、红、白（亮橘橙绝对不能被判为黄）。
     */
    @Test
    fun testD_FluorescentYellowVsBrightOrangeVsRedVsCoolWhite() {
        val palette = ColorScience.stickerlessReferenceLabPalette()

        val fluoYellow = ColorScience.rgbToLab(248, 246, 130)
        val brightOrange = ColorScience.rgbToLab(252, 168, 22)
        val darkOrange = ColorScience.rgbToLab(240, 120, 18)
        val vividRed = ColorScience.rgbToLab(215, 32, 30)
        val coolWhite = ColorScience.rgbToLab(238, 242, 248)

        assertEquals("RGB(248,246,130) must be YELLOW", StickerColor.Y, LabColorResolver.classifyPreviewColor(fluoYellow, palette))
        assertEquals("RGB(252,168,22) bright orange must be ORANGE, never YELLOW", StickerColor.O, LabColorResolver.classifyPreviewColor(brightOrange, palette))
        assertEquals("RGB(240,120,18) orange must be ORANGE", StickerColor.O, LabColorResolver.classifyPreviewColor(darkOrange, palette))
        assertEquals("RGB(215,32,30) vivid red must be RED", StickerColor.R, LabColorResolver.classifyPreviewColor(vividRed, palette))
        assertEquals("RGB(238,242,248) cool white must be WHITE", StickerColor.W, LabColorResolver.classifyPreviewColor(coolWhite, palette))
    }

    /**
     * 测试 E（同面活体中心纠偏测试）：
     * 模拟暖黄台灯整体色偏（整面色块 b* 整体偏移 +18），断言在注入当前面真黄中心块作为活体锚点后，
     * 同面亮橘橙仍 100% 正确识别为橙色，不再漂黄！
     */
    @Test
    fun testE_WarmLampSameFaceLiveYellowCenterPreventsOrangeDriftToYellow() {
        val basePalette = ColorScience.stickerlessReferenceLabPalette()
        fun shiftWarm(r: Int, g: Int, b: Int): CellSampleResult {
            val base = ColorScience.rgbToLab(r, g, b)
            val shifted = LabColor(base.l, base.a, base.b + 18.0)
            return CellSampleResult(shifted, ColorScience.labToRgbInt(shifted), 0f, false, 49)
        }

        // 构造一面：中心(4)是暖光下的真荧光黄，周围含亮橘橙(0,1)、偏暗正橙(2)、鲜红(3)、荧光黄(5,6)、绿(7)、蓝(8)
        val faceSamples: List<CellSampleResult?> = listOf(
            shiftWarm(252, 168, 22), // 0: 受光亮橘橙
            shiftWarm(250, 155, 25), // 1: 亮橘橙
            shiftWarm(240, 120, 18), // 2: 偏暗正橙
            shiftWarm(215, 32, 30),  // 3: 鲜红
            shiftWarm(248, 246, 130),// 4: 真黄中心块（活体锚点）
            shiftWarm(246, 242, 125),// 5: 荧光黄
            shiftWarm(242, 238, 118),// 6: 荧光黄
            shiftWarm(28, 185, 70),  // 7: 绿
            shiftWarm(22, 88, 210)   // 8: 蓝
        )

        val classified = LabColorResolver.classifyFaceWithLiveCenter(
            puzzleId = PuzzleId.CUBE_3X3,
            face = Face.D,
            standardOrderedSamples = faceSamples,
            baseLivePalette = basePalette
        )

        assertEquals(StickerColor.O, classified[0])
        assertEquals(StickerColor.O, classified[1])
        assertEquals(StickerColor.O, classified[2])
        assertEquals(StickerColor.R, classified[3])
        assertEquals(StickerColor.Y, classified[4])
        assertEquals(StickerColor.Y, classified[5])
        assertEquals(StickerColor.Y, classified[6])
        assertEquals(StickerColor.G, classified[7])
        assertEquals(StickerColor.B, classified[8])
    }

    /**
     * 测试 F（防盲调自检：D65 sRGB→XYZ→CIE Lab 标准公式 + RGBA_8888 字节序校验）：
     * 校验 RGB(255,0,0)、RGB(255,165,0)、RGB(255,255,0) 的标准 D65 Lab 精确值，
     * 并确认 CellPixelSampler 从 RGBA_8888 ByteBuffer 按 [R, G, B, A] 解包无 R/B 通道颠倒。
     */
    @Test
    fun testF_StandardD65LabFormulaAndRgba8888ByteOrder() {
        val red = ColorScience.rgbToLab(255, 0, 0)
        assertEquals(53.23, red.l, 0.15)
        assertEquals(80.11, red.a, 0.15)
        assertEquals(67.22, red.b, 0.15)

        val orange = ColorScience.rgbToLab(255, 165, 0)
        assertEquals(74.94, orange.l, 0.15)
        assertEquals(23.93, orange.a, 0.15)
        assertEquals(78.95, orange.b, 0.15)

        val yellow = ColorScience.rgbToLab(255, 255, 0)
        assertEquals(97.14, yellow.l, 0.15)
        assertEquals(-21.56, yellow.a, 0.15)
        assertEquals(94.48, yellow.b, 0.15)

        // 构造纯橙 RGBA_8888 缓冲区 (R=240, G=120, B=18, A=255)，若 R/B 颠倒则会变成青蓝色 (a*<0, b*<0)
        val w = 40; val h = 40
        val buf = ByteBuffer.allocateDirect(w * h * 4)
        for (i in 0 until w * h) {
            buf.put(240.toByte()) // R
            buf.put(120.toByte()) // G
            buf.put(18.toByte())  // B
            buf.put(255.toByte()) // A
        }
        buf.rewind()
        val sampled = CellPixelSampler.sampleFromRgbaBuffer(
            buffer = buf, width = w, height = h, rowStride = w * 4, pixelStride = 4,
            cx = 20f, cy = 20f, ux = 40f, uy = 0f, vx = 0f, vy = 40f, excludeCenterLogo = false
        )
        val expectedOrange = ColorScience.rgbToLab(240, 120, 18)
        assertTrue("RGBA byte order must unpack [R,G,B] cleanly: got ${sampled.lab}", ColorScience.deltaE76(sampled.lab, expectedOrange) < 0.5)
        assertTrue("R/B must not be swapped (a* > 35, b* > 50)", sampled.lab.a > 35.0 && sampled.lab.b > 50.0)
    }

    @Test
    fun testLetterboxForwardAndInverseCoordinateMappingAllRotations() {
        val rotations = intArrayOf(0, 90, 180, 270)
        for (rot in rotations) {
            val spec = LetterboxSpec.create(rawWidth = 1280, rawHeight = 720, rotationDegrees = rot, inputSize = 320)
            val ux = spec.uprightWidth * 0.36f
            val uy = spec.uprightHeight * 0.64f
            val (lx, ly) = spec.uprightToLetterbox(ux, uy)
            val (backUx, backUy) = spec.letterboxToUpright(lx, ly)
            assertEquals("rot=$rot ux roundtrip", ux, backUx, 1e-3f)
            assertEquals("rot=$rot uy roundtrip", uy, backUy, 1e-3f)

            val box = spec.letterboxNormBoxToUprightPx(lx / 320f, ly / 320f, (240f * spec.scale) / 320f, (240f * spec.scale) / 320f)
            assertEquals(ux, box.centerX, 0.5f)
            assertEquals(uy, box.centerY, 0.5f)
        }
    }

    @Test
    fun testLetterboxPaddingUsesExact114Over255Gray() {
        val rawW = 640; val rawH = 360
        val rgba = ByteBuffer.allocateDirect(rawW * rawH * 4)
        for (i in 0 until rawW * rawH) {
            rgba.put(255.toByte()); rgba.put(0.toByte()); rgba.put(0.toByte()); rgba.put(255.toByte())
        }
        rgba.rewind()
        val spec = LetterboxSpec.create(rawW, rawH, rotationDegrees = 0, inputSize = 320)
        val outBuf = ByteBuffer.allocateDirect(320 * 320 * 3 * 4).order(ByteOrder.nativeOrder())
        CubeDetectorMath.fillLetterboxInputBuffer(rgba, rawW * 4, 4, spec, outBuf)
        val fb = outBuf.asFloatBuffer()
        assertEquals(114f / 255f, fb.get(0), 1e-5f)
        assertEquals(1f, fb.get((160 * 320 + 160) * 3), 1e-5f)
        assertEquals(114f / 255f, fb.get((319 * 320 + 160) * 3), 1e-5f)
    }

    @Test
    fun testParse1x2100x5OutputAndSquareCropWith12PercentInset() {
        val spec = LetterboxSpec.create(rawWidth = 1280, rawHeight = 720, rotationDegrees = 90, inputSize = 320)
        val candidates = Array(CubeDetectorMath.NUM_CANDIDATES) { FloatArray(CubeDetectorMath.STRIDE_VALUES) }
        candidates[10] = floatArrayOf(0.5f, 0.5f, 0.05f, 0.60f, 0.99f) // 异常细长过滤
        candidates[20] = floatArrayOf(0.5f, 0.5f, 0.04f, 0.04f, 0.97f) // 面积 < 3% 过滤
        candidates[1500] = floatArrayOf(0.50f, 0.50f, 0.35f, 0.36f, 0.86f)
        val det = CubeDetectorMath.parseBestDetection(candidates, spec)
        assertNotNull(det)
        assertEquals(0.86f, det!!.confidence, 1e-5f)

        // 模拟手指把正方形魔方底边拉长成 300×460 -> cropToAspect(1f) 必须居中裁回 300×300 正方形
        val stretched = NormRect(100f, 100f, 400f, 560f)
        val squared = stretched.cropToAspect(1f)
        assertEquals(300f, squared.width, 1e-3f)
        assertEquals(300f, squared.height, 1e-3f)
        assertEquals(stretched.centerX, squared.centerX, 1e-3f)
        assertEquals(stretched.centerY, squared.centerY, 1e-3f)
    }

    @Test
    fun testHysteresis3FrameEnterAnd280msCoastingExitWithAdaptiveEma() {
        val sm = CubeDetectionLockStateMachine()
        fun det(conf: Float, box: NormRect) = CubeDetectionResult(box, conf, 1.0f, 0.25f)
        val b0 = NormRect(100f, 100f, 300f, 300f)
        val b1 = NormRect(120f, 100f, 320f, 300f)

        // 连续 3 帧 >= 0.50 且位置一致(IoU >= 0.50)进锁定态
        assertEquals(DetectionLockState.SEARCHING, sm.update(det(0.55f, b0), b0, 1000L).state)
        assertEquals(DetectionLockState.SEARCHING, sm.update(det(0.56f, b0), b0, 1050L).state)
        val enterSnap = sm.update(det(0.58f, b0), b0, 1100L)
        assertEquals(DetectionLockState.LOCKED, enterSnap.state)
        assertTrue(enterSnap.boxFresh)
        assertFalse("entering lock requires stationary frames before continueAllowed", enterSnap.continueAllowed)

        // 速度自适应 EMA：20px 位移(对角线 282.84px, IoU=0.818 >= 0.65 -> 静止计数 #1) -> alpha 在 [0.35, 0.85] 内且跟手快于纯 0.35
        val moveSnap = sm.update(det(0.75f, b1), b1, 1150L)
        assertTrue("adaptive EMA left=${moveSnap.smoothedViewBox!!.left}", moveSnap.smoothedViewBox!!.left in 107.0f..117.0f)
        assertTrue(moveSnap.boxFresh)
        assertFalse("1st stationary hit is not enough yet", moveSnap.continueAllowed)

        // 连续静止第 2 帧后 continueAllowed 变为 true
        assertTrue(sm.update(det(0.75f, b1), b1, 1200L).continueAllowed)

        // conf = 0.28 (>= 0.25) 保持锁定且新鲜
        val holdSnap = sm.update(det(0.28f, b1), b1, 1300L)
        assertEquals(DetectionLockState.LOCKED, holdSnap.state)
        assertTrue(holdSnap.boxFresh)

        // conf < 0.25 持续 < 280ms -> 进入滑行(coasting)：仍 LOCKED 但 boxFresh=false 且禁止继续
        val coastSnap = sm.update(det(0.15f, b1), b1, 1450L)
        assertEquals(DetectionLockState.LOCKED, coastSnap.state)
        assertTrue(coastSnap.coasting)
        assertFalse("coasting frame must not be fresh", coastSnap.boxFresh)
        assertFalse("coasting frame must disable continue", coastSnap.continueAllowed)

        // 距最后有效帧 >= 280ms (1580 - 1300 = 280) -> 退回 SEARCHING
        val exitSnap = sm.update(null, null, 1580L)
        assertEquals(DetectionLockState.SEARCHING, exitSnap.state)
        assertFalse(exitSnap.boxFresh)
    }

    @Test
    fun testP0GuardedIoUSnapRelockLowConfFarCoastAndClockBackwardRecovery() {
        val sm = CubeDetectionLockStateMachine()
        fun det(conf: Float, box: NormRect) = CubeDetectionResult(box, conf, 1.0f, 0.20f)
        val boxA = NormRect(40f, 80f, 200f, 240f)
        val boxB = NormRect(300f, 340f, 460f, 500f) // 与 boxA IoU = 0

        // 连续 3 帧稳定锁定在 A
        sm.update(det(0.85f, boxA), boxA, 1000L)
        sm.update(det(0.85f, boxA), boxA, 1060L)
        assertEquals(DetectionLockState.LOCKED, sm.update(det(0.85f, boxA), boxA, 1120L).state)

        // 1) 远离 A 的低置信候选 (0.30 < 0.50)：不得拖拽 EMA，必须进入 coasting 且 boxFresh=false
        val lowFar = sm.update(det(0.30f, boxB), boxB, 1180L)
        assertEquals(DetectionLockState.LOCKED, lowFar.state)
        assertTrue(lowFar.coasting)
        assertFalse(lowFar.boxFresh)
        assertEquals(boxA.left, lowFar.smoothedUprightBox!!.left, 1e-3f)

        // 2) 远离 A 的高置信新目标 (>= 0.50)：瞬时重捕(snap)到 B，不再慢拖多帧
        val snapB = sm.update(det(0.90f, boxB), boxB, 1240L)
        assertEquals(DetectionLockState.LOCKED, snapB.state)
        assertTrue(snapB.boxFresh)
        assertFalse(snapB.coasting)
        assertEquals(boxB.left, snapB.smoothedUprightBox!!.left, 1e-3f)
        assertFalse("snap frame resets stationary streak", snapB.continueAllowed)

        // 3) 冷却期后遭遇时间回拨（例如 -60s）：状态机主动清冷却并在 3 帧内恢复锁定
        sm.resetToSearching(nowMs = 100_000L, cooldownMs = 800L)
        val jumped = 40_000L
        assertEquals(DetectionLockState.SEARCHING, sm.update(det(0.90f, boxB), boxB, jumped).state)
        assertEquals(DetectionLockState.SEARCHING, sm.update(det(0.90f, boxB), boxB, jumped + 60L).state)
        assertEquals(DetectionLockState.LOCKED, sm.update(det(0.90f, boxB), boxB, jumped + 120L).state)
    }

    @Test
    fun testScanTelemetryRingBufferCapacityAndJsonExport() {
        val ring = ScanTelemetryRingBuffer(capacity = 120)
        for (i in 1..150) {
            ring.record(
                ScanFrameMetric(
                    elapsedMs = i * 50L,
                    frameSeq = i.toLong(),
                    rawConf = 0.85f,
                    iouToPrev = 0.92f,
                    lockState = DetectionLockState.LOCKED,
                    boxFresh = true,
                    coasting = false,
                    continueAllowed = i >= 5,
                    inferMs = 18,
                    rotDeg = 90,
                    rawW = 640,
                    rawH = 480,
                    viewW = 720,
                    viewH = 640,
                    evIdx = 0,
                    wbLocked = false
                )
            )
        }
        assertEquals(120, ring.size())
        val last5 = ring.snapshotLast(5)
        assertEquals(listOf(146L, 147L, 148L, 149L, 150L), last5.map { it.frameSeq })
        val json = ring.exportCompactJson(maxCount = 3, reason = "test")
        assertTrue(json.contains("\"reason\":\"test\""))
        assertTrue(json.contains("\"count\":3"))
        assertTrue(json.contains("\"seq\":150"))
        assertFalse(json.contains("\"seq\":147"))
    }

    @Test
    fun testCenterRing55To82PercentAndAllSixPuzzlesGLMapping() {
        assertTrue(CellPixelSampler.centerRingOffsets.size >= 40)
        for ((u, v) in CellPixelSampler.centerRingOffsets) {
            val m = max(abs(u), abs(v))
            assertTrue(m in 0.274f..0.411f)
        }
        for (pid in PuzzleId.entries) {
            val model = PuzzleModel(pid)
            val state = model.exportStandardState()
            for (pc in model.pieces) {
                for (li in 0 until 6) {
                    val expectedColor = pc.localColors[li] ?: continue
                    val cell = InputCubeGLRenderer.gridToFaceCell(li, pc.gx, pc.gy, pc.gz, pid.nx - 1, pid.ny - 1, pid.nz - 1)
                    assertNotNull(cell)
                    assertEquals(expectedColor, state.get(cell!!.face, cell.row, cell.col))
                }
            }
        }
    }
}
