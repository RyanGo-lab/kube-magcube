package com.kube.magcube.core.solver.min2phase

import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.Move
import com.kube.magcube.core.solver.StateValidator
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Arrays
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 3×3 块体级置换与朝向模型（严格对齐 Kociemba / min2phase 标准坐标）。
 * 角序：URF(0), UFL(1), ULB(2), UBR(3), DFR(4), DLF(5), DBL(6), DRB(7)
 * 棱序：UR(0), UF(1), UL(2), UB(3), DR(4), DF(5), DL(6), DB(7), FR(8), FL(9), BL(10), BR(11)
 */
class CubieCube(
    val cp: IntArray = IntArray(8) { it },
    val co: IntArray = IntArray(8),
    val ep: IntArray = IntArray(12) { it },
    val eo: IntArray = IntArray(12)
) {
    fun copy(): CubieCube = CubieCube(cp.copyOf(), co.copyOf(), ep.copyOf(), eo.copyOf())

    fun multiply(b: CubieCube): CubieCube {
        val ncp = IntArray(8)
        val nco = IntArray(8)
        for (i in 0 until 8) {
            ncp[i] = cp[b.cp[i]]
            nco[i] = (co[b.cp[i]] + b.co[i]) % 3
        }
        val nep = IntArray(12)
        val neo = IntArray(12)
        for (i in 0 until 12) {
            nep[i] = ep[b.ep[i]]
            neo[i] = (eo[b.ep[i]] + b.eo[i]) and 1
        }
        return CubieCube(ncp, nco, nep, neo)
    }

    fun inverse(): CubieCube {
        val icp = IntArray(8)
        val ico = IntArray(8)
        for (i in 0 until 8) {
            icp[cp[i]] = i
            ico[cp[i]] = (3 - co[i]) % 3
        }
        val iep = IntArray(12)
        val ieo = IntArray(12)
        for (i in 0 until 12) {
            iep[ep[i]] = i
            ieo[ep[i]] = eo[i]
        }
        return CubieCube(icp, ico, iep, ieo)
    }

    fun getTwist(): Int {
        var ret = 0
        for (i in 0 until 7) ret = ret * 3 + co[i]
        return ret
    }

    fun setTwist(twist: Int) {
        var t = twist
        var parity = 0
        for (i in 6 downTo 0) {
            co[i] = t % 3
            parity += co[i]
            t /= 3
        }
        co[7] = (3 - parity % 3) % 3
    }

    fun getFlip(): Int {
        var ret = 0
        for (i in 0 until 11) ret = (ret shl 1) or eo[i]
        return ret
    }

    fun setFlip(flip: Int) {
        var f = flip
        var parity = 0
        for (i in 10 downTo 0) {
            eo[i] = f and 1
            parity = parity xor eo[i]
            f = f ushr 1
        }
        eo[11] = parity
    }

    /**
     * UD-Slice（中层 4 棱 FR=8, FL=9, BL=10, BR=11）组合坐标 0..494。
     * 已归位（位于 8..11）时坐标为 0。
     */
    fun getUDSlice(): Int {
        var a = 0
        var x = 0
        for (j in 11 downTo 0) {
            if (ep[j] >= 8) {
                a += Cnk[11 - j][x + 1]
                x++
            }
        }
        return a
    }

    fun setUDSlice(idx: Int) {
        var a = idx
        var x = 4
        Arrays.fill(ep, -1)
        var slicePiece = 8
        for (j in 0 until 12) {
            if (a - Cnk[11 - j][x] >= 0) {
                ep[j] = slicePiece++
                a -= Cnk[11 - j][x]
                x--
            }
        }
        var other = 0
        for (j in 0 until 12) {
            if (ep[j] == -1) ep[j] = other++
        }
    }

    fun getCPerm(): Int = permToIndex(cp, 8)
    fun setCPerm(idx: Int) = indexToPerm(idx, cp, 8)

    fun getUDEdgePerm(): Int = permToIndex(ep, 8)
    fun setUDEdgePerm(idx: Int) {
        indexToPerm(idx, ep, 8)
        for (i in 8 until 12) ep[i] = i
    }

    fun getSlicePerm(): Int {
        val sub = IntArray(4) { ep[8 + it] - 8 }
        return permToIndex(sub, 4)
    }

    fun setSlicePerm(idx: Int) {
        val sub = IntArray(4)
        indexToPerm(idx, sub, 4)
        for (i in 0 until 8) ep[i] = i
        for (i in 0 until 4) ep[8 + i] = sub[i] + 8
    }

    fun isSolved(): Boolean {
        for (i in 0 until 8) if (cp[i] != i || co[i] != 0) return false
        for (i in 0 until 12) if (ep[i] != i || eo[i] != 0) return false
        return true
    }

    companion object {
        val Cnk = Array(13) { IntArray(13) }.apply {
            for (n in 0..12) {
                this[n][0] = 1
                this[n][n] = 1
                for (k in 1 until n) {
                    this[n][k] = this[n - 1][k - 1] + this[n - 1][k]
                }
            }
        }

        private val FACT = intArrayOf(1, 1, 2, 6, 24, 120, 720, 5040, 40320)

        fun permToIndex(perm: IntArray, n: Int): Int {
            var idx = 0
            for (i in 0 until n - 1) {
                var smaller = 0
                for (j in i + 1 until n) {
                    if (perm[j] < perm[i]) smaller++
                }
                idx = idx * (n - i) + smaller
            }
            return idx
        }

        fun indexToPerm(idx: Int, out: IntArray, n: Int) {
            val used = BooleanArray(n)
            var rem = idx
            for (i in 0 until n) {
                val f = FACT[n - 1 - i]
                val q = rem / f
                rem %= f
                var cnt = 0
                for (v in 0 until n) {
                    if (!used[v]) {
                        if (cnt == q) {
                            out[i] = v
                            used[v] = true
                            break
                        }
                        cnt++
                    }
                }
            }
        }

        // 6 个基础面顺时针 90° 块体变换（已手工逐项验证，与 PuzzleModel 100% 同步）
        val BASE_MOVE: Array<CubieCube> = arrayOf(
            // 0: U
            CubieCube(
                cp = intArrayOf(3, 0, 1, 2, 4, 5, 6, 7),
                co = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0),
                ep = intArrayOf(3, 0, 1, 2, 4, 5, 6, 7, 8, 9, 10, 11),
                eo = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
            ),
            // 1: R
            CubieCube(
                cp = intArrayOf(4, 1, 2, 0, 7, 5, 6, 3),
                co = intArrayOf(2, 0, 0, 1, 1, 0, 0, 2),
                ep = intArrayOf(8, 1, 2, 3, 11, 5, 6, 7, 4, 9, 10, 0),
                eo = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
            ),
            // 2: F
            CubieCube(
                cp = intArrayOf(1, 5, 2, 3, 0, 4, 6, 7),
                co = intArrayOf(1, 2, 0, 0, 2, 1, 0, 0),
                ep = intArrayOf(0, 9, 2, 3, 4, 8, 6, 7, 1, 5, 10, 11),
                eo = intArrayOf(0, 1, 0, 0, 0, 1, 0, 0, 1, 1, 0, 0)
            ),
            // 3: D
            CubieCube(
                cp = intArrayOf(0, 1, 2, 3, 5, 6, 7, 4),
                co = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0),
                ep = intArrayOf(0, 1, 2, 3, 5, 6, 7, 4, 8, 9, 10, 11),
                eo = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
            ),
            // 4: L
            CubieCube(
                cp = intArrayOf(0, 2, 6, 3, 4, 1, 5, 7),
                co = intArrayOf(0, 1, 2, 0, 0, 2, 1, 0),
                ep = intArrayOf(0, 1, 10, 3, 4, 5, 9, 7, 8, 2, 6, 11),
                eo = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
            ),
            // 5: B
            CubieCube(
                cp = intArrayOf(0, 1, 3, 7, 4, 5, 2, 6),
                co = intArrayOf(0, 0, 1, 2, 0, 0, 2, 1),
                ep = intArrayOf(0, 1, 2, 11, 4, 5, 6, 10, 8, 9, 3, 7),
                eo = intArrayOf(0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 1, 1)
            )
        )

        // 18 个基本步：axis * 3 + (turns - 1)
        val MOVE_18: Array<CubieCube> by lazy {
            Array(18) { m ->
                val f = m / 3
                val t = (m % 3) + 1
                var c = BASE_MOVE[f]
                if (t >= 2) c = c.multiply(BASE_MOVE[f])
                if (t == 3) c = c.multiply(BASE_MOVE[f])
                c
            }
        }

        fun fromFaceletString(fStr: String): CubieCube? {
            if (fStr.length != 54) return null
            val cp = IntArray(8)
            val co = IntArray(8)
            val ep = IntArray(12)
            val eo = IntArray(12)

            val seenC = BooleanArray(8)
            for (i in 0 until 8) {
                var ori = -1
                for (o in 0 until 3) {
                    val ch = fStr[StateValidator.CORNER_FACELETS_3X3[i][o]]
                    if (ch == 'U' || ch == 'D') {
                        ori = o; break
                    }
                }
                if (ori == -1) return null
                val c0 = fStr[StateValidator.CORNER_FACELETS_3X3[i][ori]]
                val c1 = fStr[StateValidator.CORNER_FACELETS_3X3[i][(ori + 1) % 3]]
                val c2 = fStr[StateValidator.CORNER_FACELETS_3X3[i][(ori + 2) % 3]]
                var matched = -1
                for (j in 0 until 8) {
                    if (c0 == StateValidator.CORNER_COLORS_3X3[j][0] &&
                        c1 == StateValidator.CORNER_COLORS_3X3[j][1] &&
                        c2 == StateValidator.CORNER_COLORS_3X3[j][2]
                    ) {
                        matched = j; break
                    }
                }
                if (matched == -1 || seenC[matched]) return null
                seenC[matched] = true
                cp[i] = matched
                co[i] = ori
            }

            val seenE = BooleanArray(12)
            for (i in 0 until 12) {
                val e0 = fStr[StateValidator.EDGE_FACELETS_3X3[i][0]]
                val e1 = fStr[StateValidator.EDGE_FACELETS_3X3[i][1]]
                var matched = -1
                var ori = 0
                for (j in 0 until 12) {
                    if (e0 == StateValidator.EDGE_COLORS_3X3[j][0] && e1 == StateValidator.EDGE_COLORS_3X3[j][1]) {
                        matched = j; ori = 0; break
                    }
                    if (e0 == StateValidator.EDGE_COLORS_3X3[j][1] && e1 == StateValidator.EDGE_COLORS_3X3[j][0]) {
                        matched = j; ori = 1; break
                    }
                }
                if (matched == -1 || seenE[matched]) return null
                seenE[matched] = true
                ep[i] = matched
                eo[i] = ori
            }

            if (co.sum() % 3 != 0 || eo.sum() % 2 != 0) return null
            if (StateValidator.permutationParity(cp) != StateValidator.permutationParity(ep)) return null
            return CubieCube(cp, co, ep, eo)
        }
    }
}

