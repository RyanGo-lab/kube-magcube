package com.kube.magcube.core.solver

import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.Move
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.StandardCubeState
import com.kube.magcube.core.model.StickerColor
import java.util.Arrays

/**
 * 2×2×2 离线最优求解器：整数编码 IDA*（固定 DBL 角块，仅允许 {U, R, F}，保证 ≤11 步最优解）。
 *
 * 活动 7 角索引：
 * 0: URF, 1: UFL, 2: ULB, 3: UBR, 4: DFR, 5: DLF, 6: DRB
 * 固定参考角：DBL（以当前占据 DBL 槽位的块的三色建立动态参考系，支持任意 6 面打乱态还原为 6 面纯色）。
 */
object Solver2x2 {

    private const val N_PERM = 5040 // 7!
    private const val N_ORI = 729   // 3^6
    private val FACT7 = intArrayOf(1, 1, 2, 6, 24, 120, 720, 5040)

    // 9 个允许步：{U, U2, U', R, R2, R', F, F2, F'}
    private val MOVES: Array<Move> = arrayOf(
        Move(Face.U, 1), Move(Face.U, 2), Move(Face.U, 3),
        Move(Face.R, 1), Move(Face.R, 2), Move(Face.R, 3),
        Move(Face.F, 1), Move(Face.F, 2), Move(Face.F, 3)
    )

    // 3 个基元步（U, R, F 顺时针 90°）对 7 个活动角的作用：new[i] = old[p[i]], ori' = (oldOri[p[i]] + d[i]) % 3
    private val BASE_P = arrayOf(
        // U: URF<-UBR(3), UFL<-URF(0), ULB<-UFL(1), UBR<-ULB(2)
        intArrayOf(3, 0, 1, 2, 4, 5, 6),
        // R: URF<-DFR(4), UBR<-URF(0), DRB(6)<-UBR(3), DFR(4)<-DRB(6)
        intArrayOf(4, 1, 2, 0, 6, 5, 3),
        // F: URF<-UFL(1), UFL<-DLF(5), DFR<-URF(0), DLF<-DFR(4)
        intArrayOf(1, 5, 2, 3, 0, 4, 6)
    )
    private val BASE_O = arrayOf(
        intArrayOf(0, 0, 0, 0, 0, 0, 0),
        intArrayOf(2, 0, 0, 1, 1, 0, 2),
        intArrayOf(1, 2, 0, 0, 2, 1, 0)
    )

    private val permMove: IntArray by lazy { buildPermMove() }
    private val oriMove: ShortArray by lazy { buildOriMove() }
    private val permDist: ByteArray by lazy { buildDistTable(N_PERM, 9) { s, m -> permMove[s * 9 + m] } }
    private val oriDist: ByteArray by lazy { buildDistTable(N_ORI, 9) { s, m -> oriMove[s * 9 + m].toInt() } }

    fun solve(state: StandardCubeState): List<Move>? {
        require(state.puzzleId == PuzzleId.CUBE_2X2)
        if (!StateValidator.validate(state).isValid) return null

        val u = state.faces[Face.U]!!
        val r = state.faces[Face.R]!!
        val f = state.faces[Face.F]!!
        val d = state.faces[Face.D]!!
        val l = state.faces[Face.L]!!
        val b = state.faces[Face.B]!!

        // 读取固定角 DBL (d[2], b[3], l[2]) 建立动态色系：该角三色即为目标 (D, B, L)
        val colD = d[2]!!
        val colB = b[3]!!
        val colL = l[2]!!
        val colU = oppositeColor(colD)
        val colF = oppositeColor(colB)
        val colR = oppositeColor(colL)

        // 按动态参考色定义 7 个活动目标角 (顺时针 U/D 起首)
        val targetCorners = arrayOf(
            arrayOf(colU, colR, colF), // 0: URF
            arrayOf(colU, colF, colL), // 1: UFL
            arrayOf(colU, colL, colB), // 2: ULB
            arrayOf(colU, colB, colR), // 3: UBR
            arrayOf(colD, colF, colR), // 4: DFR
            arrayOf(colD, colL, colF), // 5: DLF
            arrayOf(colD, colR, colB)  // 6: DRB
        )

        val slots = arrayOf(
            arrayOf(u[3]!!, r[0]!!, f[1]!!), // 0: URF
            arrayOf(u[2]!!, f[0]!!, l[1]!!), // 1: UFL
            arrayOf(u[0]!!, l[0]!!, b[1]!!), // 2: ULB
            arrayOf(u[1]!!, b[0]!!, r[1]!!), // 3: UBR
            arrayOf(d[1]!!, f[3]!!, r[2]!!), // 4: DFR
            arrayOf(d[0]!!, l[3]!!, f[2]!!), // 5: DLF
            arrayOf(d[3]!!, r[3]!!, b[2]!!)  // 6: DRB
        )

        val perm = IntArray(7)
        val ori = IntArray(7)
        val seen = BooleanArray(7)
        for (i in 0 until 7) {
            val s = slots[i]
            var matched = -1
            var matchedOri = -1
            for (o in 0 until 3) {
                val c0 = s[o]; val c1 = s[(o + 1) % 3]; val c2 = s[(o + 2) % 3]
                for (j in 0 until 7) {
                    if (c0 == targetCorners[j][0] && c1 == targetCorners[j][1] && c2 == targetCorners[j][2]) {
                        matched = j; matchedOri = o; break
                    }
                }
                if (matched != -1) break
            }
            if (matched == -1 || seen[matched]) return null
            seen[matched] = true
            perm[i] = matched
            ori[i] = matchedOri
        }

        val startP = encodePerm7(perm)
        val startO = encodeOri7(ori)
        if (startP == 0 && startO == 0) return emptyList()

        // 触发懒加载建表
        val pMove = permMove
        val oMove = oriMove
        val pDist = permDist
        val oDist = oriDist

        val path = IntArray(12)
        val minBound = maxOf(pDist[startP].toInt(), oDist[startO].toInt())
        for (maxDepth in minBound..11) {
            if (idaSearch(startP, startO, maxDepth, -1, 0, path, pMove, oMove, pDist, oDist)) {
                return (0 until maxDepth).map { MOVES[path[it]] }
            }
        }
        return null
    }

