package com.kube.magcube.core.solver

import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.Move
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.StandardCubeState
import com.kube.magcube.core.model.StickerColor
import java.util.Arrays

/**
 * 3×3×2（Domino Cube）离线二阶段真求解器（防 OOM，内存 < 300KB，毫秒级必出 ≤18 步真解）。
 *
 * 严格物理红线：角块置换奇偶与棱块置换奇偶完全互相独立，严禁绑定奇偶校验！
 *
 * 数学架构（已通过脚本精确验证满射）：
 * - 全群 G0 = <U, U2, U', D, D2, D', R2, L2, F2, B2>，阶数 8! × 8! = 1,625,702,400。
 * - 子群 G1 = <U2, D2, R2, L2, F2, B2>，精确阶数 |G1| = 96 × 24 × 24 = 55,296（最大深度 12）。
 * - Phase 1（G0 -> G1）：角块右陪集 (40320/96 = 420) × FB 棱组位置组合 (C(8,4) = 70) = 29,400 态精确表！
 * - Phase 2（G1 -> I）：55,296 态精确全图 BFS 表！
 */
object Solver3x3x2 {

    private const val N_PERM8 = 40320
    private const val N_G1_CORNER = 96
    private const val N_COSET = 420
    private const val N_ESLICE = 70
    private const val N_PHASE1 = N_COSET * N_ESLICE // 29,400
    private const val N_PHASE2 = N_G1_CORNER * 24 * 24 // 55,296

    private val FACT8 = intArrayOf(1, 1, 2, 6, 24, 120, 720, 5040, 40320)
    private val FACT4 = intArrayOf(1, 1, 2, 6, 24)
    private val CNK = Array(9) { IntArray(9) }.apply {
        for (n in 0..8) {
            this[n][0] = 1; this[n][n] = 1
            for (k in 1 until n) this[n][k] = this[n - 1][k - 1] + this[n - 1][k]
        }
    }

    // 10 个合法步
    private val MOVES10 = arrayOf(
        Move(Face.U, 1), Move(Face.U, 2), Move(Face.U, 3),
        Move(Face.D, 1), Move(Face.D, 2), Move(Face.D, 3),
        Move(Face.R, 2), Move(Face.L, 2), Move(Face.F, 2), Move(Face.B, 2)
    )
    private val INV10 = intArrayOf(2, 1, 0, 5, 4, 3, 6, 7, 8, 9)

    // Phase 2 的 6 个步在 MOVES10 中的下标：U2(1), D2(4), R2(6), L2(7), F2(8), B2(9)
    private val G1_MOVE_IDX = intArrayOf(1, 4, 6, 7, 8, 9)

    // 8 角序: 0:URF, 1:UFL, 2:ULB, 3:UBR, 4:DFR, 5:DLF, 6:DBL, 7:DRB
    private val C_PERMS10 = arrayOf(
        intArrayOf(3, 0, 1, 2, 4, 5, 6, 7), // U
        intArrayOf(2, 3, 0, 1, 4, 5, 6, 7), // U2
        intArrayOf(1, 2, 3, 0, 4, 5, 6, 7), // U'
        intArrayOf(0, 1, 2, 3, 5, 6, 7, 4), // D
        intArrayOf(0, 1, 2, 3, 6, 7, 4, 5), // D2
        intArrayOf(0, 1, 2, 3, 7, 4, 5, 6), // D'
        intArrayOf(7, 1, 2, 4, 3, 5, 6, 0), // R2
        intArrayOf(0, 6, 5, 3, 4, 2, 1, 7), // L2
        intArrayOf(5, 4, 2, 3, 1, 0, 6, 7), // F2
        intArrayOf(0, 1, 7, 6, 4, 5, 3, 2)  // B2
    )

    // 8 棱序: 0:UF, 1:UR, 2:UB, 3:UL, 4:DF, 5:DR, 6:DB, 7:DL (偶位 FB 组, 奇位 RL 组)
    private val E_PERMS10 = arrayOf(
        intArrayOf(1, 2, 3, 0, 4, 5, 6, 7), // U
        intArrayOf(2, 3, 0, 1, 4, 5, 6, 7), // U2
        intArrayOf(3, 0, 1, 2, 4, 5, 6, 7), // U'
        intArrayOf(0, 1, 2, 3, 7, 4, 5, 6), // D
        intArrayOf(0, 1, 2, 3, 6, 7, 4, 5), // D2
        intArrayOf(0, 1, 2, 3, 5, 6, 7, 4), // D'
        intArrayOf(0, 5, 2, 3, 4, 1, 6, 7), // R2: UR(1)<->DR(5)
        intArrayOf(0, 1, 2, 7, 4, 5, 6, 3), // L2: UL(3)<->DL(7)
        intArrayOf(4, 1, 2, 3, 0, 5, 6, 7), // F2: UF(0)<->DF(4)
        intArrayOf(0, 1, 6, 3, 4, 5, 2, 7)  // B2: UB(2)<->DB(6)
    )