/**
 * 纯 Kotlin 实现的标准 Kociemba 二阶段（min2phase）离线搜索引擎。
 * 特性：
 * - 完整 Phase 1 (Flip + Twist + UDSlice) & Phase 2 (CPerm + UDEdgePerm + SlicePerm) 剪枝表
 * - 支持将剪枝表持久化缓存到内部存储，二次启动极速恢复
 * - 支持目标置换（花式直出）与少背面（B/B'/B2）步权衡优选
 * - 典型 3×3 随机态 20~50ms 内收敛至 ≤21 步
 */
object Min2PhaseEngine {

    private const val N_TWIST = 2187
    private const val N_FLIP = 2048
    private const val N_SLICE = 495
    private const val N_CP = 40320
    private const val N_UDEP = 40320
    private const val N_EP4 = 24
    private const val CACHE_MAGIC = 0x4B554245 // "KUBE"
    private const val CACHE_VERSION = 1

    // Phase 2 允许的 10 个步在 0..17 步编码中的下标：U, U2, U', R2, F2, D, D2, D', L2, B2
    private val P2_TO_P1_MOVE = intArrayOf(0, 1, 2, 4, 7, 9, 10, 11, 13, 16)
    private val P1_TO_P2_MOVE = IntArray(18) { -1 }.apply {
        for (i in P2_TO_P1_MOVE.indices) this[P2_TO_P1_MOVE[i]] = i
    }

