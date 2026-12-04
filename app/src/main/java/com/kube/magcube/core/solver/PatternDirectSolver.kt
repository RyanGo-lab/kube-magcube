package com.kube.magcube.core.solver

import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.IntOrtho
import com.kube.magcube.core.model.Move
import com.kube.magcube.core.model.MoveNotation
import com.kube.magcube.core.model.PatternEntry
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.PuzzleModel
import com.kube.magcube.core.model.StandardCubeState

data class PatternDirectResult(
    val success: Boolean,
    val moves: List<Move> = emptyList(),
    val alreadyAtTarget: Boolean = false,
    val usedFallback: Boolean = false,
    val errorMessage: String? = null
)

/**
 * 花式图案「从当前态 C 直达目标花式 P」纯离线求解调度器（零修改 6 款求解器核心与 StateValidator）：
 * 1. 优先通过群论相对态变换 R = P^-1 · C（将目标态 P 映射为基准复原态）调用现有求解器得出最短直达步；
 * 2. 若遇 Void 奇偶冲突、中心置换或相对态求解不可达，自动无缝兜底为：
 *    「当前态 C 的复原步骤 + 目标花式 P 的生成公式」，并迭代合并化简相邻同面/同轴步（R+R->R2、R+R' 抵消等）；
 * 3. 所有返回步序均在内存 PuzzleModel 中施回实测验证，100% 保证合法可达不崩。
 */
object PatternDirectSolver {

    fun solveDirectToPattern(
        currentState: StandardCubeState,
        pattern: PatternEntry
    ): PatternDirectResult {
        val pid = currentState.puzzleId
        if (pid.isCuboid || pid != pattern.puzzleId) {
            return PatternDirectResult(
                success = false,
                errorMessage = "当前型号 ${pid.badge} 与目标花式不匹配"
            )
        }

        val validation = StateValidator.validate(currentState)
        if (!validation.isValid) {
            return PatternDirectResult(
                success = false,
                errorMessage = validation.message
            )
        }

        if (isMatchingTarget(currentState, pattern.targetState)) {
            return PatternDirectResult(success = true, moves = emptyList(), alreadyAtTarget = true)
        }

        // 策略 1：优先群论相对态变换直达
        val directMoves = when (pid) {
            PuzzleId.CUBE_3X3 -> solve3x3Direct(currentState, pattern.targetState)
            PuzzleId.CUBE_2X2 -> solveRelativeViaSolver(currentState, pattern.targetState, allowParity = false)
            PuzzleId.VOID_3X3 -> solveRelativeViaSolver(currentState, pattern.targetState, allowParity = false)
            else -> null
        }

        if (directMoves != null) {
            val simplified = simplifyFully(directMoves)
            if (verifySolution(currentState, simplified, pattern.targetState)) {
                return PatternDirectResult(
                    success = true,
                    moves = simplified,
                    alreadyAtTarget = simplified.isEmpty(),
                    usedFallback = false
                )
            }
        }

        // 策略 2：无缝兜底（当前态 C 复原步 + 目标花式 P 生成公式）+ 迭代合并化简
        val solveToBase = PuzzleSolver.solve(currentState)
        if (!solveToBase.success) {
            return PatternDirectResult(
                success = false,
                errorMessage = solveToBase.errorMessage ?: "无法求解当前魔方状态"
            )
        }

        val combined = simplifyFully(solveToBase.moves + pattern.moves)
        if (verifySolution(currentState, combined, pattern.targetState)) {
            return PatternDirectResult(
                success = true,
                moves = combined,
                alreadyAtTarget = combined.isEmpty(),
                usedFallback = true
            )
        }

        return PatternDirectResult(
            success = false,
            errorMessage = "未找到合法直达路径，请重试"
        )
    }

    /**
     * 3×3 优先复用现有 PuzzleSolver.solve(state, targetState)（内部使用 Min2PhaseEngine target^-1 * start）。
     */
    private fun solve3x3Direct(
        currentState: StandardCubeState,
        targetState: StandardCubeState
    ): List<Move>? {
        val res = PuzzleSolver.solve(currentState, targetState = targetState, preferLessBackMoves = false)
        return if (res.success) res.moves else null
    }

