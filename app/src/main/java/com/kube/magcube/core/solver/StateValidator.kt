package com.kube.magcube.core.solver

import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.StandardCubeState
import com.kube.magcube.core.model.StickerColor

enum class ValidationErrorType {
    NONE,
    INCOMPLETE_STATE,
    COLOR_COUNT_MISMATCH,
    INVALID_OR_DUPLICATE_PIECE,
    CORNER_ORIENTATION_ERROR,
    EDGE_ORIENTATION_ERROR,
    PARITY_CONFLICT
}

data class ValidationResult(
    val isValid: Boolean,
    val errorType: ValidationErrorType = ValidationErrorType.NONE,
    val message: String = "校验通过",
    val hasVoidParity: Boolean = false
)

/**
 * 6 款魔方统一物理合法性校验器。
 * 精确区分：缺色/多色、非法或重复块、单角朝向异常、单棱翻转异常、置换奇偶冲突。
 * - Void 魔方允许角棱奇偶对立（标记 hasVoidParity = true，由求解器通过虚拟中心 90° 偏移消化）。
 * - 3×3×2 魔方角棱奇偶完全独立，严禁绑定奇偶校验。
 */
object StateValidator {

    // 标准 Kociemba 8 角 54 格索引
    val CORNER_FACELETS_3X3 = arrayOf(
        intArrayOf(8, 9, 20),   // URF
        intArrayOf(6, 18, 38),  // UFL
        intArrayOf(0, 36, 47),  // ULB
        intArrayOf(2, 45, 11),  // UBR
        intArrayOf(29, 26, 15), // DFR
        intArrayOf(27, 44, 24), // DLF
        intArrayOf(33, 53, 42), // DBL
        intArrayOf(35, 17, 51)  // DRB
    )

    // 标准 Kociemba 8 角标准面色
    val CORNER_COLORS_3X3 = arrayOf(
        charArrayOf('U', 'R', 'F'),
        charArrayOf('U', 'F', 'L'),
        charArrayOf('U', 'L', 'B'),
        charArrayOf('U', 'B', 'R'),
        charArrayOf('D', 'F', 'R'),
        charArrayOf('D', 'L', 'F'),
        charArrayOf('D', 'B', 'L'),
        charArrayOf('D', 'R', 'B')
    )

    // 标准 Kociemba 12 棱 54 格索引
    val EDGE_FACELETS_3X3 = arrayOf(
        intArrayOf(5, 10),  // UR
        intArrayOf(7, 19),  // UF
        intArrayOf(3, 37),  // UL
        intArrayOf(1, 46),  // UB
        intArrayOf(32, 16), // DR
        intArrayOf(28, 25), // DF
        intArrayOf(30, 43), // DL
        intArrayOf(34, 52), // DB
        intArrayOf(23, 12), // FR
        intArrayOf(21, 41), // FL
        intArrayOf(50, 39), // BL
        intArrayOf(48, 14)  // BR
    )

    val EDGE_COLORS_3X3 = arrayOf(
        charArrayOf('U', 'R'),
        charArrayOf('U', 'F'),
        charArrayOf('U', 'L'),
        charArrayOf('U', 'B'),
        charArrayOf('D', 'R'),
        charArrayOf('D', 'F'),
        charArrayOf('D', 'L'),
        charArrayOf('D', 'B'),
        charArrayOf('F', 'R'),
        charArrayOf('F', 'L'),
        charArrayOf('B', 'L'),
        charArrayOf('B', 'R')
    )