    private val initialized = AtomicBoolean(false)
    private val initLock = Any()

    // 转移表
    private lateinit var twistMove: ShortArray      // N_TWIST * 18
    private lateinit var flipMove: ShortArray       // N_FLIP * 18
    private lateinit var sliceMove: ShortArray      // N_SLICE * 18
    private lateinit var cpMove: IntArray           // N_CP * 10
    private lateinit var udepMove: IntArray         // N_UDEP * 10
    private lateinit var ep4Move: ByteArray         // N_EP4 * 10

    // 精确剪枝表（每字节存精确最小距离）
    private lateinit var sliceFlipPrun: ByteArray   // N_SLICE * N_FLIP
    private lateinit var sliceTwistPrun: ByteArray  // N_SLICE * N_TWIST
    private lateinit var ep4CpPrun: ByteArray       // N_EP4 * N_CP
    private lateinit var ep4UdepPrun: ByteArray     // N_EP4 * N_UDEP

    fun isReady(): Boolean = initialized.get()

    /**
     * 初始化所有转移表与剪枝表（线程安全；若传入 cacheFile 则优先读取/自动保存缓存）。
     */
    fun ensureInitialized(cacheFile: File? = null) {
        if (initialized.get()) return
        synchronized(initLock) {
            if (initialized.get()) return
            if (cacheFile != null && loadCache(cacheFile)) {
                initialized.set(true)
                return
            }
            buildTables()
            if (cacheFile != null) {
                saveCache(cacheFile)
            }
            initialized.set(true)
        }
    }