    /**
     * 通用群论相对态构造 R = P^-1 · C，随后调用现有 PuzzleSolver.solve(R)。
     * 对于 Void：若相对态存在奇偶冲突（hasVoidParity == true），直接返回 null 触发无缝兜底。
     */
    private fun solveRelativeViaSolver(
        currentState: StandardCubeState,
        targetState: StandardCubeState,
        allowParity: Boolean
    ): List<Move>? {
        val relative = buildRelativeState(currentState, targetState) ?: return null
        val vr = StateValidator.validate(relative)
        if (!vr.isValid) return null
        if (!allowParity && vr.hasVoidParity) return null

        val res = PuzzleSolver.solve(relative)
        return if (res.success) res.moves else null
    }

    /**
     * 在块体置换群层面构造相对态 R = P^-1 · C：
     * 将目标态 P 中位于槽位 s、姿态 rot_P 的物理块重标号为槽位 s 的“新复原态块”，
     * 从而在 C 态中每个槽位 t 内的块获得相对姿态 rot_C * rot_P^T。
     */
    internal fun buildRelativeState(
        currentState: StandardCubeState,
        targetState: StandardCubeState
    ): StandardCubeState? {
        val pid = currentState.puzzleId
        if (pid != targetState.puzzleId || pid.isCuboid) return null

        val curModel = PuzzleModel(pid)
        if (!curModel.loadFromStandardState(currentState)) return null
        val tgtModel = PuzzleModel(pid)
        if (!tgtModel.loadFromStandardState(targetState)) return null
        val template = PuzzleModel(pid)

        // 映射：物理块 home 坐标 -> 该物理块在目标态 P 中的槽位与姿态
        data class TargetSlotInfo(val gx: Int, val gy: Int, val gz: Int, val rotMat: IntArray)
        val tgtByHome = HashMap<Long, TargetSlotInfo>(tgtModel.pieces.size * 2)
        for (pc in tgtModel.pieces) {
            tgtByHome[packCoord(pc.homeGx, pc.homeGy, pc.homeGz)] =
                TargetSlotInfo(pc.gx, pc.gy, pc.gz, pc.rotMat)
        }

        // 映射：槽位坐标 -> 模板出厂标准块
        val templateByHome = HashMap<Long, com.kube.magcube.core.model.CubiePiece>(template.pieces.size * 2)
        for (pc in template.pieces) {
            templateByHome[packCoord(pc.homeGx, pc.homeGy, pc.homeGz)] = pc
        }

        val relModel = PuzzleModel(pid)
        relModel.pieces.clear()

        for (curPc in curModel.pieces) {
            val homeKey = packCoord(curPc.homeGx, curPc.homeGy, curPc.homeGz)
            val tgtInfo = tgtByHome[homeKey] ?: return null
            val relBase = templateByHome[packCoord(tgtInfo.gx, tgtInfo.gy, tgtInfo.gz)] ?: return null

            val relPiece = relBase.copy()
            relPiece.gx = curPc.gx
            relPiece.gy = curPc.gy
            relPiece.gz = curPc.gz
            relPiece.rotMat = IntOrtho.mulMat(curPc.rotMat, transposeMat3(tgtInfo.rotMat))
            relPiece.syncRenderTransform(relModel.unit)
            relModel.pieces.add(relPiece)
        }

        return relModel.exportStandardState()
    }

    /**
     * 迭代不动点化简：合并所有相邻同面及跨对立面可交换步，直到序列长度与内容完全收敛。
     */
    fun simplifyFully(moves: List<Move>): List<Move> {
        var cur = moves
        while (true) {
            val next = MoveNotation.simplify(cur)
            if (next == cur) return next
            cur = next
        }
    }

    private fun verifySolution(
        startState: StandardCubeState,
        moves: List<Move>,
        targetState: StandardCubeState
    ): Boolean {
        val model = PuzzleModel(startState.puzzleId)
        if (!model.loadFromStandardState(startState)) return false
        model.applyMoves(moves)
        return isMatchingTarget(model.exportStandardState(), targetState)
    }