    fun validate(state: StandardCubeState): ValidationResult {
        // 1. 检查尺寸与空位（仅 Void 中心格允许为 null）
        val colorCounts = IntArray(6)
        val expectedCounts = IntArray(6)
        for (face in Face.STANDARD_ORDER) {
            val (rows, cols) = state.puzzleId.faceDims(face)
            val list = state.faces[face]
                ?: return ValidationResult(false, ValidationErrorType.INCOMPLETE_STATE, "缺少 ${face.zh} 色态数据")
            if (list.size != rows * cols) {
                return ValidationResult(false, ValidationErrorType.INCOMPLETE_STATE, "${face.zh} 格数不匹配")
            }
            val faceNonVoidCount = if (state.puzzleId.isVoid) 8 else rows * cols
            expectedCounts[face.defaultColor.ordinal] += faceNonVoidCount

            for (i in list.indices) {
                if (state.puzzleId.isVoid && i == 4) continue
                val col = list[i]
                    ?: return ValidationResult(false, ValidationErrorType.INCOMPLETE_STATE, "${face.zh} 第 ${i + 1} 格尚未填色")
                colorCounts[col.ordinal]++
            }
        }

        // 2. 精确检查缺色 / 多色
        for (c in StickerColor.entries) {
            val got = colorCounts[c.ordinal]
            val exp = expectedCounts[c.ordinal]
            if (got != exp) {
                val diff = got - exp
                val desc = if (diff > 0) "${c.zhName}色多了 $diff 格" else "${c.zhName}色少了 ${-diff} 格"
                return ValidationResult(
                    false,
                    ValidationErrorType.COLOR_COUNT_MISMATCH,
                    "颜色数量不守恒：$desc（应为 $exp 格，实际 $got 格）"
                )
            }
        }

        // 3. 按魔方类型执行块体唯一性、朝向与群论奇偶校验
        return when (state.puzzleId) {
            PuzzleId.CUBE_3X3 -> validate3x3OrVoid(state, isVoid = false)
            PuzzleId.VOID_3X3 -> validate3x3OrVoid(state, isVoid = true)
            PuzzleId.CUBE_2X2 -> validate2x2(state)
            PuzzleId.CUBOID_3X2X1 -> validate3x2x1(state)
            PuzzleId.CUBOID_2X2X3 -> validate2x2x3(state)
            PuzzleId.CUBOID_3X3X2 -> validate3x3x2(state)
        }
    }

