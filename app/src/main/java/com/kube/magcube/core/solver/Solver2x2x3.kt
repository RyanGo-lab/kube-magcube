package com.kube.magcube.core.solver

import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.Move
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.StandardCubeState
import com.kube.magcube.core.model.StickerColor
import java.util.Arrays

/**
 * 2×2×3（Tower Cube）离线最优求解器：整数编码双向 BFS（≤14 步最优解）。
 *
 * 状态空间：8 角置换 (40320) × 中层 4 棱置换 (24) = 967,680 态，编码为单个 Int。
 * 允许步集（10 步）：U, U2, U', D, D2, D', R2, L2, F2, B2。
 */
object Solver2x2x3 {

    private const val N_CORNER = 40320 // 8!
    private const val N_MID = 24       // 4!
    private const val TOTAL_STATES = N_CORNER * N_MID // 967,680

    private val FACT8 = intArrayOf(1, 1, 2, 6, 24, 120, 720, 5040, 40320)
    private val FACT4 = intArrayOf(1, 1, 2, 6, 24)

    // 10 个合法步
    private val MOVES = arrayOf(
        Move(Face.U, 1), Move(Face.U, 2), Move(Face.U, 3),
        Move(Face.D, 1), Move(Face.D, 2), Move(Face.D, 3),
        Move(Face.R, 2), Move(Face.L, 2), Move(Face.F, 2), Move(Face.B, 2)
    )
    private val INV_MOVE = intArrayOf(2, 1, 0, 5, 4, 3, 6, 7, 8, 9)
    // 用于同面/对立面剪枝的轴分组：U=0, D=1, R=2, L=3, F=4, B=5
    private val MOVE_FACE = intArrayOf(0, 0, 0, 1, 1, 1, 2, 3, 4, 5)

    // 8 角序: 0:URF, 1:UFL, 2:ULB, 3:UBR, 4:DFR, 5:DLF, 6:DBL, 7:DRB
    private val CORNER_PERMS: Array<IntArray> = arrayOf(
        intArrayOf(3, 0, 1, 2, 4, 5, 6, 7), // U
        intArrayOf(2, 3, 0, 1, 4, 5, 6, 7), // U2
        intArrayOf(1, 2, 3, 0, 4, 5, 6, 7), // U'
        intArrayOf(0, 1, 2, 3, 5, 6, 7, 4), // D
        intArrayOf(0, 1, 2, 3, 6, 7, 4, 5), // D2
        intArrayOf(0, 1, 2, 3, 7, 4, 5, 6), // D'
        intArrayOf(7, 1, 2, 4, 3, 5, 6, 0), // R2: 0<->7, 3<->4
        intArrayOf(0, 6, 5, 3, 4, 2, 1, 7), // L2: 1<->6, 2<->5
        intArrayOf(5, 4, 2, 3, 1, 0, 6, 7), // F2: 0<->5, 1<->4
        intArrayOf(0, 1, 7, 6, 4, 5, 3, 2)  // B2: 2<->7, 3<->6
    )

    // 中层 4 棱序: 0:FR, 1:FL, 2:BL, 3:BR
    private val MID_PERMS: Array<IntArray> = arrayOf(
        intArrayOf(0, 1, 2, 3), // U
        intArrayOf(0, 1, 2, 3), // U2
        intArrayOf(0, 1, 2, 3), // U'
        intArrayOf(0, 1, 2, 3), // D
        intArrayOf(0, 1, 2, 3), // D2
        intArrayOf(0, 1, 2, 3), // D'
        intArrayOf(3, 1, 2, 0), // R2: FR(0)<->BR(3)
        intArrayOf(0, 2, 1, 3), // L2: FL(1)<->BL(2)
        intArrayOf(1, 0, 2, 3), // F2: FR(0)<->FL(1)
        intArrayOf(0, 1, 3, 2)  // B2: BL(2)<->BR(3)
    )

    // 预计算角块与中层棱转移表（1.6MB 整数数组，建表 <15ms，支撑毫秒级双向 BFS）
    private val cornerMoveTable: IntArray by lazy { buildPermMoveTable(N_CORNER, 8, CORNER_PERMS) }
    private val midMoveTable: ByteArray by lazy { buildMidMoveTable() }

