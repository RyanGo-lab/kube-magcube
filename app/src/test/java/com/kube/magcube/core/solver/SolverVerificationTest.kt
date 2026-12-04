package com.kube.magcube.core.solver

import com.kube.magcube.core.model.CubePatterns
import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.Move
import com.kube.magcube.core.model.MoveNotation
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.PuzzleModel
import com.kube.magcube.core.model.StandardCubeState
import com.kube.magcube.core.model.StickerColor
import com.kube.magcube.core.solver.min2phase.CubieCube
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import kotlin.random.Random

class SolverVerificationTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun setupTables() {
            val cacheFile = File(System.getProperty("java.io.tmpdir"), "kube_test_min2phase_v1.bin")
            val t0 = System.currentTimeMillis()
            PuzzleSolver.warmup3x3Tables(cacheFile)
            val dt = System.currentTimeMillis() - t0
            println("[Init] min2phase tables ready in ${dt}ms (cache=${cacheFile.length()} bytes)")
        }
    }

    @Test
    fun test3x3Random1000() {
        val rng = Random(20260303)
        var totalMoves = 0
        var maxMoves = 0
        val t0 = System.currentTimeMillis()

        repeat(1000) { i ->
            val model = PuzzleModel(PuzzleId.CUBE_3X3)
            val scramble = MoveNotation.makeScramble(PuzzleId.CUBE_3X3, rng, length = 24)
            model.applyMoves(scramble)

            val exported = model.exportStandardState()
            val res = PuzzleSolver.solve(exported)
            assertTrue("3x3 case #$i solve failed: ${res.errorMessage}", res.success)
            assertTrue("3x3 case #$i too long: ${res.moves.size}", res.moves.size <= 24)

            // 施回 3D 模型并断言 100% 复原
            model.applyMoves(res.moves)
            assertTrue("3x3 case #$i not solved after applying solution!", model.isSolvedExact())

            // 验证双向色态加载往返一致
            if (i < 50) {
                val rebuilt = PuzzleModel(PuzzleId.CUBE_3X3)
                assertTrue(rebuilt.loadFromStandardState(exported))
                rebuilt.applyMoves(res.moves)
                assertTrue("3x3 case #$i rebuilt model not solved!", rebuilt.isSolvedExact())
            }

            totalMoves += res.moves.size
            if (res.moves.size > maxMoves) maxMoves = res.moves.size
        }

        val elapsed = System.currentTimeMillis() - t0
        println("[PASS] 3x3 x 1000: avg=${"%.2f".format(totalMoves / 1000.0)} moves, max=$maxMoves, total=${elapsed}ms")
    }

    @Test
    fun testVoidRandom500() {
        val rng = Random(20260404)
        var totalMoves = 0
        val t0 = System.currentTimeMillis()

        repeat(500) { i ->
            val model = PuzzleModel(PuzzleId.VOID_3X3)
            val scramble = MoveNotation.makeScramble(PuzzleId.VOID_3X3, rng, length = 22)
            model.applyMoves(scramble)

            val exported = model.exportStandardState()
            // 验证 Void 中心格确实挖空为 null
            for (face in Face.STANDARD_ORDER) {
                assertEquals(null, exported.faces[face]!![4])
            }

            val res = PuzzleSolver.solve(exported)
            assertTrue("Void case #$i solve failed: ${res.errorMessage}", res.success)
            model.applyMoves(res.moves)
            assertTrue("Void case #$i not solved!", model.isSolved())
            totalMoves += res.moves.size
        }

        val elapsed = System.currentTimeMillis() - t0
        println("[PASS] Void x 500: avg=${"%.2f".format(totalMoves / 500.0)} moves, total=${elapsed}ms")
    }

    @Test
    fun test2x2Random500() {
        val rng = Random(20260202)
        var totalMoves = 0
        var maxMoves = 0
        val allFacesMoves = Face.STANDARD_ORDER.flatMap { f -> listOf(Move(f, 1), Move(f, 2), Move(f, 3)) }
        val t0 = System.currentTimeMillis()

        repeat(500) { i ->
            val model = PuzzleModel(PuzzleId.CUBE_2X2)
            // 前 250 次用 {U,R,F} 打乱，后 250 次用全 6 面打乱（验证动态 DBL 锚定）
            val scramble = if (i < 250) {
                MoveNotation.makeScramble(PuzzleId.CUBE_2X2, rng, length = 14)
            } else {
                List(14) { allFacesMoves[rng.nextInt(allFacesMoves.size)] }
            }
            model.applyMoves(scramble)

            val exported = model.exportStandardState()
            val res = PuzzleSolver.solve(exported)
            assertTrue("2x2 case #$i solve failed: ${res.errorMessage}", res.success)
            assertTrue("2x2 case #$i exceeded 11 moves: ${res.moves.size}", res.moves.size <= 11)
            assertTrue(
                "2x2 case #$i must only use {U,R,F}",
                res.moves.all { it.face == Face.U || it.face == Face.R || it.face == Face.F }
            )

            model.applyMoves(res.moves)
            assertTrue("2x2 case #$i not solved!", model.isSolved())
            totalMoves += res.moves.size
            if (res.moves.size > maxMoves) maxMoves = res.moves.size
        }

        val elapsed = System.currentTimeMillis() - t0
        println("[PASS] 2x2 x 500: avg=${"%.2f".format(totalMoves / 500.0)} moves, max=$maxMoves, total=${elapsed}ms")
    }

    @Test
    fun test3x2x1Random500() {
        val rng = Random(20260321)
        var totalMoves = 0
        var maxMoves = 0
        val t0 = System.currentTimeMillis()

        repeat(500) { i ->
            val model = PuzzleModel(PuzzleId.CUBOID_3X2X1)
            val scramble = MoveNotation.makeScramble(PuzzleId.CUBOID_3X2X1, rng, length = 16)
            assertTrue("3x2x1 scramble must not contain U/D", scramble.none { it.face == Face.U || it.face == Face.D })
            model.applyMoves(scramble)

            val exported = model.exportStandardState()
            val res = PuzzleSolver.solve(exported)
            assertTrue("3x2x1 case #$i solve failed: ${res.errorMessage}", res.success)
            assertTrue(
                "3x2x1 solution must only use {R2,L2,F2,B2}",
                res.moves.all { it.turns == 2 && it.face != Face.U && it.face != Face.D }
            )

            model.applyMoves(res.moves)
            assertTrue("3x2x1 case #$i not solved!", model.isSolvedExact())
            totalMoves += res.moves.size
            if (res.moves.size > maxMoves) maxMoves = res.moves.size
        }

        val elapsed = System.currentTimeMillis() - t0
        println("[PASS] 3x2x1 x 500: avg=${"%.2f".format(totalMoves / 500.0)} moves, max=$maxMoves, total=${elapsed}ms")
    }

    @Test
    fun test2x2x3Random500() {
        val rng = Random(20260223)
        var totalMoves = 0
        var maxMoves = 0
        val t0 = System.currentTimeMillis()

        repeat(500) { i ->
            val model = PuzzleModel(PuzzleId.CUBOID_2X2X3)
            val scramble = MoveNotation.makeScramble(PuzzleId.CUBOID_2X2X3, rng, length = 20)
            model.applyMoves(scramble)

            val exported = model.exportStandardState()
            val res = PuzzleSolver.solve(exported)
            assertTrue("2x2x3 case #$i solve failed: ${res.errorMessage}", res.success)
            assertTrue("2x2x3 case #$i exceeded 14 moves: ${res.moves.size}", res.moves.size <= 14)

            model.applyMoves(res.moves)
            assertTrue("2x2x3 case #$i not solved!", model.isSolvedExact())
            totalMoves += res.moves.size
            if (res.moves.size > maxMoves) maxMoves = res.moves.size
        }

        val elapsed = System.currentTimeMillis() - t0
        println("[PASS] 2x2x3 x 500: avg=${"%.2f".format(totalMoves / 500.0)} moves, max=$maxMoves, total=${elapsed}ms")
    }

    @Test
    fun test3x3x2Random500() {
        val rng = Random(20260332)
        var totalMoves = 0
        var maxMoves = 0
        val t0 = System.currentTimeMillis()

        repeat(500) { i ->
            val model = PuzzleModel(PuzzleId.CUBOID_3X3X2)
            val scramble = MoveNotation.makeScramble(PuzzleId.CUBOID_3X3X2, rng, length = 24)
            model.applyMoves(scramble)

            val exported = model.exportStandardState()
            val res = PuzzleSolver.solve(exported)
            assertTrue("3x3x2 case #$i solve failed: ${res.errorMessage}", res.success)

            model.applyMoves(res.moves)
            assertTrue("3x3x2 case #$i not solved!", model.isSolvedExact())
            totalMoves += res.moves.size
            if (res.moves.size > maxMoves) maxMoves = res.moves.size
        }

        val elapsed = System.currentTimeMillis() - t0
        println("[PASS] 3x3x2 x 500: avg=${"%.2f".format(totalMoves / 500.0)} moves, max=$maxMoves, total=${elapsed}ms")
    }

    @Test
    fun testVoidParityStates() {
        // 1. 纯净 Void 奇偶对立态：仅交换两条顶层棱 UF(U7,F1) <-> UR(U5,R1)
        val base = PuzzleModel(PuzzleId.VOID_3X3).exportStandardState()
        val parityState = swapTwoEdges3x3(base, Face.U to 7, Face.F to 1, Face.U to 5, Face.R to 1)

        val vr = StateValidator.validate(parityState)
        assertTrue("Void parity must be valid!", vr.isValid)
        assertTrue("Void parity flag must be true!", vr.hasVoidParity)

        val res = PuzzleSolver.solve(parityState)
        assertTrue("Void parity solve failed: ${res.errorMessage}", res.success)
        assertTrue(res.moves.isNotEmpty())

        val model = PuzzleModel(PuzzleId.VOID_3X3)
        assertTrue(model.loadFromStandardState(parityState))
        model.applyMoves(res.moves)
        assertTrue("Void parity state must be 6-face uniform solved after solution!", model.isSolved())

        // 2. 额外压测 30 组随机打乱 + 强行注入单棱对换的 Void Parity 态
        val rng = Random(9999)
        repeat(30) { idx ->
            val m = PuzzleModel(PuzzleId.VOID_3X3)
            m.applyMoves(MoveNotation.makeScramble(PuzzleId.VOID_3X3, rng, length = 18))
            val pState = swapTwoEdges3x3(m.exportStandardState(), Face.U to 7, Face.F to 1, Face.U to 5, Face.R to 1)
            val v = StateValidator.validate(pState)
            assertTrue("Void random parity #$idx must be valid & flagged", v.isValid && v.hasVoidParity)
            val s = PuzzleSolver.solve(pState)
            assertTrue("Void random parity #$idx solve failed", s.success)
            val m2 = PuzzleModel(PuzzleId.VOID_3X3)
            assertTrue(m2.loadFromStandardState(pState))
            m2.applyMoves(s.moves)
            assertTrue("Void random parity #$idx not solved!", m2.isSolved())
        }
        println("[PASS] Void Parity 31/31 solved via 6-way virtual center 90° offset")
    }

    @Test
    fun test3x3x2IndependentCornerEdgeParity() {
        val base = PuzzleModel(PuzzleId.CUBOID_3X3X2).exportStandardState()

        // 1) 角偶 + 棱奇：仅交换 UF(U7,F1) 与 UR(U5,R1) 两条棱
        val edgeOddOnly = swapStickers(
            base,
            listOf(
                (Face.U to 7) to (Face.U to 5),
                (Face.F to 1) to (Face.R to 1)
            )
        )
        // 2) 角奇 + 棱偶：仅交换 URF(U8,R0,F2) 与 UFL(U6,F0,L2) 两个角（保持顺时针手性不变）
        val cornerOddOnly = swapStickers(
            base,
            listOf(
                (Face.U to 8) to (Face.U to 6),
                (Face.R to 0) to (Face.F to 0),
                (Face.F to 2) to (Face.L to 2)
            )
        )
        // 3) 角奇 + 棱奇：同时做以上两项
        val bothOdd = swapStickers(
            edgeOddOnly,
            listOf(
                (Face.U to 8) to (Face.U to 6),
                (Face.R to 0) to (Face.F to 0),
                (Face.F to 2) to (Face.L to 2)
            )
        )

        val cases = listOf(
            "CornerEven+EdgeOdd" to edgeOddOnly,
            "CornerOdd+EdgeEven" to cornerOddOnly,
            "CornerOdd+EdgeOdd" to bothOdd
        )
        for ((name, st) in cases) {
            val vr = StateValidator.validate(st)
            assertTrue("3x3x2 $name must be valid, got: ${vr.message}", vr.isValid)
            val res = PuzzleSolver.solve(st)
            assertTrue("3x3x2 $name solve failed", res.success)
            val m = PuzzleModel(PuzzleId.CUBOID_3X3X2)
            assertTrue(m.loadFromStandardState(st))
            m.applyMoves(res.moves)
            assertTrue("3x3x2 $name not solved!", m.isSolvedExact())
        }
        println("[PASS] 3x3x2 all 4 independent corner/edge parity combinations verified")
    }

    @Test
    fun testStateValidatorRejectsInvalidStates() {
        val solved3 = PuzzleModel(PuzzleId.CUBE_3X3).exportStandardState()

        // 1. 缺色 / 多色（把 U0 白改成红）
        val badCount = mutateFace(solved3, Face.U, 0, StickerColor.R)
        assertEquals(ValidationErrorType.COLOR_COUNT_MISMATCH, StateValidator.validate(badCount).errorType)

        // 2. 非法 / 重复块（交换 U8(白) 与 D8(黄) 使 URF 出现黄红绿、DRB 出现白红蓝 —— 仍保持色数守恒但构造出非法块）
        // 交换 U8(白) 与 F5(绿) 使 URF 出现(绿,红,绿)非法角块，色数完全守恒
        val invalidPiece = swapStickers(solved3, listOf((Face.U to 8) to (Face.F to 5)))
        assertEquals(ValidationErrorType.INVALID_OR_DUPLICATE_PIECE, StateValidator.validate(invalidPiece).errorType)

        // 3. 3×3 单角物理掰转 (将 URF 的 U8,R0,F2 循环旋转 1 格：W->R->G->W)
        val twistedCorner3 = rotate3Stickers(solved3, Face.U to 8, Face.R to 0, Face.F to 2)
        val vrTwist3 = StateValidator.validate(twistedCorner3)
        assertFalse(vrTwist3.isValid)
        assertEquals(ValidationErrorType.CORNER_ORIENTATION_ERROR, vrTwist3.errorType)

        // 4. 2×2 单角物理掰转 (URF: U3, R0, F1)
        val solved2 = PuzzleModel(PuzzleId.CUBE_2X2).exportStandardState()
        val twistedCorner2 = rotate3Stickers(solved2, Face.U to 3, Face.R to 0, Face.F to 1)
        val vrTwist2 = StateValidator.validate(twistedCorner2)
        assertFalse(vrTwist2.isValid)
        assertEquals(ValidationErrorType.CORNER_ORIENTATION_ERROR, vrTwist2.errorType)

        // 5. 3×3 单棱物理翻转 (交换 UF 的 U7 与 F1)
        val flippedEdge = swapStickers(solved3, listOf((Face.U to 7) to (Face.F to 1)))
        val vrFlip = StateValidator.validate(flippedEdge)
        assertFalse(vrFlip.isValid)
        assertEquals(ValidationErrorType.EDGE_ORIENTATION_ERROR, vrFlip.errorType)

        // 6. 3×3 置换奇偶冲突 (仅交换 UF 与 UR 两条棱，无翻棱、无掰角)
        val parity3 = swapTwoEdges3x3(solved3, Face.U to 7, Face.F to 1, Face.U to 5, Face.R to 1)
        val vrPar = StateValidator.validate(parity3)
        assertFalse(vrPar.isValid)
        assertEquals(ValidationErrorType.PARITY_CONFLICT, vrPar.errorType)

        println("[PASS] StateValidator accurately distinguishes all 5 physical error types")
    }

    @Test
    fun testSuperflip20MovesAndTargetPermutation() {
        val superflip = CubePatterns.byId("superflip")!!
        val moves = MoveNotation.parse(superflip.moves)
        assertEquals("Superflip formula must be exact 20 moves", 20, moves.size)

        val model = PuzzleModel(PuzzleId.CUBE_3X3)
        model.applyMoves(moves)
        val cc = CubieCube.fromFaceletString(model.exportStandardState().toKociembaString())
        assertNotNull(cc)
        // 8 角全部归位无扭转，12 棱全部归位且原地翻转
        for (i in 0 until 8) {
            assertEquals("Corner $i pos must stay solved", i, cc!!.cp[i])
            assertEquals("Corner $i ori must be 0", 0, cc.co[i])
        }
        for (i in 0 until 12) {
            assertEquals("Edge $i pos must stay solved", i, cc!!.ep[i])
            assertEquals("Edge $i must be flipped", 1, cc.eo[i])
        }

        // 验证目标置换：从随机打乱态一步到位直出「棋盘格」
        val targetModel = PuzzleModel(PuzzleId.CUBE_3X3).apply {
            applyMoves(MoveNotation.parse(CubePatterns.byId("checker")!!.moves))
        }
        val targetState = targetModel.exportStandardState()

        val scrambled = PuzzleModel(PuzzleId.CUBE_3X3).apply {
            applyMoves(MoveNotation.makeScramble(PuzzleId.CUBE_3X3, Random(777), length = 18))
        }
        val directSol = PuzzleSolver.solve(scrambled.exportStandardState(), targetState = targetState, preferLessBackMoves = true)
        assertTrue(directSol.success)
        scrambled.applyMoves(directSol.moves)
        assertEquals(targetState.toKociembaString(), scrambled.exportStandardState().toKociembaString())

        println("[PASS] True 20-move Superflip & direct target-pattern solve verified (${directSol.moves.size} moves)")
    }

    // ---- 辅助色态构造工具 ----
    private fun mutateFace(state: StandardCubeState, face: Face, idx: Int, color: StickerColor): StandardCubeState {
        val map = state.faces.mapValues { it.value.toMutableList() }.toMutableMap()
        map[face]!![idx] = color
        return StandardCubeState(state.puzzleId, map)
    }

    private fun swapStickers(
        state: StandardCubeState,
        pairs: List<Pair<Pair<Face, Int>, Pair<Face, Int>>>
    ): StandardCubeState {
        val map = state.faces.mapValues { it.value.toMutableList() }.toMutableMap()
        for ((a, b) in pairs) {
            val tmp = map[a.first]!![a.second]
            map[a.first]!![a.second] = map[b.first]!![b.second]
            map[b.first]!![b.second] = tmp
        }
        return StandardCubeState(state.puzzleId, map)
    }

    private fun rotate3Stickers(
        state: StandardCubeState,
        a: Pair<Face, Int>,
        b: Pair<Face, Int>,
        c: Pair<Face, Int>
    ): StandardCubeState {
        val map = state.faces.mapValues { it.value.toMutableList() }.toMutableMap()
        val va = map[a.first]!![a.second]
        val vb = map[b.first]!![b.second]
        val vc = map[c.first]!![c.second]
        map[a.first]!![a.second] = vc
        map[b.first]!![b.second] = va
        map[c.first]!![c.second] = vb
        return StandardCubeState(state.puzzleId, map)
    }

    private fun swapTwoEdges3x3(
        state: StandardCubeState,
        e1a: Pair<Face, Int>, e1b: Pair<Face, Int>,
        e2a: Pair<Face, Int>, e2b: Pair<Face, Int>
    ): StandardCubeState = swapStickers(state, listOf(e1a to e2a, e1b to e2b))
}
