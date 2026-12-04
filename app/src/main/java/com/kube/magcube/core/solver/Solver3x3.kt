package com.kube.magcube.core.solver

import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.Move
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.StandardCubeState
import com.kube.magcube.core.model.StickerColor
import com.kube.magcube.core.solver.min2phase.CubieCube
import com.kube.magcube.core.solver.min2phase.Min2PhaseEngine
import java.io.File

/**
 * 3×3×3 与 Void（空心三阶）离线真求解器。
 * - 3×3×3：基于 min2phase，支持目标置换与少背面步偏好。
 * - Void：复用 min2phase + 虚拟中心 6 向 90° 旋转消奇偶，100% 解决 Void Parity。
 */
object Solver3x3 {

    fun warmup(cacheFile: File? = null) {
        Min2PhaseEngine.ensureInitialized(cacheFile)
    }

    /**
     * 求解 3×3×3（支持指定 targetState 用于花式一步到位直出）。
     */
    fun solve3x3(
        state: StandardCubeState,
        targetState: StandardCubeState? = null,
        preferLessBackMoves: Boolean = false
    ): List<Move>? {
        require(state.puzzleId == PuzzleId.CUBE_3X3)
        val validation = StateValidator.validate(state)
        if (!validation.isValid) return null

        val startCube = CubieCube.fromFaceletString(state.toKociembaString()) ?: return null
        val targetCube = targetState?.let {
            CubieCube.fromFaceletString(it.toKociembaString()) ?: return null
        }

        return Min2PhaseEngine.solve(
            startCube = startCube,
            targetCube = targetCube,
            maxLength = 21,
            timeBudgetMs = if (preferLessBackMoves) 90L else 50L,
            preferLessBackMoves = preferLessBackMoves
        )
    }

    /**
     * 求解 Void（空心三阶）：
     * - 无 Void Parity 时：以默认虚拟中心直接用 min2phase 求解（还原至标准顶白前绿）。
     * - 存在 Void Parity（角棱奇偶对立）时：枚举 6 个 90° 虚拟中心旋转映射
     *   （绕 ±X / ±Y / ±Z 轴旋转 90°，每个 90° 中心旋转均为角偶棱奇置换，恰好消除奇偶冲突），
     *   调用 min2phase 取步数最短的真解，施回原魔方后 6 面 100% 纯色复原！
     */
    fun solveVoid(
        state: StandardCubeState,
        preferLessBackMoves: Boolean = false
    ): List<Move>? {
        require(state.puzzleId == PuzzleId.VOID_3X3)
        val validation = StateValidator.validate(state)
        if (!validation.isValid) return null

        if (!validation.hasVoidParity) {
            val fStr = state.toKociembaString()
            val cc = CubieCube.fromFaceletString(fStr) ?: return null
            return Min2PhaseEngine.solve(
                startCube = cc,
                maxLength = 21,
                timeBudgetMs = if (preferLessBackMoves) 90L else 50L,
                preferLessBackMoves = preferLessBackMoves
            )
        }

        // 存在 Void Parity：枚举 6 个单轴 ±90° 虚拟中心定向（均翻转棱置换奇偶而不改角置换奇偶）
        val six90Rotations: List<Map<StickerColor, Face>> = listOf(
            // 绕 +Y 轴 90° (F->R->B->L)
            mapOf(
                StickerColor.W to Face.U, StickerColor.Y to Face.D,
                StickerColor.G to Face.R, StickerColor.R to Face.B,
                StickerColor.B to Face.L, StickerColor.O to Face.F
            ),
            // 绕 -Y 轴 90° (F->L->B->R)
            mapOf(
                StickerColor.W to Face.U, StickerColor.Y to Face.D,
                StickerColor.G to Face.L, StickerColor.O to Face.B,
                StickerColor.B to Face.R, StickerColor.R to Face.F
            ),
            // 绕 +X 轴 90° (U->B->D->F)
            mapOf(
                StickerColor.R to Face.R, StickerColor.O to Face.L,
                StickerColor.W to Face.B, StickerColor.B to Face.D,
                StickerColor.Y to Face.F, StickerColor.G to Face.U
            ),
            // 绕 -X 轴 90° (U->F->D->B)
            mapOf(
                StickerColor.R to Face.R, StickerColor.O to Face.L,
                StickerColor.W to Face.F, StickerColor.G to Face.D,
                StickerColor.Y to Face.B, StickerColor.B to Face.U
            ),
            // 绕 +Z 轴 90° (U->R->D->L)
            mapOf(
                StickerColor.G to Face.F, StickerColor.B to Face.B,
                StickerColor.W to Face.R, StickerColor.R to Face.D,
                StickerColor.Y to Face.L, StickerColor.O to Face.U
            ),
            // 绕 -Z 轴 90° (U->L->D->R)
            mapOf(
                StickerColor.G to Face.F, StickerColor.B to Face.B,
                StickerColor.W to Face.L, StickerColor.O to Face.D,
                StickerColor.Y to Face.R, StickerColor.R to Face.U
            )
        )

        var bestSolution: List<Move>? = null
        for (colorMap in six90Rotations) {
            val fStr = state.toKociembaString(colorMap)
            val cc = CubieCube.fromFaceletString(fStr) ?: continue
            val sol = Min2PhaseEngine.solve(
                startCube = cc,
                maxLength = 21,
                timeBudgetMs = 35L,
                preferLessBackMoves = preferLessBackMoves
            ) ?: continue
            if (bestSolution == null || sol.size < bestSolution.size) {
                bestSolution = sol
            }
            // 若已找到 ≤18 步极短解，直接提前返回
            if (bestSolution.size <= 18 && !preferLessBackMoves) break
        }
        return bestSolution
    }
}
