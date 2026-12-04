package com.kube.magcube.core.solver

import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.Move
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.StandardCubeState
import com.kube.magcube.core.model.StickerColor

/**
 * 3×2×1（Floppy 3×2×1）离线最优求解器：整数编码全图 BFS。
 * 严格禁绝 U/D，仅允许 {R2, L2, F2, B2} 4 步。
 *
 * 状态编码：state = cornerPerm4 (0..23) * 64 + flipMask6 (0..63)，共 1536 槽位（仅 192 可达态）。
 */
object Solver3x2x1 {

    private const val TOTAL_STATES = 24 * 64
    private val FACT4 = intArrayOf(1, 1, 2, 6, 24)

    // 严禁 U/D，仅允许 {R2, L2, F2, B2}
    private val ALLOWED_MOVES = arrayOf(
        Move(Face.R, 2),
        Move(Face.L, 2),
        Move(Face.F, 2),
        Move(Face.B, 2)
    )

    private val dist: ByteArray
    private val moveToGoal: ByteArray

    init {
        dist = ByteArray(TOTAL_STATES) { -1 }
        moveToGoal = ByteArray(TOTAL_STATES) { -1 }
        val q = IntArray(TOTAL_STATES)
        var head = 0
        var tail = 0
        dist[0] = 0
        q[tail++] = 0
        while (head < tail) {
            val cur = q[head++]
            val nd = (dist[cur].toInt() + 1).toByte()
            for (m in 0 until 4) {
                val nxt = stepState(cur, m)
                if (dist[nxt] == (-1).toByte()) {
                    dist[nxt] = nd
                    // 所有动作均为 180° 自逆，因此从 nxt 回到 cur 的第一步即 m
                    moveToGoal[nxt] = m.toByte()
                    q[tail++] = nxt
                }
            }
        }
    }

    fun isReachable(code: Int): Boolean = code in 0 until TOTAL_STATES && dist[code] >= 0

    fun solve(state: StandardCubeState): List<Move>? {
        require(state.puzzleId == PuzzleId.CUBOID_3X2X1)
        val code = decodeState(state) ?: return null
        if (!isReachable(code)) return null

        val out = ArrayList<Move>()
        var cur = code
        while (cur != 0) {
            val m = moveToGoal[cur].toInt()
            if (m < 0) return null
            out.add(ALLOWED_MOVES[m])
            cur = stepState(cur, m)
        }
        return out
    }

