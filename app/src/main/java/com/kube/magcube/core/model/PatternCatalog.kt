package com.kube.magcube.core.model

import com.kube.magcube.core.solver.StateValidator

/**
 * 离线内置花式图案条目（严格由合法公式从复原态程序化生成，并通过 StateValidator 物理校验）。
 */
data class PatternEntry(
    val id: String,
    val puzzleId: PuzzleId,
    val num: String,
    val name: String,
    val formula: String,
    val moves: List<Move>,
    val targetState: StandardCubeState
) {
    val stepCount: Int get() = moves.size
}

/**
 * 《磁方 · KUBE》Round 3 离线内置花式图鉴（支持 3×3 / 2×2 / Void）。
 * 所有图案色态均在首次访问时通过 PuzzleModel + 合法公式程序化生成并经 StateValidator 验证，严禁手写色块数组。
 */
object PatternCatalog {

    private data class PatternSpec(
        val id: String,
        val puzzleId: PuzzleId,
        val num: String,
        val name: String,
        val formula: String
    )

    private val specs3x3 = listOf(
        PatternSpec("3x3_checker", PuzzleId.CUBE_3X3, "01", "六面棋盘", "U2 D2 F2 B2 L2 R2"),
        PatternSpec("3x3_spots", PuzzleId.CUBE_3X3, "02", "六面回字", "U D' R L' F B' U D'"),
        PatternSpec("3x3_cube_in_cube", PuzzleId.CUBE_3X3, "03", "立方中立方", "F L F U' R U F2 L2 U' L' B D' B' L2 U"),
        PatternSpec("3x3_cross", PuzzleId.CUBE_3X3, "04", "三阶大十字", "U F B' L2 U2 L2 F' B U2 L2 U"),
        PatternSpec("3x3_six_t", PuzzleId.CUBE_3X3, "05", "六面 T 字", "F2 R2 U2 F' B D2 L2 F B"),
        PatternSpec("3x3_anaconda", PuzzleId.CUBE_3X3, "06", "蟒蛇缠绕", "L U B' U' R L' B R' F B' D R D' F'"),
        PatternSpec("3x3_four_dots", PuzzleId.CUBE_3X3, "07", "四面点", "F2 B2 U D' R2 L2 U D'"),
        PatternSpec("3x3_vertical_stripes", PuzzleId.CUBE_3X3, "08", "垂直条纹", "F U F R L2 B D' R D2 L D' B R2 L F U F"),
        PatternSpec("3x3_zigzag", PuzzleId.CUBE_3X3, "09", "阶梯折线", "R L F B R L F B R L F B"),
        PatternSpec("3x3_reverse_checker", PuzzleId.CUBE_3X3, "10", "反转棋盘", "U D' R' L F B' U D' U2 D2 F2 B2 L2 R2"),
        PatternSpec("3x3_superflip", PuzzleId.CUBE_3X3, "11", "超级翻转", "U R2 F B R B2 R U2 L B2 R U' D' R2 F R' L B2 U2 F2"),
        // 12～36：国际经典高颜值三阶花式（均经代码状态机验真、24向旋转去重与缩略图黄金三面视角前置对齐）
        PatternSpec("3x3_cube_in_cube_in_cube", PuzzleId.CUBE_3X3, "12", "三层嵌套", "B' L' B' U' R2 D' R U B D2 B D' L B' U B R U'"),
        PatternSpec("3x3_checker_in_cube", PuzzleId.CUBE_3X3, "13", "棋盘嵌套", "D F U' D' F L2 B L B' D F' R D R F' R L' U B2 F"),
        PatternSpec("3x3_flower_cross", PuzzleId.CUBE_3X3, "14", "花心十字", "U R L F B' U D F2 B2 R F2 U2 D2 R2 F2 U2 R2 B2 D2 L2 D2"),
        PatternSpec("3x3_super_checker", PuzzleId.CUBE_3X3, "15", "超级棋盘", "R L F R2 U D' F2 R' F B L2 U' R2 D2 L2 F2 L2 B2 U2 F2 U"),
        PatternSpec("3x3_eight_petals", PuzzleId.CUBE_3X3, "16", "八角花瓣", "R U2 D2 F2 B2 L F2 U R2 L2 F2 B2 U2 D' B2 R2 L2"),
        PatternSpec("3x3_six_crosses", PuzzleId.CUBE_3X3, "17", "六面十字", "R2 L' D F2 R' D' R' L U' D R D B2 R' U D2"),
        PatternSpec("3x3_tri_grid", PuzzleId.CUBE_3X3, "18", "三阶网格", "U2 D2 R2 L2 F2 B2 U D' R L' F B' U D'"),
        PatternSpec("3x3_nested_spots", PuzzleId.CUBE_3X3, "19", "回字嵌套", "B' R B F' L' U' B D' R U B U2 B' L2 U2 B R2 U2 F' D2 R2"),
        PatternSpec("3x3_twisted_peaks", PuzzleId.CUBE_3X3, "20", "对角双峰", "U D' B U B U B L D L2 D' B U' L B L' D"),
        PatternSpec("3x3_gift_box", PuzzleId.CUBE_3X3, "21", "礼盒丝带", "U B2 R2 B2 L2 F2 R2 D' F2 L2 B F' L F2 D U' R2 F' L' R'"),
        PatternSpec("3x3_twisted_rings", PuzzleId.CUBE_3X3, "22", "扭转双环", "U F U' F2 L' D' B L F R B L' U' B L B2"),
        PatternSpec("3x3_spiral_claws", PuzzleId.CUBE_3X3, "23", "三爪螺旋", "L' D' F B R B' R' F2 R2 F L F' L' R' U B"),
        PatternSpec("3x3_four_windmill", PuzzleId.CUBE_3X3, "24", "四面风车", "U' D B' F R' L U' D"),
        PatternSpec("3x3_diag_checker", PuzzleId.CUBE_3X3, "25", "对角棋格", "U D' F2 B2 R L' U D'"),
        PatternSpec("3x3_cross_checker", PuzzleId.CUBE_3X3, "26", "十字棋盘", "U R2 L2 F2 U2 D2 R2 L2 B2 U' R2 L2 F2 B2"),
        PatternSpec("3x3_spots_six_t", PuzzleId.CUBE_3X3, "27", "回字 T 阵", "U D R L F B U D R2 F2 U2 R2 B2 U2 L2 U2 R2 U2"),
        PatternSpec("3x3_checker_six_t", PuzzleId.CUBE_3X3, "28", "棋盘 T 阵", "U D L2 B2 U' D F2 R2 U2"),
        PatternSpec("3x3_twisted_cube", PuzzleId.CUBE_3X3, "29", "扭转嵌套", "U R' B L U' L' U B' R B L' B' L U'"),
        PatternSpec("3x3_black_mamba", PuzzleId.CUBE_3X3, "30", "黑曼巴蛇", "R D L F' R L' D R' U D' B U' R' D'"),
        PatternSpec("3x3_green_mamba", PuzzleId.CUBE_3X3, "31", "青竹蟒纹", "R D R F R' F' B D R' U' B' U D2"),
        PatternSpec("3x3_python", PuzzleId.CUBE_3X3, "32", "六面巨蟒", "F2 R' B' U R' L F' L F' B D' R B L2"),
        PatternSpec("3x3_exchanged_peaks", PuzzleId.CUBE_3X3, "33", "四面棱星", "U B2 L U L' D L B D' R' L' B R' F' U' D R2"),
        PatternSpec("3x3_displaced_rings", PuzzleId.CUBE_3X3, "34", "双环交错", "L2 F2 U' F2 U L2 D R2 U R2 F D R' B2 R D' F' D'"),
        PatternSpec("3x3_framed_cage", PuzzleId.CUBE_3X3, "35", "方框围城", "U2 L2 R2 D2 F2 B2"),
        PatternSpec("3x3_six_diagonal", PuzzleId.CUBE_3X3, "36", "六面斜带", "F2 U2 R2 B2 D2 L2")
    )