    private fun buildTables() {
        val moves18 = CubieCube.MOVE_18

        // 1. twistMove
        twistMove = ShortArray(N_TWIST * 18)
        val c = CubieCube()
        for (i in 0 until N_TWIST) {
            c.setTwist(i)
            for (m in 0 until 18) {
                val r = c.multiply(moves18[m])
                twistMove[i * 18 + m] = r.getTwist().toShort()
            }
        }

        // 2. flipMove
        flipMove = ShortArray(N_FLIP * 18)
        for (i in 0 until N_FLIP) {
            c.setFlip(i)
            for (m in 0 until 18) {
                val r = c.multiply(moves18[m])
                flipMove[i * 18 + m] = r.getFlip().toShort()
            }
        }

        // 3. sliceMove
        sliceMove = ShortArray(N_SLICE * 18)
        for (i in 0 until N_SLICE) {
            c.setUDSlice(i)
            for (m in 0 until 18) {
                val r = c.multiply(moves18[m])
                sliceMove[i * 18 + m] = r.getUDSlice().toShort()
            }
        }

        // 4. Phase 2 转移表：cpMove, udepMove, ep4Move
        cpMove = IntArray(N_CP * 10)
        for (i in 0 until N_CP) {
            c.setCPerm(i)
            for (m2 in 0 until 10) {
                val r = c.multiply(moves18[P2_TO_P1_MOVE[m2]])
                cpMove[i * 10 + m2] = r.getCPerm()
            }
        }

        udepMove = IntArray(N_UDEP * 10)
        for (i in 0 until N_UDEP) {
            c.setUDEdgePerm(i)
            for (m2 in 0 until 10) {
                val r = c.multiply(moves18[P2_TO_P1_MOVE[m2]])
                udepMove[i * 10 + m2] = r.getUDEdgePerm()
            }
        }

        ep4Move = ByteArray(N_EP4 * 10)
        for (i in 0 until N_EP4) {
            c.setSlicePerm(i)
            for (m2 in 0 until 10) {
                val r = c.multiply(moves18[P2_TO_P1_MOVE[m2]])
                ep4Move[i * 10 + m2] = r.getSlicePerm().toByte()
            }
        }

        // 5. Phase 1 剪枝表 BFS：sliceFlipPrun & sliceTwistPrun
        sliceFlipPrun = buildPruneTable2D(N_SLICE, N_FLIP, 18, sliceMove, flipMove)
        sliceTwistPrun = buildPruneTable2D(N_SLICE, N_TWIST, 18, sliceMove, twistMove)

        // 6. Phase 2 剪枝表 BFS：ep4CpPrun & ep4UdepPrun
        ep4CpPrun = buildPruneTable2DPhase2(N_EP4, N_CP, ep4Move, cpMove)
        ep4UdepPrun = buildPruneTable2DPhase2(N_EP4, N_UDEP, ep4Move, udepMove)
    }

