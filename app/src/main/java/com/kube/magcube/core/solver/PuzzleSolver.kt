package com.kube.magcube.core.solver

import com.kube.magcube.core.model.Move
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.StandardCubeState
import java.io.File

data class SolveResult(
    val success: Boolean,
    val moves: List<Move> = emptyList(),
    val validation: ValidationResult = ValidationResult(true),
    val errorMessage: String? = null
)

/**
 * 6 款方块系魔方统一纯离线真求解门面（绝不用逆序打乱冒充求解）。
 */
object PuzzleSolver {

    fun warmup3x3Tables(cacheFile: File? = null) {
        Solver3x3.warmup(cacheFile)
    }

    fun solve(
        state: StandardCubeState,
        targetState: StandardCubeState? = null,
        preferLessBackMoves: Boolean = false
    ): SolveResult {
        val validation = StateValidator.validate(state)
        if (!validation.isValid) {
            return SolveResult(
                success = false,
                validation = validation,
                errorMessage = validation.message
            )
        }

        val moves: List<Move>? = when (state.puzzleId) {
            PuzzleId.CUBE_3X3 -> Solver3x3.solve3x3(state, targetState, preferLessBackMoves)
            PuzzleId.VOID_3X3 -> Solver3x3.solveVoid(state, preferLessBackMoves)
            PuzzleId.CUBE_2X2 -> Solver2x2.solve(state)
            PuzzleId.CUBOID_3X2X1 -> Solver3x2x1.solve(state)
            PuzzleId.CUBOID_2X2X3 -> Solver2x2x3.solve(state)
            PuzzleId.CUBOID_3X3X2 -> Solver3x3x2.solve(state)
        }

        return if (moves != null) {
            SolveResult(success = true, moves = moves, validation = validation)
        } else {
            SolveResult(
                success = false,
                validation = validation,
                errorMessage = "未能在限定预算内求得解，请检查色态是否合法"
            )
        }
    }
}
