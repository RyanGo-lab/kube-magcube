package com.kube.magcube

import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.IntOrtho
import com.kube.magcube.core.model.MoveNotation
import com.kube.magcube.core.model.PatternCatalog
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.PuzzleModel
import com.kube.magcube.core.model.Quat
import com.kube.magcube.core.model.StandardCubeState
import com.kube.magcube.core.solver.PatternDirectSolver
import com.kube.magcube.core.solver.PuzzleSolver
import com.kube.magcube.core.solver.StateValidator
import com.kube.magcube.render.OffscreenThumbRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * 36 款三阶花式图鉴全量验真测试：
 * 1. 验证 01～11 编号、中文名、顺序与公式 100% 保持原样；
 * 2. 验证 36 条公式全部词法合法、物理合法、非还原态；
 * 3. 验证 36 个 54 面目标态在 24 向整体刚体旋转 + 中心归一化下两两互不重复；
 * 4. 验证缩略图镜头 Quat.ISO_CUBE 实际可见黄金三面（U / R / B）展示视角对齐（12～36 零纯色面朝向镜头）。
 */
class PatternCatalogVerificationTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun warmup() {
            val cacheFile = File(System.getProperty("java.io.tmpdir"), "kube_test_min2phase_v1.bin")
            PuzzleSolver.warmup3x3Tables(cacheFile)
        }
    }

    private fun rotateModel(model: PuzzleModel, rot: IntArray): PuzzleModel {
        val m = model.copy()
        for (pc in m.pieces) {
            val np = IntOrtho.mulVec(rot, pc.gx, pc.gy, pc.gz)
            pc.gx = np[0]
            pc.gy = np[1]
            pc.gz = np[2]
            pc.rotMat = IntOrtho.mulMat(rot, pc.rotMat)
            pc.syncRenderTransform(m.unit)
        }
        return m
    }

    private fun canonical24RotationFingerprint(state: StandardCubeState): String {
        val base = PuzzleModel(PuzzleId.CUBE_3X3)
        assertTrue("Failed to load 3x3 state into model", base.loadFromStandardState(state))
        return IntOrtho.ALL_24_ROTATIONS.minOf { rot ->
            rotateModel(base, rot).exportStandardState().toKociembaString()
        }
    }

    @Test
    fun verifyOriginal11PreservedAndAll36ValidUniqueAndAligned() {
        val patterns = PatternCatalog.PATTERNS_3X3
        assertEquals("3x3 pattern count must be 36", 36, patterns.size)

        // 1. 严格核验 01～11 原封不动保留
        val expectedFirst11 = listOf(
            Triple("01", "六面棋盘", "U2 D2 F2 B2 L2 R2"),
            Triple("02", "六面回字", "U D' R L' F B' U D'"),
            Triple("03", "立方中立方", "F L F U' R U F2 L2 U' L' B D' B' L2 U"),
            Triple("04", "三阶大十字", "U F B' L2 U2 L2 F' B U2 L2 U"),
            Triple("05", "六面 T 字", "F2 R2 U2 F' B D2 L2 F B"),
            Triple("06", "蟒蛇缠绕", "L U B' U' R L' B R' F B' D R D' F'"),
            Triple("07", "四面点", "F2 B2 U D' R2 L2 U D'"),
            Triple("08", "垂直条纹", "F U F R L2 B D' R D2 L D' B R2 L F U F"),
            Triple("09", "阶梯折线", "R L F B R L F B R L F B"),
            Triple("10", "反转棋盘", "U D' R' L F B' U D' U2 D2 F2 B2 L2 R2"),
            Triple("11", "超级翻转", "U R2 F B R B2 R U2 L B2 R U' D' R2 F R' L B2 U2 F2")
        )
        expectedFirst11.forEachIndexed { idx, (num, name, formula) ->
            val actual = patterns[idx]
            assertEquals("Index $idx num changed", num, actual.num)
            assertEquals("Index $idx name changed", name, actual.name)
            assertEquals("Index $idx formula changed", formula, actual.formula)
        }

        // 核验缩略图镜头 Quat.ISO_CUBE 实际可见的三面为 U, R, B
        val isoMat = Quat.ISO_CUBE.toMat4()
        val isoVisibleFaces = Face.STANDARD_ORDER.filter { f ->
            val zCam = isoMat[2] * f.ax + isoMat[6] * f.ay + isoMat[10] * f.az
            zCam > 0.1f
        }.toSet()
        assertEquals(setOf(Face.U, Face.R, Face.B), isoVisibleFaces)

        val ids = HashSet<String>()
        val exactKociemba = HashSet<String>()
        val rotationCanonical = HashMap<String, String>()

        // 2. 全量执行公式并校验合法性、唯一性（含 24 向整体旋转去重）与展示视角
        patterns.forEachIndexed { idx, entry ->
            val expectedNum = "%02d".format(idx + 1)
            assertEquals("Sequential number mismatch at $idx", expectedNum, entry.num)
            assertTrue("Duplicate pattern id: ${entry.id}", ids.add(entry.id))

            // 12～36 中文名精炼长度 3~5 字（不含空格）
            if (idx >= 11) {
                val cleanLen = entry.name.replace(" ", "").length
                assertTrue("Pattern ${entry.num} ${entry.name} name length should be 3..5, got $cleanLen", cleanLen in 3..5)
            }

            // 严格词法校验：不允许公式含任何无法解析的符号
            val rawTokens = entry.formula.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            assertEquals("Unparsed tokens in formula for ${entry.id}: ${entry.formula}", rawTokens.size, entry.moves.size)
            assertTrue("Empty moves for ${entry.id}", entry.moves.isNotEmpty())

            // 用魔方状态机真实重演并验证一致性
            val model = PuzzleModel(PuzzleId.CUBE_3X3)
            model.applyMoves(entry.moves)
            val state = model.exportStandardState()
            val vr = StateValidator.validate(state)
            assertTrue("Pattern ${entry.id} failed StateValidator: ${vr.message}", vr.isValid)
            assertFalse("Pattern ${entry.id} must not be solved state", state.isUniformFaces())
            assertEquals("TargetState mismatch for ${entry.id}", state.toKociembaString(), entry.targetState.toKociembaString())

            // 精确去重
            assertTrue("Exact duplicate 54-face state: ${entry.id}", exactKociemba.add(state.toKociembaString()))

            // 24 向整体旋转同构去重
            val fp = canonical24RotationFingerprint(state)
            val prev = rotationCanonical.putIfAbsent(fp, "${entry.num} ${entry.name}")
            assertTrue(
                "Rotation-equivalent duplicate detected: ${entry.num} ${entry.name} duplicates $prev",
                prev == null
            )

            // 展示视角前置对齐检查：12～36 在缩略图黄金三面 (U, R, B) 上全部非纯色，每面均有鲜明图案
            if (idx >= 11) {
                for (visFace in listOf(Face.U, Face.R, Face.B)) {
                    val distinctColors = state.faces[visFace]!!.filterNotNull().toSet().size
                    assertTrue(
                        "Pattern ${entry.num} ${entry.name} has uniform visible face $visFace on thumbnail camera!",
                        distinctColors >= 2
                    )
                }
            }
        }

        assertEquals(36, exactKociemba.size)
        assertEquals(36, rotationCanonical.size)

        // 3. 验证全部 36 个花式均可由 PatternDirectSolver 从复原态与打乱态直接精准求解直达
        val rng = Random(20261213)
        for (pat in patterns) {
            val start = PuzzleModel(PuzzleId.CUBE_3X3).apply {
                applyMoves(MoveNotation.makeScramble(PuzzleId.CUBE_3X3, rng, length = 14))
            }
            val direct = PatternDirectSolver.solveDirectToPattern(start.exportStandardState(), pat)
            assertTrue("Direct solve failed for ${pat.num} ${pat.name}: ${direct.errorMessage}", direct.success)
            start.applyMoves(direct.moves)
            assertEquals(
                "Direct solve result mismatch for ${pat.num} ${pat.name}",
                pat.targetState.toKociembaString(),
                start.exportStandardState().toKociembaString()
            )
        }

        println("[PASS] All 36 3x3 patterns verified: valid, non-solved, 24-rotation unique, thumbnail U/R/B view-aligned, and direct-solvable.")
    }

    @Test
    fun verifyPermanentCachePathsAndGridDivisibility() {
        val count = PatternCatalog.PATTERNS_3X3.size
        assertEquals(36, count)
        assertEquals(0, count % 3)
        assertEquals(0, count % 4)
        assertEquals(0, count % 6)

        val mockFilesDir = File(System.getProperty("java.io.tmpdir"), "mock_app_files")
        val thumbDir = OffscreenThumbRenderer.resolvePermanentDir(mockFilesDir)
        assertTrue(thumbDir.path.replace('\\', '/').endsWith("/pattern_thumbs/v1"))
        val sample = PatternCatalog.PATTERNS_3X3.first()
        val sampleFile = OffscreenThumbRenderer.patternFile(thumbDir, sample.id)
        assertEquals("pattern_${sample.id}.png", sampleFile.name)
    }
}