    fun solve(state: StandardCubeState): List<Move>? {
        require(state.puzzleId == PuzzleId.CUBOID_2X2X3)
        val (startCode, vr) = decodeStateWithDiagnostics(state)
        if (!vr.isValid || startCode < 0) return null
        if (startCode == 0) return emptyList()

        val cMove = cornerMoveTable
        val mMove = midMoveTable

        // 双向 BFS：使用紧凑的 HashMap（每轮仅展开几千个状态，无需每次分配 4MB 数组）
        val fParent = HashMap<Int, Int>(4096)
        val fMove = HashMap<Int, Int>(4096)
        val bParent = HashMap<Int, Int>(4096)
        val bMove = HashMap<Int, Int>(4096)

        fParent[startCode] = -1
        fMove[startCode] = -1
        bParent[0] = -1
        bMove[0] = -1

        var fFront = ArrayList<Int>(256).apply { add(startCode) }
        var bFront = ArrayList<Int>(256).apply { add(0) }

        for (step in 0 until 15) {
            val expandForward = fFront.size <= bFront.size
            val front = if (expandForward) fFront else bFront
            val myParent = if (expandForward) fParent else bParent
            val myMove = if (expandForward) fMove else bMove
            val otherParent = if (expandForward) bParent else fParent
            val nextFront = ArrayList<Int>(front.size * 6)

            for (cur in front) {
                val lastM = myMove[cur] ?: -1
                val lastF = if (lastM >= 0) MOVE_FACE[lastM] else -1
                val c = cur / N_MID
                val e = cur % N_MID
                val cOff = c * 10
                val eOff = e * 10

                for (m in 0 until 10) {
                    val f = MOVE_FACE[m]
                    if (f == lastF) continue
                    // 对立面规范顺序剪枝：D 后不接 U，L 后不接 R，B 后不接 F
                    if ((lastF == 1 && f == 0) || (lastF == 3 && f == 2) || (lastF == 5 && f == 4)) continue

                    val nxt = cMove[cOff + m] * N_MID + (mMove[eOff + m].toInt() and 0xFF)
                    if (myParent.containsKey(nxt)) continue

                    myParent[nxt] = cur
                    myMove[nxt] = m

                    if (otherParent.containsKey(nxt)) {
                        return reconstructPath(nxt, fParent, fMove, bParent, bMove)
                    }
                    nextFront.add(nxt)
                }
            }
            if (expandForward) fFront = nextFront else bFront = nextFront
            if (nextFront.isEmpty()) break
        }
        return null
    }

    private fun reconstructPath(
        meet: Int,
        fParent: Map<Int, Int>,
        fMove: Map<Int, Int>,
        bParent: Map<Int, Int>,
        bMove: Map<Int, Int>
    ): List<Move> {
        val left = ArrayList<Move>()
        var cur = meet
        while (true) {
            val m = fMove[cur] ?: -1
            if (m < 0) break
            left.add(MOVES[m])
            cur = fParent[cur] ?: break
        }
        left.reverse()

        cur = meet
        while (true) {
            val m = bMove[cur] ?: -1
            if (m < 0) break
            // 反向搜索从 goal 出发走 m 到达 cur，因此从 cur 回 goal 走 INV_MOVE[m]
            left.add(MOVES[INV_MOVE[m]])
            cur = bParent[cur] ?: break
        }
        return left
    }

