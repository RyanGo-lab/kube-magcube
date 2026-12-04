package com.kube.magcube.core.model

import kotlin.math.abs
import kotlin.math.max

/**
 * 统一标准色态编码（U R F D L B 六面展开）。
 * 每面按面向观察者「上→下、左→右」展平存储。
 * Void 的 6 个中心格为 null（物理挖空）。
 */
data class StandardCubeState(
    val puzzleId: PuzzleId,
    val faces: Map<Face, List<StickerColor?>>
) {
    fun get(face: Face, row: Int, col: Int): StickerColor? {
        val (_, cols) = puzzleId.faceDims(face)
        return faces[face]?.getOrNull(row * cols + col)
    }

    /**
     * 导出 54 字符标准 Kociemba 面位串（仅 3×3 与 Void 使用）。
     * 若提供 centerColorToFaceMap 则按该映射将 StickerColor 映射为 U/R/F/D/L/B。
     */
    fun toKociembaString(colorToFace: Map<StickerColor, Face>? = null): String {
        require(puzzleId == PuzzleId.CUBE_3X3 || puzzleId == PuzzleId.VOID_3X3)
        val map = colorToFace ?: buildDefaultColorMap()
        val sb = StringBuilder(54)
        for (face in Face.STANDARD_ORDER) {
            val list = faces[face] ?: error("Missing face $face")
            for (i in 0 until 9) {
                val c = list[i]
                if (c == null) {
                    // Void 中心格用对应虚拟面符号占位
                    sb.append(face.symbol)
                } else {
                    val mappedFace = map[c] ?: c.homeFace
                    sb.append(mappedFace.symbol)
                }
            }
        }
        return sb.toString()
    }

    private fun buildDefaultColorMap(): Map<StickerColor, Face> {
        if (puzzleId == PuzzleId.CUBE_3X3) {
            val map = HashMap<StickerColor, Face>(6)
            for (face in Face.STANDARD_ORDER) {
                val center = faces[face]?.getOrNull(4) ?: face.defaultColor
                map[center] = face
            }
            if (map.size == 6) return map
        }
        return StickerColor.entries.associateWith { it.homeFace }
    }

    /**
     * 检查 6 个面是否各自纯色（所有非空贴纸同色，且 6 个面的颜色互不相同）。
     */
    fun isUniformFaces(): Boolean {
        val seen = HashSet<StickerColor>(6)
        for (face in Face.STANDARD_ORDER) {
            val list = faces[face] ?: return false
            val nonNull = list.filterNotNull()
            if (nonNull.isEmpty()) return false
            val first = nonNull[0]
            if (!nonNull.all { it == first }) return false
            if (!seen.add(first)) return false
        }
        return seen.size == 6
    }

    /**
     * 检查是否精准还原至默认配色朝向（U=白, R=红, F=绿, D=黄, L=橙, B=蓝）。
     */
    fun isSolvedExact(): Boolean {
        for (face in Face.STANDARD_ORDER) {
            val list = faces[face] ?: return false
            val expected = face.defaultColor
            for (c in list) {
                if (c != null && c != expected) return false
            }
        }
        return true
    }
}

/**
 * 单个 3D 离散块体。
 * 使用 2x 整数坐标 (gx, gy, gz) 与 3×3 整数正交矩阵 rotMat，
 * 保证每次单层旋转落地瞬间强制量化吸附至 90° 正交整数网格，零漂移。
 */
class CubiePiece(
    val homeGx: Int,
    val homeGy: Int,
    val homeGz: Int,
    var gx: Int,
    var gy: Int,
    var gz: Int,
    var rotMat: IntArray,
    val scale: Float,
    val florian: Array<FloatArray>,
    /** 局部 6 向颜色：0:+X, 1:-X, 2:+Y, 3:-Y, 4:+Z, 5:-Z */
    val localColors: Array<StickerColor?>
) {
    val pos: FloatArray = FloatArray(3)
    var quat: Quat = Quat.IDENTITY

    fun syncRenderTransform(unit: Float) {
        pos[0] = gx * 0.5f * unit
        pos[1] = gy * 0.5f * unit
        pos[2] = gz * 0.5f * unit
        quat = Quat.fromIntRotMat3(rotMat)
    }

    /**
     * 读取该块在世界方向 (wx, wy, wz) 上当前朝外的贴纸颜色。
     */
    fun worldColor(wx: Int, wy: Int, wz: Int): StickerColor? {
        val localN = IntOrtho.mulTransposeVec(rotMat, wx, wy, wz)
        val idx = normalToLocalIdx(localN[0], localN[1], localN[2])
        return if (idx in 0..5) localColors[idx] else null
    }

    fun copy(): CubiePiece {
        val p = CubiePiece(
            homeGx = homeGx,
            homeGy = homeGy,
            homeGz = homeGz,
            gx = gx,
            gy = gy,
            gz = gz,
            rotMat = rotMat.copyOf(),
            scale = scale,
            florian = Array(6) { florian[it].copyOf() },
            localColors = localColors.copyOf()
        )
        p.pos[0] = pos[0]; p.pos[1] = pos[1]; p.pos[2] = pos[2]
        p.quat = quat
        return p
    }

    companion object {
        fun normalToLocalIdx(nx: Int, ny: Int, nz: Int): Int = when {
            nx == 1 -> 0
            nx == -1 -> 1
            ny == 1 -> 2
            ny == -1 -> 3
            nz == 1 -> 4
            nz == -1 -> 5
            else -> -1
        }
    }
}