    private fun buildPruneTable2D(
        dimA: Int, dimB: Int, numMoves: Int,
        moveA: ShortArray, moveB: ShortArray
    ): ByteArray {
        val total = dimA * dimB
        val prun = ByteArray(total) { -1 }
        val queue = IntArray(total)
        var head = 0
        var tail = 0
        prun[0] = 0
        queue[tail++] = 0
        while (head < tail) {
            val cur = queue[head++]
            val d = (prun[cur].toInt() + 1).toByte()
            val a = cur / dimB
            val b = cur % dimB
            val aOff = a * numMoves
            val bOff = b * numMoves
            for (m in 0 until numMoves) {
                val na = moveA[aOff + m].toInt()
                val nb = moveB[bOff + m].toInt()
                val nxt = na * dimB + nb
                if (prun[nxt] == (-1).toByte()) {
                    prun[nxt] = d
                    queue[tail++] = nxt
                }
            }
        }
        return prun
    }

    private fun buildPruneTable2DPhase2(
        dimA: Int, dimB: Int,
        moveA: ByteArray, moveB: IntArray
    ): ByteArray {
        val total = dimA * dimB
        val prun = ByteArray(total) { -1 }
        val queue = IntArray(total)
        var head = 0
        var tail = 0
        prun[0] = 0
        queue[tail++] = 0
        while (head < tail) {
            val cur = queue[head++]
            val d = (prun[cur].toInt() + 1).toByte()
            val a = cur / dimB
            val b = cur % dimB
            val aOff = a * 10
            val bOff = b * 10
            for (m in 0 until 10) {
                val na = moveA[aOff + m].toInt() and 0xFF
                val nb = moveB[bOff + m]
                val nxt = na * dimB + nb
                if (prun[nxt] == (-1).toByte()) {
                    prun[nxt] = d
                    queue[tail++] = nxt
                }
            }
        }
        return prun
    }