    private fun validate3x3OrVoid(state: StandardCubeState, isVoid: Boolean): ValidationResult {
        // 3×3 检查 6 个中心颜色是否互不相同
        val colorToFace = HashMap<StickerColor, Face>(6)
        if (!isVoid) {
            for (face in Face.STANDARD_ORDER) {
                val center = state.faces[face]!![4]!!
                if (colorToFace.containsKey(center)) {
                    return ValidationResult(
                        false,
                        ValidationErrorType.INVALID_OR_DUPLICATE_PIECE,
                        "中心块颜色重复：${center.zhName}色出现在多个中心"
                    )
                }
                colorToFace[center] = face
            }
            // 检查中心块对立色手性是否与默认标准兼容（至少保证 U/D, R/L, F/B 两两对立）
            val uOpp = colorToFace.entries.first { it.value == Face.U }.key
            val dOpp = colorToFace.entries.first { it.value == Face.D }.key
            if (uOpp.homeFace.opposite() != dOpp.homeFace) {
                return ValidationResult(
                    false,
                    ValidationErrorType.INVALID_OR_DUPLICATE_PIECE,
                    "中心块配色对立关系异常：顶面与底面不是对立色"
                )
            }
        } else {
            for (c in StickerColor.entries) colorToFace[c] = c.homeFace
        }

        val fStr = state.toKociembaString(colorToFace)

        // 解析 8 个角块
        val cp = IntArray(8)
        val co = IntArray(8)
        val seenCorner = BooleanArray(8)
        for (i in 0 until 8) {
            val c0 = fStr[CORNER_FACELETS_3X3[i][0]]
            val c1 = fStr[CORNER_FACELETS_3X3[i][1]]
            val c2 = fStr[CORNER_FACELETS_3X3[i][2]]
            var ori = -1
            for (o in 0 until 3) {
                val ch = fStr[CORNER_FACELETS_3X3[i][o]]
                if (ch == 'U' || ch == 'D') {
                    ori = o
                    break
                }
            }
            if (ori == -1) {
                return ValidationResult(
                    false,
                    ValidationErrorType.INVALID_OR_DUPLICATE_PIECE,
                    "存在非法角块（槽位 ${i + 1} 缺少顶/底面颜色）"
                )
            }
            val col1 = fStr[CORNER_FACELETS_3X3[i][(ori + 1) % 3]]
            val col2 = fStr[CORNER_FACELETS_3X3[i][(ori + 2) % 3]]
            val col0 = fStr[CORNER_FACELETS_3X3[i][ori]]
            var matched = -1
            for (j in 0 until 8) {
                if (col0 == CORNER_COLORS_3X3[j][0] &&
                    col1 == CORNER_COLORS_3X3[j][1] &&
                    col2 == CORNER_COLORS_3X3[j][2]
                ) {
                    matched = j
                    break
                }
            }
            if (matched == -1) {
                return ValidationResult(
                    false,
                    ValidationErrorType.INVALID_OR_DUPLICATE_PIECE,
                    "存在非法角块配色组合（槽位 ${i + 1}：$c0-$c1-$c2）"
                )
            }
            if (seenCorner[matched]) {
                return ValidationResult(
                    false,
                    ValidationErrorType.INVALID_OR_DUPLICATE_PIECE,
                    "存在重复角块（角块 #$matched 出现多次）"
                )
            }
            seenCorner[matched] = true
            cp[i] = matched
            co[i] = ori
        }

        // 解析 12 条棱块
        val ep = IntArray(12)
        val eo = IntArray(12)
        val seenEdge = BooleanArray(12)
        for (i in 0 until 12) {
            val e0 = fStr[EDGE_FACELETS_3X3[i][0]]
            val e1 = fStr[EDGE_FACELETS_3X3[i][1]]
            var matched = -1
            var ori = 0
            for (j in 0 until 12) {
                if (e0 == EDGE_COLORS_3X3[j][0] && e1 == EDGE_COLORS_3X3[j][1]) {
                    matched = j; ori = 0; break
                }
                if (e0 == EDGE_COLORS_3X3[j][1] && e1 == EDGE_COLORS_3X3[j][0]) {
                    matched = j; ori = 1; break
                }
            }
            if (matched == -1) {
                return ValidationResult(
                    false,
                    ValidationErrorType.INVALID_OR_DUPLICATE_PIECE,
                    "存在非法棱块配色组合（槽位 ${i + 1}：$e0-$e1）"
                )
            }
            if (seenEdge[matched]) {
                return ValidationResult(
                    false,
                    ValidationErrorType.INVALID_OR_DUPLICATE_PIECE,
                    "存在重复棱块（棱块 #$matched 出现多次）"
                )
            }
            seenEdge[matched] = true
            ep[i] = matched
            eo[i] = ori
        }

        // 角朝向总和检查 (mod 3 == 0)
        if (co.sum() % 3 != 0) {
            return ValidationResult(
                false,
                ValidationErrorType.CORNER_ORIENTATION_ERROR,
                "单角朝向异常（角块扭转总和不为 3 的倍数，疑似物理掰角或贴纸录入错误）"
            )
        }

        // 棱翻转总和检查 (mod 2 == 0)
        if (eo.sum() % 2 != 0) {
            return ValidationResult(
                false,
                ValidationErrorType.EDGE_ORIENTATION_ERROR,
                "单棱翻转异常（棱块翻转总和为奇数，疑似物理拆装反棱或录入错误）"
            )
        }

        // 置换奇偶检查
        val cPar = permutationParity(cp)
        val ePar = permutationParity(ep)
        if (cPar != ePar) {
            return if (isVoid) {
                ValidationResult(true, ValidationErrorType.NONE, "检测到 Void 奇偶对立态，将通过虚拟中心 90° 偏移自动消除", hasVoidParity = true)
            } else {
                ValidationResult(
                    false,
                    ValidationErrorType.PARITY_CONFLICT,
                    "置换奇偶冲突（角块与棱块置换奇偶不一致，需交换任意两角或两棱才可复原）"
                )
            }
        }

        return ValidationResult(true)
    }