    private class Tables {
        val permToCoset = ShortArray(N_PERM8) { -1 }
        val permToG1Corner = ByteArray(N_PERM8) { -1 }
        val p1MoveToGoal = ByteArray(N_PHASE1) { -1 }
        val p2MoveToGoal = ByteArray(N_PHASE2) { -1 }
        val g1CornerMove = ByteArray(N_G1_CORNER * 6)
        val fbMove = ByteArray(24 * 6)
        val rlMove = ByteArray(24 * 6)

        init {
            // 1. 生成 C(G1) 的全部 96 个角置换
            val g1CornerPerms = Array(N_G1_CORNER) { IntArray(8) }
            val qC = IntArray(N_G1_CORNER)
            var h = 0; var t = 0
            permToG1Corner[0] = 0
            g1CornerPerms[0] = IntArray(8) { it }
            qC[t++] = 0
            val tmp = IntArray(8)
            val nxt = IntArray(8)
            while (h < t) {
                val cid = qC[h++]
                val baseP = g1CornerPerms[cid]
                for (gm in 0 until 6) {
                    val mp = C_PERMS10[G1_MOVE_IDX[gm]]
                    for (i in 0 until 8) nxt[i] = baseP[mp[i]]
                    val pIdx = encodePerm(nxt, 8)
                    var nCid = permToG1Corner[pIdx].toInt()
                    if (nCid < 0) {
                        nCid = t
                        permToG1Corner[pIdx] = nCid.toByte()
                        g1CornerPerms[nCid] = nxt.copyOf()
                        qC[t++] = nCid
                    }
                    g1CornerMove[cid * 6 + gm] = nCid.toByte()
                }
            }

            // 2. 将全部 40320 个角置换划分为 420 个右陪集 G1 \ S8 (G1 * rep)
            val cosetRep = Array(N_COSET) { IntArray(8) }
            var cosetCnt = 0
            val prod = IntArray(8)
            for (pIdx in 0 until N_PERM8) {
                if (permToCoset[pIdx] >= 0) continue
                val cid = cosetCnt++
                decodePerm(pIdx, tmp, 8, FACT8)
                cosetRep[cid] = tmp.copyOf()
                // 左乘 C(G1) 全部 96 个元素得到完整右陪集 G1 * tmp
                for (g in 0 until N_G1_CORNER) {
                    val gp = g1CornerPerms[g]
                    for (i in 0 until 8) prod[i] = gp[tmp[i]]
                    permToCoset[encodePerm(prod, 8)] = cid.toShort()
                }
            }

            // 3. 构建 cosetMove[420][10] 与 eSliceMove[70][10]
            val cosetMove = ShortArray(N_COSET * 10)
            for (cid in 0 until N_COSET) {
                val rep = cosetRep[cid]
                for (m in 0 until 10) {
                    val mp = C_PERMS10[m]
                    for (i in 0 until 8) nxt[i] = rep[mp[i]]
                    cosetMove[cid * 10 + m] = permToCoset[encodePerm(nxt, 8)]
                }
            }

            val eSliceMove = ByteArray(N_ESLICE * 10)
            val mask = BooleanArray(8)
            val nMask = BooleanArray(8)
            for (sl in 0 until N_ESLICE) {
                decodeSlice4of8(sl, mask)
                for (m in 0 until 10) {
                    val mp = E_PERMS10[m]
                    for (i in 0 until 8) nMask[i] = mask[mp[i]]
                    eSliceMove[sl * 10 + m] = encodeSlice4of8(nMask).toByte()
                }
            }

            // 4. Phase 1 全图精确 BFS（目标态：coset=0 且 FB 棱在 {0,2,4,6}）
            val solvedSlice = encodeSlice4of8(booleanArrayOf(true, false, true, false, true, false, true, false))
            val goal1 = 0 * N_ESLICE + solvedSlice
            val p1Dist = ByteArray(N_PHASE1) { -1 }
            val q1 = IntArray(N_PHASE1)
            var h1 = 0; var t1 = 0
            p1Dist[goal1] = 0
            q1[t1++] = goal1
            while (h1 < t1) {
                val cur = q1[h1++]
                val nd = (p1Dist[cur].toInt() + 1).toByte()
                val cc = cur / N_ESLICE
                val sl = cur % N_ESLICE
                for (m in 0 until 10) {
                    val ncc = cosetMove[cc * 10 + m].toInt()
                    val nsl = eSliceMove[sl * 10 + m].toInt() and 0xFF
                    val ns = ncc * N_ESLICE + nsl
                    if (p1Dist[ns] == (-1).toByte()) {
                        p1Dist[ns] = nd
                        // 从 cur 经 m 到达 ns，因此从 ns 回到 cur 走 INV10[m]
                        p1MoveToGoal[ns] = INV10[m].toByte()
                        q1[t1++] = ns
                    }
                }
            }

            // 5. Phase 2：构建 fbMove[24][6] 与 rlMove[24][6]
            val fbPerms6 = arrayOf(
                intArrayOf(1, 0, 2, 3), // U2: UF(0)<->UB(2) -> sub 0<->1
                intArrayOf(0, 1, 3, 2), // D2: DF(4)<->DB(6) -> sub 2<->3
                intArrayOf(0, 1, 2, 3), // R2
                intArrayOf(0, 1, 2, 3), // L2
                intArrayOf(2, 1, 0, 3), // F2: UF(0)<->DF(4) -> sub 0<->2
                intArrayOf(0, 3, 2, 1)  // B2: UB(2)<->DB(6) -> sub 1<->3
            )
            val rlPerms6 = arrayOf(
                intArrayOf(1, 0, 2, 3), // U2: UR(1)<->UL(3) -> sub 0<->1
                intArrayOf(0, 1, 3, 2), // D2: DR(5)<->DL(7) -> sub 2<->3
                intArrayOf(2, 1, 0, 3), // R2: UR(1)<->DR(5) -> sub 0<->2
                intArrayOf(0, 3, 2, 1), // L2: UL(3)<->DL(7) -> sub 1<->3
                intArrayOf(0, 1, 2, 3), // F2
                intArrayOf(0, 1, 2, 3)  // B2
            )
            val s4 = IntArray(4)
            val n4 = IntArray(4)
            for (idx in 0 until 24) {
                decodePerm(idx, s4, 4, FACT4)
                for (gm in 0 until 6) {
                    val fp = fbPerms6[gm]
                    for (i in 0 until 4) n4[i] = s4[fp[i]]
                    fbMove[idx * 6 + gm] = encodePerm(n4, 4).toByte()

                    val rp = rlPerms6[gm]
                    for (i in 0 until 4) n4[i] = s4[rp[i]]
                    rlMove[idx * 6 + gm] = encodePerm(n4, 4).toByte()
                }
            }

            // 6. Phase 2 全图精确 BFS（55,296 态，所有 G1 动作均为 180° 自逆）
            val p2Dist = ByteArray(N_PHASE2) { -1 }
            val q2 = IntArray(N_PHASE2)
            var h2 = 0; var t2 = 0
            p2Dist[0] = 0
            q2[t2++] = 0
            while (h2 < t2) {
                val cur = q2[h2++]
                val nd = (p2Dist[cur].toInt() + 1).toByte()
                val rl = cur % 24
                val rem = cur / 24
                val fb = rem % 24
                val gc = rem / 24
                for (gm in 0 until 6) {
                    val ngc = g1CornerMove[gc * 6 + gm].toInt() and 0xFF
                    val nfb = fbMove[fb * 6 + gm].toInt() and 0xFF
                    val nrl = rlMove[rl * 6 + gm].toInt() and 0xFF
                    val ns = (ngc * 24 + nfb) * 24 + nrl
                    if (p2Dist[ns] == (-1).toByte()) {
                        p2Dist[ns] = nd
                        p2MoveToGoal[ns] = gm.toByte()
                        q2[t2++] = ns
                    }
                }
            }
        }
    }