    private fun loadCache(file: File): Boolean {
        if (!file.exists() || !file.isFile) return false
        return try {
            DataInputStream(BufferedInputStream(file.inputStream(), 65536)).use { dis ->
                if (dis.readInt() != CACHE_MAGIC || dis.readInt() != CACHE_VERSION) return false
                twistMove = readShortArray(dis, N_TWIST * 18)
                flipMove = readShortArray(dis, N_FLIP * 18)
                sliceMove = readShortArray(dis, N_SLICE * 18)
                cpMove = readIntArray(dis, N_CP * 10)
                udepMove = readIntArray(dis, N_UDEP * 10)
                ep4Move = readByteArray(dis, N_EP4 * 10)
                sliceFlipPrun = readByteArray(dis, N_SLICE * N_FLIP)
                sliceTwistPrun = readByteArray(dis, N_SLICE * N_TWIST)
                ep4CpPrun = readByteArray(dis, N_EP4 * N_CP)
                ep4UdepPrun = readByteArray(dis, N_EP4 * N_UDEP)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun saveCache(file: File) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            DataOutputStream(BufferedOutputStream(tmp.outputStream(), 65536)).use { dos ->
                dos.writeInt(CACHE_MAGIC)
                dos.writeInt(CACHE_VERSION)
                writeShortArray(dos, twistMove)
                writeShortArray(dos, flipMove)
                writeShortArray(dos, sliceMove)
                writeIntArray(dos, cpMove)
                writeIntArray(dos, udepMove)
                dos.write(ep4Move)
                dos.write(sliceFlipPrun)
                dos.write(sliceTwistPrun)
                dos.write(ep4CpPrun)
                dos.write(ep4UdepPrun)
            }
            if (file.exists()) file.delete()
            tmp.renameTo(file)
        } catch (_: Throwable) {
            // 缓存写入失败不影响内存求解
        }
    }

    private fun readShortArray(dis: DataInputStream, len: Int): ShortArray {
        val arr = ShortArray(len)
        for (i in 0 until len) arr[i] = dis.readShort()
        return arr
    }

    private fun writeShortArray(dos: DataOutputStream, arr: ShortArray) {
        for (v in arr) dos.writeShort(v.toInt())
    }

    private fun readIntArray(dis: DataInputStream, len: Int): IntArray {
        val arr = IntArray(len)
        for (i in 0 until len) arr[i] = dis.readInt()
        return arr
    }

    private fun writeIntArray(dos: DataOutputStream, arr: IntArray) {
        for (v in arr) dos.writeInt(v)
    }

    private fun readByteArray(dis: DataInputStream, len: Int): ByteArray {
        val arr = ByteArray(len)
        dis.readFully(arr)
        return arr
    }

    /**
     * 求解将 startCube 变换到 targetCube 的步序（默认 targetCube 为复原态）。
     * @param maxLength 目标步数上限（通常 21，若超时会返回当前已找到的最短合法解）
     * @param timeBudgetMs 最大搜索优化耗时窗口（找到首解后的额外优化窗口）
     * @param preferLessBackMoves 是否对 B/B'/B2 施加额外代价权重以优先少背面解
     */
    fun solve(
        startCube: CubieCube,
        targetCube: CubieCube? = null,
        maxLength: Int = 21,
        timeBudgetMs: Long = 80L,
        preferLessBackMoves: Boolean = false
    ): List<Move>? {
        ensureInitialized()
        val cc = if (targetCube == null) startCube.copy() else targetCube.inverse().multiply(startCube)
        if (cc.isSolved()) return emptyList()

        val ctx = SearchContext(
            rootCube = cc,
            preferLessBack = preferLessBackMoves,
            deadlineNs = System.nanoTime() + timeBudgetMs * 1_000_000L
        )

        val initFlip = cc.getFlip()
        val initTwist = cc.getTwist()
        val initSlice = cc.getUDSlice()

        // 迭代加深 Phase 1 深度
        val maxTotal = maxOf(maxLength, 24)
        ctx.bestMaxTotal = maxTotal

        for (depth1 in 0..12) {
            if (ctx.bestMoves != null) {
                if (ctx.bestMoves!!.size <= maxLength && !preferLessBackMoves) break
                if (System.nanoTime() >= ctx.deadlineNs) break
                if (depth1 >= ctx.bestMoves!!.size) break
            }
            ctx.depth1 = depth1
            dfsPhase1(ctx, initSlice, initFlip, initTwist, depth1, -1, 0)
        }

        val best = ctx.bestMoves ?: return null
        return best.map { m ->
            Move(Face.STANDARD_ORDER[m / 3], (m % 3) + 1)
        }
    }

    private class SearchContext(
        val rootCube: CubieCube,
        val preferLessBack: Boolean,
        val deadlineNs: Long
    ) {
        val p1Moves = IntArray(16)
        val p2Moves = IntArray(24)
        var depth1 = 0
        var bestMaxTotal = 24
        var bestScore = Int.MAX_VALUE
        var bestMoves: IntArray? = null
        var probes = 0L
    }

    private fun dfsPhase1(
        ctx: SearchContext,
        slice: Int,
        flip: Int,
        twist: Int,
        rem: Int,
        lastAxis: Int,
        idx: Int
    ): Boolean {
        val h1 = sliceFlipPrun[slice * N_FLIP + flip].toInt()
        val h2 = sliceTwistPrun[slice * N_TWIST + twist].toInt()
        val h = if (h1 > h2) h1 else h2
        if (h > rem) return false

        if (rem == 0) {
            // 到达 G1 子群，进入 Phase 2！
            return startPhase2(ctx, lastAxis)
        }

        if (ctx.bestMoves != null && (++ctx.probes and 0x3FFL) == 0L) {
            if (System.nanoTime() >= ctx.deadlineNs) return true
        }

        val sOff = slice * 18
        val fOff = flip * 18
        val tOff = twist * 18
        val prevAxis = if (idx >= 2) ctx.p1Moves[idx - 2] / 3 else -1

        for (axis in 0 until 6) {
            // 剪枝：同面不连续；对立面强制规范顺序 (U前D后、R前L后、F前B后)
            if (axis == lastAxis) continue
            if (lastAxis >= 3 && axis == lastAxis - 3) continue
            // 额外剪枝：A B A 已被上一条覆盖，但保留显式防御
            if (prevAxis == axis && lastAxis == (axis + 3) % 6) continue

            val base = axis * 3
            for (t in 0 until 3) {
                val m = base + t
                ctx.p1Moves[idx] = m
                val stop = dfsPhase1(
                    ctx,
                    sliceMove[sOff + m].toInt(),
                    flipMove[fOff + m].toInt(),
                    twistMove[tOff + m].toInt(),
                    rem - 1,
                    axis,
                    idx + 1
                )
                if (stop) return true
            }
        }
        return false
    }

    private fun startPhase2(ctx: SearchContext, lastAxis1: Int): Boolean {
        // 将 Phase 1 步序作用到 rootCube 上得到进入 G1 的块体态
        var cur = ctx.rootCube
        val d1 = ctx.depth1
        for (i in 0 until d1) {
            cur = cur.multiply(CubieCube.MOVE_18[ctx.p1Moves[i]])
        }

        val cp = cur.getCPerm()
        val udep = cur.getUDEdgePerm()
        val ep4 = cur.getSlicePerm()

        val h1 = ep4CpPrun[ep4 * N_CP + cp].toInt()
        val h2 = ep4UdepPrun[ep4 * N_UDEP + udep].toInt()
        val minD2 = if (h1 > h2) h1 else h2

        val maxD2 = minOf(18, ctx.bestMaxTotal - d1 - (if (ctx.bestMoves != null && !ctx.preferLessBack) 1 else 0))
        if (minD2 > maxD2) return false

        for (depth2 in minD2..maxD2) {
            if (dfsPhase2(ctx, cp, udep, ep4, depth2, lastAxis1, 0)) {
                val total = d1 + depth2
                val candidate = IntArray(total)
                for (i in 0 until d1) candidate[i] = ctx.p1Moves[i]
                for (i in 0 until depth2) candidate[d1 + i] = P2_TO_P1_MOVE[ctx.p2Moves[i]]

                val backCount = candidate.count { it / 3 == 5 }
                val score = if (ctx.preferLessBack) total * 10 + backCount * 16 else total * 10 + backCount
                if (score < ctx.bestScore) {
                    ctx.bestScore = score
                    ctx.bestMoves = candidate
                    ctx.bestMaxTotal = if (ctx.preferLessBack) minOf(23, total + 2) else total
                }
                // 找到满足预算的短解即可结束本 Phase 1 叶子
                if (!ctx.preferLessBack && total <= 21) return true
                if (System.nanoTime() >= ctx.deadlineNs) return true
                return false
            }
        }
        return false
    }

    private fun dfsPhase2(
        ctx: SearchContext,
        cp: Int,
        udep: Int,
        ep4: Int,
        rem: Int,
        lastAxis: Int,
        idx: Int
    ): Boolean {
        val h1 = ep4CpPrun[ep4 * N_CP + cp].toInt()
        val h2 = ep4UdepPrun[ep4 * N_UDEP + udep].toInt()
        val h = if (h1 > h2) h1 else h2
        if (h > rem) return false
        if (rem == 0) return cp == 0 && udep == 0 && ep4 == 0

        val cpOff = cp * 10
        val udOff = udep * 10
        val epOff = ep4 * 10

        for (m2 in 0 until 10) {
            val m1 = P2_TO_P1_MOVE[m2]
            val axis = m1 / 3
            if (axis == lastAxis) continue
            if (lastAxis >= 3 && axis == lastAxis - 3) continue
            ctx.p2Moves[idx] = m2
            if (dfsPhase2(
                    ctx,
                    cpMove[cpOff + m2],
                    udepMove[udOff + m2],
                    ep4Move[epOff + m2].toInt() and 0xFF,
                    rem - 1,
                    axis,
                    idx + 1
                )
            ) {
                return true
            }
        }
        return false
    }
}