/**
 * 6 款方块系魔方完整离散 3D 模型（支持精确 90° 吸附、双向标准色态映射与深拷贝）。
 */
class PuzzleModel(initialPuzzleId: PuzzleId = PuzzleId.CUBE_3X3) {

    var puzzleId: PuzzleId = initialPuzzleId
        private set

    var unit: Float = 1.02f
        private set

    val pieces: MutableList<CubiePiece> = ArrayList()

    init {
        reset(initialPuzzleId)
    }

    fun reset(id: PuzzleId = this.puzzleId) {
        puzzleId = id
        val nx = id.nx; val ny = id.ny; val nz = id.nz
        val rx = (nx - 1) * 0.5f; val ry = (ny - 1) * 0.5f; val rz = (nz - 1) * 0.5f
        unit = 3.06f / max(nx, max(ny, nz)).toFloat()
        pieces.clear()

        val is3x3 = (nx == 3 && ny == 3 && nz == 3)
        for (ix in 0 until nx) {
            for (iy in 0 until ny) {
                for (iz in 0 until nz) {
                    val x = ix - rx
                    val y = iy - ry
                    val z = iz - rz
                    // 跳过完全在内部不可见的核块
                    if (nx > 2 && ny > 2 && nz > 2 && abs(x) < rx && abs(y) < ry && abs(z) < rz) continue
                    // Void 魔方物理挖空 6 个中心块
                    if (id.isVoid) {
                        val zeroCount = (if (abs(x) < 0.01f) 1 else 0) +
                            (if (abs(y) < 0.01f) 1 else 0) +
                            (if (abs(z) < 0.01f) 1 else 0)
                        if (zeroCount >= 2) continue
                    }
                    val gx = 2 * ix - (nx - 1)
                    val gy = 2 * iy - (ny - 1)
                    val gz = 2 * iz - (nz - 1)
                    val colors = arrayOf<StickerColor?>(
                        if (ix == nx - 1) StickerColor.R else null,
                        if (ix == 0) StickerColor.O else null,
                        if (iy == ny - 1) StickerColor.W else null,
                        if (iy == 0) StickerColor.Y else null,
                        if (iz == nz - 1) StickerColor.G else null,
                        if (iz == 0) StickerColor.B else null
                    )
                    val piece = CubiePiece(
                        homeGx = gx,
                        homeGy = gy,
                        homeGz = gz,
                        gx = gx,
                        gy = gy,
                        gz = gz,
                        rotMat = IntOrtho.identity(),
                        scale = unit * 0.996f,
                        florian = computeCubieFlorianRadii(x, y, z, is3x3),
                        localColors = colors
                    )
                    piece.syncRenderTransform(unit)
                    pieces.add(piece)
                }
            }
        }
    }

    fun copy(): PuzzleModel {
        val m = PuzzleModel(puzzleId)
        m.pieces.clear()
        for (p in pieces) m.pieces.add(p.copy())
        return m
    }

    fun isInMoveLayer(piece: CubiePiece, move: Move): Boolean {
        val maxGx = puzzleId.nx - 1
        val maxGy = puzzleId.ny - 1
        val maxGz = puzzleId.nz - 1
        return when (move.face) {
            Face.R -> piece.gx == maxGx
            Face.L -> piece.gx == -maxGx
            Face.U -> piece.gy == maxGy
            Face.D -> piece.gy == -maxGy
            Face.F -> piece.gz == maxGz
            Face.B -> piece.gz == -maxGz
        }
    }

    /**
     * 执行单层旋转并瞬间强制量化吸附至 90° 正交整数网格。
     */
    fun applyMove(move: Move) {
        val rot = IntOrtho.faceRotationMat(move.face, move.turns)
        for (pc in pieces) {
            if (!isInMoveLayer(pc, move)) continue
            val np = IntOrtho.mulVec(rot, pc.gx, pc.gy, pc.gz)
            pc.gx = np[0]
            pc.gy = np[1]
            pc.gz = np[2]
            pc.rotMat = IntOrtho.mulMat(rot, pc.rotMat)
            pc.syncRenderTransform(unit)
        }
    }