    /**
     * 校验 actual 是否与目标花式 target 一致：
     * - 3×3：按各自身中心色归一化为 Kociemba 54 格串后严格相等（兼容任意中心朝向的 3×3）。
     * - 2×2 / Void：无固定中心块，支持精确一致、24 向右手色系重映射一致（对应 Void 虚拟中心 90° 奇偶消解后的同款花式）
     *   或 24 向整体刚体旋转同构。
     */
    internal fun isMatchingTarget(
        actual: StandardCubeState,
        target: StandardCubeState
    ): Boolean {
        if (actual.puzzleId != target.puzzleId) return false
        if (actual.puzzleId == PuzzleId.CUBE_3X3) {
            return actual.toKociembaString() == target.toKociembaString()
        }
        if (exactFacesEqual(actual, target)) return true

        // 1. 检查 24 向右手色系重映射（在旋转后的纯色朝向下施加同一花式公式的结果）
        for (rot in IntOrtho.ALL_24_ROTATIONS) {
            if (matchesUnderColorRotation(actual, target, rot)) return true
        }

        // 2. 检查 24 向整体刚体空间旋转同构
        val pid = target.puzzleId
        val baseModel = PuzzleModel(pid)
        if (!baseModel.loadFromStandardState(target)) return false

        for (rot in IntOrtho.ALL_24_ROTATIONS) {
            val rotated = baseModel.copy()
            for (pc in rotated.pieces) {
                val np = IntOrtho.mulVec(rot, pc.gx, pc.gy, pc.gz)
                pc.gx = np[0]
                pc.gy = np[1]
                pc.gz = np[2]
                pc.rotMat = IntOrtho.mulMat(rot, pc.rotMat)
                pc.syncRenderTransform(rotated.unit)
            }
            if (exactFacesEqual(actual, rotated.exportStandardState())) {
                return true
            }
        }
        return false
    }

    private fun matchesUnderColorRotation(
        actual: StandardCubeState,
        target: StandardCubeState,
        rot: IntArray
    ): Boolean {
        val colorMap = arrayOfNulls<com.kube.magcube.core.model.StickerColor>(6)
        for (sc in com.kube.magcube.core.model.StickerColor.entries) {
            val hf = sc.homeFace
            val nv = IntOrtho.mulVec(rot, hf.ax, hf.ay, hf.az)
            val mappedFace = faceFromUnitNormal(nv[0], nv[1], nv[2]) ?: return false
            colorMap[sc.ordinal] = mappedFace.defaultColor
        }
        for (face in Face.STANDARD_ORDER) {
            val aList = actual.faces[face] ?: return false
            val tList = target.faces[face] ?: return false
            if (aList.size != tList.size) return false
            for (i in aList.indices) {
                val ac = aList[i]
                val tc = tList[i]
                if (ac == null && tc == null) continue
                if (ac == null || tc == null) return false
                if (colorMap[tc.ordinal] != ac) return false
            }
        }
        return true
    }

    private fun faceFromUnitNormal(nx: Int, ny: Int, nz: Int): Face? = when {
        nx == 1 -> Face.R
        nx == -1 -> Face.L
        ny == 1 -> Face.U
        ny == -1 -> Face.D
        nz == 1 -> Face.F
        nz == -1 -> Face.B
        else -> null
    }

    private fun exactFacesEqual(a: StandardCubeState, b: StandardCubeState): Boolean {
        for (face in Face.STANDARD_ORDER) {
            if (a.faces[face] != b.faces[face]) return false
        }
        return true
    }

    private fun transposeMat3(m: IntArray): IntArray = intArrayOf(
        m[0], m[3], m[6],
        m[1], m[4], m[7],
        m[2], m[5], m[8]
    )

    private fun packCoord(gx: Int, gy: Int, gz: Int): Long =
        ((gx + 16).toLong() shl 16) or ((gy + 16).toLong() shl 8) or (gz + 16).toLong()
}