    /**
     * 解码 3×2×1 标准色态为整数状态码；若存在非法/重复块返回 null。
     *
     * 槽位布局 (nx=3, ny=1, nz=2):
     * 角 0: (0,0,0) LB => U=u[0], D=d[3], X=l[0], Z=b[2] (初始 O, B)
     * 角 1: (2,0,0) RB => U=u[2], D=d[5], X=r[1], Z=b[0] (初始 R, B)
     * 角 2: (0,0,1) LF => U=u[3], D=d[0], X=l[1], Z=f[0] (初始 O, G)
     * 角 3: (2,0,1) RF => U=u[5], D=d[2], X=r[0], Z=f[2] (初始 R, G)
     * 棱 4: (1,0,0) MB => U=u[1], D=d[4], Z=b[1] (初始 B)
     * 棱 5: (1,0,1) MF => U=u[4], D=d[1], Z=f[1] (初始 G)
     */
    fun decodeState(state: StandardCubeState): Int? {
        val u = state.faces[Face.U] ?: return null
        val r = state.faces[Face.R] ?: return null
        val f = state.faces[Face.F] ?: return null
        val d = state.faces[Face.D] ?: return null
        val l = state.faces[Face.L] ?: return null
        val b = state.faces[Face.B] ?: return null
        if (u.size != 6 || d.size != 6 || r.size != 2 || l.size != 2 || f.size != 3 || b.size != 3) return null

        val cornerSlots = arrayOf(
            arrayOf(u[0], d[3], l[0], b[2]),
            arrayOf(u[2], d[5], r[1], b[0]),
            arrayOf(u[3], d[0], l[1], f[0]),
            arrayOf(u[5], d[2], r[0], f[2])
        )
        val perm = IntArray(4)
        val seen = BooleanArray(4)
        var flipMask = 0

        for (i in 0 until 4) {
            val cu = cornerSlots[i][0] ?: return null
            val cd = cornerSlots[i][1] ?: return null
            val cx = cornerSlots[i][2] ?: return null
            val cz = cornerSlots[i][3] ?: return null
            val flipped = when {
                cu == StickerColor.W && cd == StickerColor.Y -> 0
                cu == StickerColor.Y && cd == StickerColor.W -> 1
                else -> return null
            }
            val pieceId = when {
                cx == StickerColor.O && cz == StickerColor.B -> 0
                cx == StickerColor.R && cz == StickerColor.B -> 1
                cx == StickerColor.O && cz == StickerColor.G -> 2
                cx == StickerColor.R && cz == StickerColor.G -> 3
                else -> return null
            }
            if (seen[pieceId]) return null
            seen[pieceId] = true
            perm[i] = pieceId
            if (flipped == 1) flipMask = flipMask or (1 shl i)
        }

        // 校验 2 个中棱块 (MB=4, MF=5)
        val mbU = u[1] ?: return null; val mbD = d[4] ?: return null; val mbZ = b[1] ?: return null
        if (mbZ != StickerColor.B) return null
        val mbFlip = when {
            mbU == StickerColor.W && mbD == StickerColor.Y -> 0
            mbU == StickerColor.Y && mbD == StickerColor.W -> 1
            else -> return null
        }
        if (mbFlip == 1) flipMask = flipMask or (1 shl 4)

        val mfU = u[4] ?: return null; val mfD = d[1] ?: return null; val mfZ = f[1] ?: return null
        if (mfZ != StickerColor.G) return null
        val mfFlip = when {
            mfU == StickerColor.W && mfD == StickerColor.Y -> 0
            mfU == StickerColor.Y && mfD == StickerColor.W -> 1
            else -> return null
        }
        if (mfFlip == 1) flipMask = flipMask or (1 shl 5)

        return encodePerm4(perm) * 64 + flipMask
    }

    private fun stepState(code: Int, m: Int): Int {
        val perm = IntArray(4)
        decodePerm4(code / 64, perm)
        var flip = code and 63

        fun swapCornerAndFlip(a: Int, b: Int) {
            val t = perm[a]; perm[a] = perm[b]; perm[b] = t
            val fa = (flip ushr a) and 1
            val fb = (flip ushr b) and 1
            // 交换两个槽位的翻转态并各自取反
            flip = flip and ((1 shl a) or (1 shl b)).inv()
            if (fb == 0) flip = flip or (1 shl a)
            if (fa == 0) flip = flip or (1 shl b)
        }

        when (m) {
            0 -> swapCornerAndFlip(1, 3) // R2
            1 -> swapCornerAndFlip(0, 2) // L2
            2 -> { swapCornerAndFlip(2, 3); flip = flip xor (1 shl 5) } // F2
            3 -> { swapCornerAndFlip(0, 1); flip = flip xor (1 shl 4) } // B2
        }
        return encodePerm4(perm) * 64 + flip
    }

    private fun encodePerm4(p: IntArray): Int {
        var idx = 0
        for (i in 0 until 3) {
            var smaller = 0
            for (j in i + 1 until 4) if (p[j] < p[i]) smaller++
            idx = idx * (4 - i) + smaller
        }
        return idx
    }

    private fun decodePerm4(idx: Int, out: IntArray) {
        val used = BooleanArray(4)
        var rem = idx
        for (i in 0 until 4) {
            val f = FACT4[3 - i]
            val q = rem / f
            rem %= f
            var cnt = 0
            for (v in 0 until 4) {
                if (!used[v]) {
                    if (cnt == q) {
                        out[i] = v; used[v] = true; break
                    }
                    cnt++
                }
            }
        }
    }
}