    private val tables: Tables by lazy { Tables() }

    /**
     * 物理校验 3×3×2 状态：检查顶底中心、8 角、8 棱（严禁绑定角棱奇偶校验！）。
     */
    fun validateState(state: StandardCubeState): ValidationResult {
        val (_, vr) = decodeCornersAndEdges(state)
        return vr
    }

    fun solve(state: StandardCubeState): List<Move>? {
        require(state.puzzleId == PuzzleId.CUBOID_3X3X2)
        val (ce, vr) = decodeCornersAndEdges(state)
        if (!vr.isValid || ce == null) return null

        val tbl = tables
        val cp = ce.first.copyOf()
        val ep = ce.second.copyOf()
        val out = ArrayList<Move>(20)

        // Phase 1：查精确 BFS 表进入 G1
        val mask = BooleanArray(8)
        while (true) {
            val cIdx = encodePerm(cp, 8)
            val coset = tbl.permToCoset[cIdx].toInt()
            for (i in 0 until 8) mask[i] = (ep[i] and 1) == 0 // 偶号棱 {0,2,4,6} 为 FB 组
            val sl = encodeSlice4of8(mask)
            val s1 = coset * N_ESLICE + sl
            val m = tbl.p1MoveToGoal[s1].toInt()
            if (m < 0) break // 已到达 Phase 1 目标 (coset == 0 且 FB 棱全在偶位)
            out.add(MOVES10[m])
            applyPermInPlace(cp, C_PERMS10[m])
            applyPermInPlace(ep, E_PERMS10[m])
        }

        // Phase 2：查精确 BFS 表在 G1 内归位
        val gc = tbl.permToG1Corner[encodePerm(cp, 8)].toInt() and 0xFF
        val fbArr = intArrayOf(ep[0] / 2, ep[2] / 2, ep[4] / 2, ep[6] / 2)
        val rlArr = intArrayOf((ep[1] - 1) / 2, (ep[3] - 1) / 2, (ep[5] - 1) / 2, (ep[7] - 1) / 2)
        var cur2 = (gc * 24 + encodePerm(fbArr, 4)) * 24 + encodePerm(rlArr, 4)
        while (cur2 != 0) {
            val gm = tbl.p2MoveToGoal[cur2].toInt()
            if (gm < 0) return null
            out.add(MOVES10[G1_MOVE_IDX[gm]])
            val rl = cur2 % 24
            val rem = cur2 / 24
            val fb = rem % 24
            val c = rem / 24
            val nc = tbl.g1CornerMove[c * 6 + gm].toInt() and 0xFF
            val nfb = tbl.fbMove[fb * 6 + gm].toInt() and 0xFF
            val nrl = tbl.rlMove[rl * 6 + gm].toInt() and 0xFF
            cur2 = (nc * 24 + nfb) * 24 + nrl
        }

        return com.kube.magcube.core.model.MoveNotation.simplify(out)
    }