    /**
     * 解码 2×2×3 标准色态并返回详细物理诊断。
     */
    fun decodeStateWithDiagnostics(state: StandardCubeState): Pair<Int, ValidationResult> {
        val u = state.faces[Face.U] ?: return -1 to ValidationResult(false, ValidationErrorType.INCOMPLETE_STATE, "缺少 U 面")
        val r = state.faces[Face.R] ?: return -1 to ValidationResult(false, ValidationErrorType.INCOMPLETE_STATE, "缺少 R 面")
        val f = state.faces[Face.F] ?: return -1 to ValidationResult(false, ValidationErrorType.INCOMPLETE_STATE, "缺少 F 面")
        val d = state.faces[Face.D] ?: return -1 to ValidationResult(false, ValidationErrorType.INCOMPLETE_STATE, "缺少 D 面")
        val l = state.faces[Face.L] ?: return -1 to ValidationResult(false, ValidationErrorType.INCOMPLETE_STATE, "缺少 L 面")
        val b = state.faces[Face.B] ?: return -1 to ValidationResult(false, ValidationErrorType.INCOMPLETE_STATE, "缺少 B 面")

        // 8 个顶底角块 (U/D 面颜色必须在第 0 位，且仅可为 W 或 Y)
        val cornerSlots = arrayOf(
            arrayOf(u[3]!!, r[0]!!, f[1]!!), // 0: URF
            arrayOf(u[2]!!, f[0]!!, l[1]!!), // 1: UFL
            arrayOf(u[0]!!, l[0]!!, b[1]!!), // 2: ULB
            arrayOf(u[1]!!, b[0]!!, r[1]!!), // 3: UBR
            arrayOf(d[1]!!, f[5]!!, r[4]!!), // 4: DFR
            arrayOf(d[0]!!, l[5]!!, f[4]!!), // 5: DLF
            arrayOf(d[2]!!, b[5]!!, l[4]!!), // 6: DBL
            arrayOf(d[3]!!, r[5]!!, b[4]!!)  // 7: DRB
        )
        val stdCorners = arrayOf(
            arrayOf(StickerColor.W, StickerColor.R, StickerColor.G),
            arrayOf(StickerColor.W, StickerColor.G, StickerColor.O),
            arrayOf(StickerColor.W, StickerColor.O, StickerColor.B),
            arrayOf(StickerColor.W, StickerColor.B, StickerColor.R),
            arrayOf(StickerColor.Y, StickerColor.G, StickerColor.R),
            arrayOf(StickerColor.Y, StickerColor.O, StickerColor.G),
            arrayOf(StickerColor.Y, StickerColor.B, StickerColor.O),
            arrayOf(StickerColor.Y, StickerColor.R, StickerColor.B)
        )

        val cPerm = IntArray(8)
        val seenC = BooleanArray(8)
        for (i in 0 until 8) {
            val s = cornerSlots[i]
            if (s[0] != StickerColor.W && s[0] != StickerColor.Y) {
                return -1 to ValidationResult(
                    false,
                    ValidationErrorType.CORNER_ORIENTATION_ERROR,
                    "2×2×3 角块朝向异常（槽位 ${i + 1} 的顶/底面不是白或黄色）"
                )
            }
            var matched = -1
            for (j in 0 until 8) {
                if (s[0] == stdCorners[j][0] && s[1] == stdCorners[j][1] && s[2] == stdCorners[j][2]) {
                    matched = j; break
                }
            }
            if (matched == -1) {
                return -1 to ValidationResult(
                    false,
                    ValidationErrorType.INVALID_OR_DUPLICATE_PIECE,
                    "2×2×3 存在非法角块配色（槽位 ${i + 1}）"
                )
            }
            if (seenC[matched]) {
                return -1 to ValidationResult(
                    false,
                    ValidationErrorType.INVALID_OR_DUPLICATE_PIECE,
                    "2×2×3 存在重复角块（角块 #$matched）"
                )
            }
            seenC[matched] = true
            cPerm[i] = matched
        }

        // 中层 4 棱 (Z 侧在前, X 侧在后)：0:FR(G,R), 1:FL(G,O), 2:BL(B,O), 3:BR(B,R)
        val midSlots = arrayOf(
            arrayOf(f[3]!!, r[2]!!), // 0: FR
            arrayOf(f[2]!!, l[3]!!), // 1: FL
            arrayOf(b[3]!!, l[2]!!), // 2: BL
            arrayOf(b[2]!!, r[3]!!)  // 3: BR
        )
        val stdMid = arrayOf(
            arrayOf(StickerColor.G, StickerColor.R),
            arrayOf(StickerColor.G, StickerColor.O),
            arrayOf(StickerColor.B, StickerColor.O),
            arrayOf(StickerColor.B, StickerColor.R)
        )
        val mPerm = IntArray(4)
        val seenM = BooleanArray(4)
        for (i in 0 until 4) {
            val s = midSlots[i]
            var matched = -1
            var flipped = false
            for (j in 0 until 4) {
                if (s[0] == stdMid[j][0] && s[1] == stdMid[j][1]) {
                    matched = j; break
                }
                if (s[0] == stdMid[j][1] && s[1] == stdMid[j][0]) {
                    flipped = true
                }
            }
            if (flipped) {
                return -1 to ValidationResult(
                    false,
                    ValidationErrorType.EDGE_ORIENTATION_ERROR,
                    "2×2×3 中层棱块翻转异常（槽位 ${i + 1}）"
                )
            }
            if (matched == -1 || seenM[matched]) {
                return -1 to ValidationResult(
                    false,
                    ValidationErrorType.INVALID_OR_DUPLICATE_PIECE,
                    "2×2×3 中层存在非法或重复棱块（槽位 ${i + 1}）"
                )
            }
            seenM[matched] = true
            mPerm[i] = matched
        }

        val code = encodePerm(cPerm, 8) * N_MID + encodePerm(mPerm, 4)
        return code to ValidationResult(true)
    }

    private fun encodePerm(p: IntArray, n: Int): Int {
        var idx = 0
        for (i in 0 until n - 1) {
            var smaller = 0
            for (j in i + 1 until n) if (p[j] < p[i]) smaller++
            idx = idx * (n - i) + smaller
        }
        return idx
    }

    private fun decodePerm(idx: Int, out: IntArray, n: Int, facts: IntArray) {
        val used = BooleanArray(n)
        var rem = idx
        for (i in 0 until n) {
            val f = facts[n - 1 - i]
            val q = rem / f
            rem %= f
            var cnt = 0
            for (v in 0 until n) {
                if (!used[v]) {
                    if (cnt == q) {
                        out[i] = v; used[v] = true; break
                    }
                    cnt++
                }
            }
        }
    }

    private fun buildPermMoveTable(nStates: Int, n: Int, movePerms: Array<IntArray>): IntArray {
        val table = IntArray(nStates * 10)
        val cur = IntArray(n)
        val nxt = IntArray(n)
        for (s in 0 until nStates) {
            decodePerm(s, cur, n, FACT8)
            for (m in 0 until 10) {
                val mp = movePerms[m]
                for (i in 0 until n) nxt[i] = cur[mp[i]]
                table[s * 10 + m] = encodePerm(nxt, n)
            }
        }
        return table
    }

    private fun buildMidMoveTable(): ByteArray {
        val table = ByteArray(N_MID * 10)
        val cur = IntArray(4)
        val nxt = IntArray(4)
        for (s in 0 until N_MID) {
            decodePerm(s, cur, 4, FACT4)
            for (m in 0 until 10) {
                val mp = MID_PERMS[m]
                for (i in 0 until 4) nxt[i] = cur[mp[i]]
                table[s * 10 + m] = encodePerm(nxt, 4).toByte()
            }
        }
        return table
    }
}