    private fun idaSearch(
        p: Int,
        o: Int,
        rem: Int,
        lastFace: Int,
        depth: Int,
        path: IntArray,
        pMove: IntArray,
        oMove: ShortArray,
        pDist: ByteArray,
        oDist: ByteArray
    ): Boolean {
        val h1 = pDist[p].toInt()
        val h2 = oDist[o].toInt()
        val h = if (h1 > h2) h1 else h2
        if (h > rem) return false
        if (rem == 0) return p == 0 && o == 0

        val pOff = p * 9
        val oOff = o * 9
        for (face in 0 until 3) {
            if (face == lastFace) continue
            val base = face * 3
            for (t in 0 until 3) {
                val m = base + t
                path[depth] = m
                if (idaSearch(
                        pMove[pOff + m],
                        oMove[oOff + m].toInt(),
                        rem - 1,
                        face,
                        depth + 1,
                        path,
                        pMove,
                        oMove,
                        pDist,
                        oDist
                    )
                ) {
                    return true
                }
            }
        }
        return false
    }

    private fun oppositeColor(c: StickerColor): StickerColor = when (c) {
        StickerColor.W -> StickerColor.Y
        StickerColor.Y -> StickerColor.W
        StickerColor.R -> StickerColor.O
        StickerColor.O -> StickerColor.R
        StickerColor.G -> StickerColor.B
        StickerColor.B -> StickerColor.G
    }

    private fun encodePerm7(p: IntArray): Int {
        var idx = 0
        for (i in 0 until 6) {
            var smaller = 0
            for (j in i + 1 until 7) if (p[j] < p[i]) smaller++
            idx = idx * (7 - i) + smaller
        }
        return idx
    }

    private fun decodePerm7(idx: Int, out: IntArray) {
        val used = BooleanArray(7)
        var rem = idx
        for (i in 0 until 7) {
            val f = FACT7[6 - i]
            val q = rem / f
            rem %= f
            var cnt = 0
            for (v in 0 until 7) {
                if (!used[v]) {
                    if (cnt == q) {
                        out[i] = v; used[v] = true; break
                    }
                    cnt++
                }
            }
        }
    }

    private fun encodeOri7(o: IntArray): Int {
        var idx = 0
        for (i in 0 until 6) idx = idx * 3 + o[i]
        return idx
    }

    private fun decodeOri7(idx: Int, out: IntArray) {
        var rem = idx
        var sum = 0
        for (i in 5 downTo 0) {
            out[i] = rem % 3
            sum += out[i]
            rem /= 3
        }
        out[6] = (3 - sum % 3) % 3
    }

    private fun buildPermMove(): IntArray {
        val table = IntArray(N_PERM * 9)
        val cur = IntArray(7)
        val tmp = IntArray(7)
        val nxt = IntArray(7)
        for (s in 0 until N_PERM) {
            decodePerm7(s, cur)
            for (face in 0 until 3) {
                val bp = BASE_P[face]
                System.arraycopy(cur, 0, tmp, 0, 7)
                for (t in 0 until 3) {
                    for (i in 0 until 7) nxt[i] = tmp[bp[i]]
                    table[s * 9 + face * 3 + t] = encodePerm7(nxt)
                    System.arraycopy(nxt, 0, tmp, 0, 7)
                }
            }
        }
        return table
    }

    private fun buildOriMove(): ShortArray {
        val table = ShortArray(N_ORI * 9)
        val cur = IntArray(7)
        val tmp = IntArray(7)
        val nxt = IntArray(7)
        for (s in 0 until N_ORI) {
            decodeOri7(s, cur)
            for (face in 0 until 3) {
                val bp = BASE_P[face]
                val bo = BASE_O[face]
                System.arraycopy(cur, 0, tmp, 0, 7)
                for (t in 0 until 3) {
                    for (i in 0 until 7) nxt[i] = (tmp[bp[i]] + bo[i]) % 3
                    table[s * 9 + face * 3 + t] = encodeOri7(nxt).toShort()
                    System.arraycopy(nxt, 0, tmp, 0, 7)
                }
            }
        }
        return table
    }

    private inline fun buildDistTable(nStates: Int, nMoves: Int, transition: (Int, Int) -> Int): ByteArray {
        val dist = ByteArray(nStates) { -1 }
        val q = IntArray(nStates)
        var head = 0
        var tail = 0
        dist[0] = 0
        q[tail++] = 0
        while (head < tail) {
            val cur = q[head++]
            val nd = (dist[cur].toInt() + 1).toByte()
            for (m in 0 until nMoves) {
                val nxt = transition(cur, m)
                if (dist[nxt] == (-1).toByte()) {
                    dist[nxt] = nd
                    q[tail++] = nxt
                }
            }
        }
        return dist
    }
}