    private fun decodeCornersAndEdges(state: StandardCubeState): Pair<Pair<IntArray, IntArray>?, ValidationResult> {
        val u = state.faces[Face.U] ?: return null to ValidationResult(false, ValidationErrorType.INCOMPLETE_STATE, "缺少 U 面")
        val r = state.faces[Face.R] ?: return null to ValidationResult(false, ValidationErrorType.INCOMPLETE_STATE, "缺少 R 面")
        val f = state.faces[Face.F] ?: return null to ValidationResult(false, ValidationErrorType.INCOMPLETE_STATE, "缺少 F 面")
        val d = state.faces[Face.D] ?: return null to ValidationResult(false, ValidationErrorType.INCOMPLETE_STATE, "缺少 D 面")
        val l = state.faces[Face.L] ?: return null to ValidationResult(false, ValidationErrorType.INCOMPLETE_STATE, "缺少 L 面")
        val b = state.faces[Face.B] ?: return null to ValidationResult(false, ValidationErrorType.INCOMPLETE_STATE, "缺少 B 面")

        if (u[4] != StickerColor.W || d[4] != StickerColor.Y) {
            return null to ValidationResult(
                false,
                ValidationErrorType.INVALID_OR_DUPLICATE_PIECE,
                "3×3×2 顶底中心块颜色必须为顶白(W)、底黄(Y)"
            )
        }

        // 8 角 (顺时针 U/D 起首)
        val cornerSlots = arrayOf(
            arrayOf(u[8]!!, r[0]!!, f[2]!!), // 0: URF
            arrayOf(u[6]!!, f[0]!!, l[2]!!), // 1: UFL
            arrayOf(u[0]!!, l[0]!!, b[2]!!), // 2: ULB
            arrayOf(u[2]!!, b[0]!!, r[2]!!), // 3: UBR
            arrayOf(d[2]!!, f[5]!!, r[3]!!), // 4: DFR
            arrayOf(d[0]!!, l[5]!!, f[3]!!), // 5: DLF
            arrayOf(d[6]!!, b[5]!!, l[3]!!), // 6: DBL
            arrayOf(d[8]!!, r[5]!!, b[3]!!)  // 7: DRB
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
        val cp = IntArray(8)
        val seenC = BooleanArray(8)
        for (i in 0 until 8) {
            val s = cornerSlots[i]
            if (s[0] != StickerColor.W && s[0] != StickerColor.Y) {
                return null to ValidationResult(
                    false,
                    ValidationErrorType.CORNER_ORIENTATION_ERROR,
                    "3×3×2 角块朝向异常（槽位 ${i + 1} 顶/底色错位）"
                )
            }
            var matched = -1
            for (j in 0 until 8) {
                if (s[0] == stdCorners[j][0] && s[1] == stdCorners[j][1] && s[2] == stdCorners[j][2]) {
                    matched = j; break
                }
            }
            if (matched == -1 || seenC[matched]) {
                return null to ValidationResult(
                    false,
                    ValidationErrorType.INVALID_OR_DUPLICATE_PIECE,
                    "3×3×2 存在非法或重复角块（槽位 ${i + 1}）"
                )
            }
            seenC[matched] = true
            cp[i] = matched
        }

        // 8 棱 (U/D 面色在第 0 位)：0:UF, 1:UR, 2:UB, 3:UL, 4:DF, 5:DR, 6:DB, 7:DL
        val edgeSlots = arrayOf(
            arrayOf(u[7]!!, f[1]!!), // 0: UF
            arrayOf(u[5]!!, r[1]!!), // 1: UR
            arrayOf(u[1]!!, b[1]!!), // 2: UB
            arrayOf(u[3]!!, l[1]!!), // 3: UL
            arrayOf(d[1]!!, f[4]!!), // 4: DF
            arrayOf(d[5]!!, r[4]!!), // 5: DR
            arrayOf(d[7]!!, b[4]!!), // 6: DB
            arrayOf(d[3]!!, l[4]!!)  // 7: DL
        )
        val stdEdges = arrayOf(
            arrayOf(StickerColor.W, StickerColor.G),
            arrayOf(StickerColor.W, StickerColor.R),
            arrayOf(StickerColor.W, StickerColor.B),
            arrayOf(StickerColor.W, StickerColor.O),
            arrayOf(StickerColor.Y, StickerColor.G),
            arrayOf(StickerColor.Y, StickerColor.R),
            arrayOf(StickerColor.Y, StickerColor.B),
            arrayOf(StickerColor.Y, StickerColor.O)
        )
        val ep = IntArray(8)
        val seenE = BooleanArray(8)
        for (i in 0 until 8) {
            val s = edgeSlots[i]
            if (s[0] != StickerColor.W && s[0] != StickerColor.Y) {
                return null to ValidationResult(
                    false,
                    ValidationErrorType.EDGE_ORIENTATION_ERROR,
                    "3×3×2 棱块翻转异常（槽位 ${i + 1} 顶/底色翻到了侧面）"
                )
            }
            var matched = -1
            for (j in 0 until 8) {
                if (s[0] == stdEdges[j][0] && s[1] == stdEdges[j][1]) {
                    matched = j; break
                }
            }
            if (matched == -1 || seenE[matched]) {
                return null to ValidationResult(
                    false,
                    ValidationErrorType.INVALID_OR_DUPLICATE_PIECE,
                    "3×3×2 存在非法或重复棱块（槽位 ${i + 1}）"
                )
            }
            seenE[matched] = true
            ep[i] = matched
        }

        // 严禁校验 cornerParity == edgeParity（3×3×2 角棱奇偶完全独立）！
        return (cp to ep) to ValidationResult(true)
    }

    private fun applyPermInPlace(arr: IntArray, perm: IntArray) {
        val copy = arr.copyOf()
        for (i in arr.indices) arr[i] = copy[perm[i]]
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

    private fun encodeSlice4of8(mask: BooleanArray): Int {
        var a = 0
        var x = 0
        for (j in 7 downTo 0) {
            if (mask[j]) {
                a += CNK[7 - j][x + 1]
                x++
            }
        }
        return a
    }

    private fun decodeSlice4of8(idx: Int, out: BooleanArray) {
        Arrays.fill(out, false)
        var a = idx
        var x = 4
        for (j in 0 until 8) {
            if (a - CNK[7 - j][x] >= 0) {
                out[j] = true
                a -= CNK[7 - j][x]
                x--
            }
        }
    }
}