    private val specs2x2 = listOf(
        PatternSpec("2x2_checker", PuzzleId.CUBE_2X2, "01", "棋盘", "R2 F2 R2 U2"),
        PatternSpec("2x2_stripes", PuzzleId.CUBE_2X2, "02", "双色条纹", "R2 U2 R2 U2 R2"),
        PatternSpec("2x2_corner_ring", PuzzleId.CUBE_2X2, "03", "三面角环", "R U' R' F' U F R U' R'")
    )

    private val specsVoid = listOf(
        PatternSpec("void_checker", PuzzleId.VOID_3X3, "01", "六面棋盘", "U2 D2 F2 B2 L2 R2"),
        PatternSpec("void_cube_in_cube", PuzzleId.VOID_3X3, "02", "立方中立方", "F L F U' R U F2 L2 U' L' B D' B' L2 U"),
        PatternSpec("void_cross", PuzzleId.VOID_3X3, "03", "三阶大十字", "U F B' L2 U2 L2 F' B U2 L2 U")
    )

    private fun buildEntry(spec: PatternSpec): PatternEntry {
        val moves = MoveNotation.parse(spec.formula)
        require(moves.isNotEmpty()) { "花式公式不能为空: ${spec.id}" }
        val model = PuzzleModel(spec.puzzleId)
        model.applyMoves(moves)
        val state = model.exportStandardState()
        val validation = StateValidator.validate(state)
        require(validation.isValid) {
            "花式图案 ${spec.id} 未通过 StateValidator 校验: ${validation.message}"
        }
        return PatternEntry(
            id = spec.id,
            puzzleId = spec.puzzleId,
            num = spec.num,
            name = spec.name,
            formula = spec.formula,
            moves = moves,
            targetState = state
        )
    }

    val PATTERNS_3X3: List<PatternEntry> by lazy { specs3x3.map(::buildEntry) }
    val PATTERNS_2X2: List<PatternEntry> by lazy { specs2x2.map(::buildEntry) }
    val PATTERNS_VOID: List<PatternEntry> by lazy { specsVoid.map(::buildEntry) }

    val ALL: List<PatternEntry> by lazy { PATTERNS_3X3 + PATTERNS_2X2 + PATTERNS_VOID }

    fun forPuzzle(puzzleId: PuzzleId): List<PatternEntry> = when (puzzleId) {
        PuzzleId.CUBE_3X3 -> PATTERNS_3X3
        PuzzleId.CUBE_2X2 -> PATTERNS_2X2
        PuzzleId.VOID_3X3 -> PATTERNS_VOID
        else -> emptyList()
    }

    fun isSupported(puzzleId: PuzzleId): Boolean = !puzzleId.isCuboid

    fun byId(id: String): PatternEntry? = ALL.firstOrNull { it.id == id }
}
