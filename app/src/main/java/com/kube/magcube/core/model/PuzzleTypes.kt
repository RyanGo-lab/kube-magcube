package com.kube.magcube.core.model

/**
 * 严格锁定 6 款方块系魔方（对应 RULES.md 第 1 条）。
 */
enum class PuzzleId(
    val id: String,
    val displayName: String,
    val badge: String,
    val nx: Int,
    val ny: Int,
    val nz: Int,
    val isVoid: Boolean = false
) {
    CUBE_3X3("3x3", "魔方 3×3×3", "3×3×3", 3, 3, 3),
    CUBE_2X2("2x2", "2×2×2", "2×2×2", 2, 2, 2),
    CUBOID_2X2X3("2x2x3", "2×2×3", "2×2×3", 2, 3, 2),
    CUBOID_3X2X1("3x2x1", "3×2×1", "3×2×1", 3, 1, 2),
    CUBOID_3X3X2("3x3x2", "3×3×2", "3×3×2", 3, 2, 3),
    VOID_3X3("void", "Void", "Void", 3, 3, 3, isVoid = true);

    val hasCoreSphere: Boolean
        get() = this == CUBE_3X3 || this == CUBE_2X2

    val isCuboid: Boolean
        get() = this == CUBOID_2X2X3 || this == CUBOID_3X2X1 || this == CUBOID_3X3X2

    /**
     * 各面在标准展开下的 (rows, cols) 尺寸。
     */
    fun faceDims(face: Face): Pair<Int, Int> = when (face) {
        Face.U, Face.D -> nz to nx
        Face.R, Face.L -> ny to nz
        Face.F, Face.B -> ny to nx
    }

    companion object {
        fun fromId(id: String?): PuzzleId = entries.firstOrNull { it.id == id } ?: CUBE_3X3
    }
}

/**
 * 标准 WCA 六面定义（顺序严格对齐 U R F D L B）。
 * 每个面的 axis 为该面的外法线方向；从该面外侧正视顺时针 90° 统一为绕外法线旋转 -π/2。
 */
enum class Face(
    val symbol: Char,
    val ax: Int,
    val ay: Int,
    val az: Int,
    val zh: String
) {
    U('U', 0, 1, 0, "顶层"),
    R('R', 1, 0, 0, "右层"),
    F('F', 0, 0, 1, "前层"),
    D('D', 0, -1, 0, "底层"),
    L('L', -1, 0, 0, "左层"),
    B('B', 0, 0, -1, "后层");

    val defaultColor: StickerColor
        get() = when (this) {
            U -> StickerColor.W
            R -> StickerColor.R
            F -> StickerColor.G
            D -> StickerColor.Y
            L -> StickerColor.O
            B -> StickerColor.B
        }

    val axisFloat: FloatArray get() = floatArrayOf(ax.toFloat(), ay.toFloat(), az.toFloat())

    fun opposite(): Face = when (this) {
        U -> D; D -> U
        R -> L; L -> R
        F -> B; B -> F
    }

    companion object {
        val STANDARD_ORDER: List<Face> = listOf(U, R, F, D, L, B)

        fun fromChar(c: Char): Face? = entries.firstOrNull { it.symbol == c.uppercaseChar() }
    }
}

/**
 * 实拍赛级 6 色纯色注塑本体色板（1:1 复刻 kiri_real_2.html）。
 */
enum class StickerColor(
    val code: Char,
    val defaultHex: String,
    val zhName: String,
    val darkText: Boolean
) {
    W('W', "#F2F3EE", "白", true),
    R('R', "#D92428", "红", false),
    G('G', "#18BD42", "绿", false),
    Y('Y', "#F2E428", "黄", true),
    O('O', "#F36D1B", "橙", false),
    B('B', "#165AD4", "蓝", false);

    val homeFace: Face
        get() = when (this) {
            W -> Face.U
            R -> Face.R
            G -> Face.F
            Y -> Face.D
            O -> Face.L
            B -> Face.B
        }

    fun toRgb01(hexOverride: String? = null): FloatArray {
        val h = (hexOverride ?: defaultHex).removePrefix("#")
        val v = h.toIntOrNull(16) ?: 0xFFFFFF
        return floatArrayOf(
            ((v shr 16) and 0xFF) / 255f,
            ((v shr 8) and 0xFF) / 255f,
            (v and 0xFF) / 255f
        )
    }

    companion object {
        fun fromCode(c: Char): StickerColor? = entries.firstOrNull { it.code == c.uppercaseChar() }
        fun fromFace(face: Face): StickerColor = face.defaultColor
    }
}

/**
 * 3×3 专属 6 款真花式（已将「超级翻转」修正为真 20 步 HTM 最优公式）。
 */
data class CubePattern(
    val id: String,
    val num: String,
    val name: String,
    val moves: String
)

object CubePatterns {
    val ALL: List<CubePattern> = listOf(
        CubePattern("checker", "01", "棋盘格", "R2 L2 U2 D2 F2 B2"),
        CubePattern("spots", "02", "六面中心点", "U D' R L' F B' U D'"),
        CubePattern("cubeincube", "03", "六面回字", "F L F U' R U F2 L2 U' L' B D' B' L2 U"),
        CubePattern("tokyo", "04", "东京十字", "R2 L2 U2 D2 F2 B2 U D' R L' F B' U D'"),
        CubePattern("anaconda", "05", "蟒蛇纹", "L U B' U' R L' B R' F B' D R D' F'"),
        // 真 20 步超级翻转（Michael Reid 最优 20f* 公式：12 棱原地全翻，8 角全不动）
        CubePattern("superflip", "06", "超级翻转", "U R2 F B R B2 R U2 L B2 R U' D' R2 F R' L B2 U2 F2")
    )

    fun byId(id: String): CubePattern? = ALL.firstOrNull { it.id == id }
}