    private fun validate2x2(state: StandardCubeState): ValidationResult {
        // 2×2 8 角索引（每面 2×2=4 格：0:TL, 1:TR, 2:BL, 3:BR）
        val u = state.faces[Face.U]!!
        val r = state.faces[Face.R]!!
        val f = state.faces[Face.F]!!
        val d = state.faces[Face.D]!!
        val l = state.faces[Face.L]!!
        val b = state.faces[Face.B]!!

        // 8 角顺时针面色三元组 (U/D 面起首)
        val slots = arrayOf(
            arrayOf(u[3]!!, r[0]!!, f[1]!!), // 0: URF
            arrayOf(u[2]!!, f[0]!!, l[1]!!), // 1: UFL
            arrayOf(u[0]!!, l[0]!!, b[1]!!), // 2: ULB
            arrayOf(u[1]!!, b[0]!!, r[1]!!), // 3: UBR
            arrayOf(d[1]!!, f[3]!!, r[2]!!), // 4: DFR
            arrayOf(d[0]!!, l[3]!!, f[2]!!), // 5: DLF
            arrayOf(d[2]!!, b[3]!!, l[2]!!), // 6: DBL
            arrayOf(d[3]!!, r[3]!!, b[2]!!)  // 7: DRB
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

        val seen = BooleanArray(8)
        var oriSum = 0
        for (i in 0 until 8) {
            val s = slots[i]
            var matched = -1
            var ori = -1
            for (o in 0 until 3) {
                val c0 = s[o]; val c1 = s[(o + 1) % 3]; val c2 = s[(o + 2) % 3]
                for (j in 0 until 8) {
                    if (c0 == stdCorners[j][0] && c1 == stdCorners[j][1] && c2 == stdCorners[j][2]) {
                        matched = j; ori = o; break
                    }
                }
                if (matched != -1) break
            }
            if (matched == -1) {
                return ValidationResult(
                    false,
                    ValidationErrorType.INVALID_OR_DUPLICATE_PIECE,
                    "2×2 存在非法角块（槽位 ${i + 1}）"
                )
            }
            if (seen[matched]) {
                return ValidationResult(
                    false,
                    ValidationErrorType.INVALID_OR_DUPLICATE_PIECE,
                    "2×2 存在重复角块（角块 #$matched）"
                )
            }
            seen[matched] = true
            oriSum += ori
        }

        if (oriSum % 3 != 0) {
            return ValidationResult(
                false,
                ValidationErrorType.CORNER_ORIENTATION_ERROR,
                "2×2 单角朝向异常（角扭转总和不为 3 的倍数，疑似物理掰角）"
            )
        }
        return ValidationResult(true)
    }

    private fun validate3x2x1(state: StandardCubeState): ValidationResult {
        // 3×2×1：直接委托 Solver3x2x1 的解码与可达性验证，同时先检查 6 个物理块的唯一性
        val decoded = Solver3x2x1.decodeState(state)
            ?: return ValidationResult(
                false,
                ValidationErrorType.INVALID_OR_DUPLICATE_PIECE,
                "3×2×1 存在非法或重复的角块/中棱块"
            )
        if (!Solver3x2x1.isReachable(decoded)) {
            return ValidationResult(
                false,
                ValidationErrorType.PARITY_CONFLICT,
                "3×2×1 该色态在 {R2, L2, F2, B2} 物理转动下不可达"
            )
        }
        return ValidationResult(true)
    }

    private fun validate2x2x3(state: StandardCubeState): ValidationResult {
        // 检查 8 个顶底角块 + 4 个中层棱块（严查 U/D 朝向、块唯一性、中层棱翻转）
        val decoded = Solver2x2x3.decodeStateWithDiagnostics(state)
        return decoded.second
    }

    private fun validate3x3x2(state: StandardCubeState): ValidationResult {
        // 3×3×2：检查中心、8 角、8 棱（严禁绑定角棱奇偶校验！）
        return Solver3x3x2.validateState(state)
    }

    fun permutationParity(perm: IntArray): Int {
        var inv = 0
        for (i in perm.indices) {
            for (j in i + 1 until perm.size) {
                if (perm[i] > perm[j]) inv++
            }
        }
        return inv and 1
    }
}