    fun applyMoves(moves: List<Move>) {
        for (m in moves) applyMove(m)
    }

    /**
     * 导出统一标准色态编码（U R F D L B，面向观察者上→下、左→右）。
     */
    fun exportStandardState(): StandardCubeState {
        val byCoord = HashMap<Long, CubiePiece>(pieces.size * 2)
        for (pc in pieces) {
            byCoord[packGrid(pc.gx, pc.gy, pc.gz)] = pc
        }
        val nx = puzzleId.nx; val ny = puzzleId.ny; val nz = puzzleId.nz
        val maxGx = nx - 1; val maxGy = ny - 1; val maxGz = nz - 1

        val faceMap = LinkedHashMap<Face, List<StickerColor?>>(6)
        for (face in Face.STANDARD_ORDER) {
            val (rows, cols) = puzzleId.faceDims(face)
            val list = ArrayList<StickerColor?>(rows * cols)
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    val (gx, gy, gz) = faceCellToGrid(face, r, c, nx, ny, nz, maxGx, maxGy, maxGz)
                    val pc = byCoord[packGrid(gx, gy, gz)]
                    list.add(pc?.worldColor(face.ax, face.ay, face.az))
                }
            }
            faceMap[face] = list
        }
        return StandardCubeState(puzzleId, faceMap)
    }

    /**
     * 从标准色态精确重建 3D 离散块模型（匹配每个位置块体并恢复其精确正交姿态）。
     * 若存在无法匹配的物理非法块，返回 false 并保持原模型不变。
     */
    fun loadFromStandardState(state: StandardCubeState): Boolean {
        if (state.puzzleId != puzzleId) reset(state.puzzleId)
        val template = PuzzleModel(state.puzzleId)
        val nx = state.puzzleId.nx; val ny = state.puzzleId.ny; val nz = state.puzzleId.nz
        val maxGx = nx - 1; val maxGy = ny - 1; val maxGz = nz - 1

        // 收集每个网格位置的外露世界面颜色需求
        val targetWorldColors = HashMap<Long, MutableMap<Face, StickerColor>>()
        for (face in Face.STANDARD_ORDER) {
            val (rows, cols) = state.puzzleId.faceDims(face)
            val faceColors = state.faces[face] ?: return false
            if (faceColors.size != rows * cols) return false
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    val col = faceColors[r * cols + c] ?: continue
                    val (gx, gy, gz) = faceCellToGrid(face, r, c, nx, ny, nz, maxGx, maxGy, maxGz)
                    val key = packGrid(gx, gy, gz)
                    targetWorldColors.getOrPut(key) { HashMap() }[face] = col
                }
            }
        }

        // 将每个模板块（含唯一局部颜色组合）精确匹配到目标槽位与正交旋转
        val usedTemplate = BooleanArray(template.pieces.size)
        val rebuilt = ArrayList<CubiePiece>(template.pieces.size)

        for (slot in template.pieces) {
            val key = packGrid(slot.homeGx, slot.homeGy, slot.homeGz)
            val needed = targetWorldColors[key] ?: return false
            var matchedPiece: CubiePiece? = null
            var matchedRot: IntArray? = null
            var matchedIdx = -1

            outer@ for (i in template.pieces.indices) {
                if (usedTemplate[i]) continue
                val cand = template.pieces[i]
                // 快速预检：非空颜色数必须一致
                val candNonNull = cand.localColors.count { it != null }
                if (candNonNull != needed.size) continue

                for (rot in IntOrtho.ALL_24_ROTATIONS) {
                    var ok = true
                    // 检查候选块经 rot 旋转后，所有 6 个世界方向的颜色与 needed 100% 一致
                    for (face in Face.STANDARD_ORDER) {
                        val ln = IntOrtho.mulTransposeVec(rot, face.ax, face.ay, face.az)
                        val li = CubiePiece.normalToLocalIdx(ln[0], ln[1], ln[2])
                        val c = if (li in 0..5) cand.localColors[li] else null
                        if (c != needed[face]) {
                            ok = false
                            break
                        }
                    }
                    if (ok) {
                        matchedPiece = cand.copy()
                        matchedRot = rot.copyOf()
                        matchedIdx = i
                        break@outer
                    }
                }
            }

            if (matchedPiece == null || matchedRot == null) return false
            usedTemplate[matchedIdx] = true
            matchedPiece.gx = slot.homeGx
            matchedPiece.gy = slot.homeGy
            matchedPiece.gz = slot.homeGz
            matchedPiece.rotMat = matchedRot
            matchedPiece.syncRenderTransform(template.unit)
            rebuilt.add(matchedPiece)
        }

        pieces.clear()
        pieces.addAll(rebuilt)
        unit = template.unit
        return true
    }

    /**
     * 判断当前 3D 模型是否已处于物理复原态：
     * - 6 面各自纯色（所有非空贴纸同色且 6 面互异）；
     * - 对于带固定中心的 3×3 / 3×3×2 等，每面自然与其中心一致。
     */
    fun isSolved(): Boolean = exportStandardState().isUniformFaces()

    fun isSolvedExact(): Boolean = exportStandardState().isSolvedExact()

    companion object {
        private fun packGrid(gx: Int, gy: Int, gz: Int): Long =
            ((gx + 16).toLong() shl 16) or ((gy + 16).toLong() shl 8) or (gz + 16).toLong()

        private fun faceCellToGrid(
            face: Face, r: Int, c: Int,
            nx: Int, ny: Int, nz: Int,
            maxGx: Int, maxGy: Int, maxGz: Int
        ): Triple<Int, Int, Int> = when (face) {
            // U (+Y): row 0..nz-1 => iz 0..nz-1 (-Z -> +Z); col 0..nx-1 => ix 0..nx-1 (-X -> +X)
            Face.U -> Triple(2 * c - maxGx, maxGy, 2 * r - maxGz)
            // R (+X): row 0..ny-1 => iy ny-1..0 (+Y -> -Y); col 0..nz-1 => iz nz-1..0 (+Z -> -Z)
            Face.R -> Triple(maxGx, maxGy - 2 * r, maxGz - 2 * c)
            // F (+Z): row 0..ny-1 => iy ny-1..0 (+Y -> -Y); col 0..nx-1 => ix 0..nx-1 (-X -> +X)
            Face.F -> Triple(2 * c - maxGx, maxGy - 2 * r, maxGz)
            // D (-Y): row 0..nz-1 => iz nz-1..0 (+Z -> -Z); col 0..nx-1 => ix 0..nx-1 (-X -> +X)
            Face.D -> Triple(2 * c - maxGx, -maxGy, maxGz - 2 * r)
            // L (-X): row 0..ny-1 => iy ny-1..0 (+Y -> -Y); col 0..nz-1 => iz 0..nz-1 (-Z -> +Z)
            Face.L -> Triple(-maxGx, maxGy - 2 * r, 2 * c - maxGz)
            // B (-Z): row 0..ny-1 => iy ny-1..0 (+Y -> -Y); col 0..nx-1 => ix nx-1..0 (+X -> -X)
            Face.B -> Triple(maxGx - 2 * c, maxGy - 2 * r, -maxGz)
        }

        /**
         * 1:1 复刻 kiri_real_2.html 的非对称 Florian Cut 四角大圆角参数。
         * 中心 4 角大圆角 (0.56)、棱内双角大圆角 (0.48)、角内单角大圆角 (0.46)，外角小圆角 (0.11)。
         */
        fun computeCubieFlorianRadii(x: Float, y: Float, z: Float, is3x3: Boolean): Array<FloatArray> {
            val faceUV = arrayOf(
                floatArrayOf(-z, y), floatArrayOf(z, y),
                floatArrayOf(x, -z), floatArrayOf(x, z),
                floatArrayOf(x, y), floatArrayOf(-x, y)
            )
            val rSmall = 0.11f
            return Array(6) { f ->
                val u = faceUV[f][0]
                val v = faceUV[f][1]
                val au = abs(u)
                val av = abs(v)
                if (is3x3) {
                    if (au < 0.01f && av < 0.01f) {
                        floatArrayOf(0.56f, 0.56f, 0.56f, 0.56f)
                    } else if (au < 0.01f || av < 0.01f) {
                        val rBig = 0.48f
                        val rTR = if (u > 0.1f) rSmall else if (u < -0.1f) rBig else if (v > 0.1f) rSmall else rBig
                        val rBR = if (u > 0.1f) rSmall else if (u < -0.1f) rBig else if (v < -0.1f) rSmall else rBig
                        val rTL = if (u < -0.1f) rSmall else if (u > 0.1f) rBig else if (v > 0.1f) rSmall else rBig
                        val rBL = if (u < -0.1f) rSmall else if (u > 0.1f) rBig else if (v < -0.1f) rSmall else rBig
                        floatArrayOf(rTR, rBR, rTL, rBL)
                    } else {
                        val rBig = 0.46f
                        floatArrayOf(
                            if (u < 0f && v < 0f) rBig else rSmall,
                            if (u < 0f && v > 0f) rBig else rSmall,
                            if (u > 0f && v < 0f) rBig else rSmall,
                            if (u > 0f && v > 0f) rBig else rSmall
                        )
                    }
                } else {
                    val rMid = 0.28f
                    floatArrayOf(
                        if (u <= 0f && v <= 0f) rMid else rSmall,
                        if (u <= 0f && v >= 0f) rMid else rSmall,
                        if (u >= 0f && v <= 0f) rMid else rSmall,
                        if (u >= 0f && v >= 0f) rMid else rSmall
                    )
                }
            }
        }
    }
}
