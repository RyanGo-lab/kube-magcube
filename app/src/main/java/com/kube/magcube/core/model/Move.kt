package com.kube.magcube.core.model

import kotlin.math.PI
import kotlin.random.Random

/**
 * 单层旋转动作。
 * turns 规范化为 1（顺时针 90°）、2（180°）、3（逆时针 90°）。
 */
data class Move(val face: Face, val turns: Int) {
    init {
        require(turns in 1..3) { "Move turns must be 1, 2, or 3, got $turns" }
    }

    fun format(): String = when (turns) {
        1 -> face.symbol.toString()
        2 -> "${face.symbol}2"
        3 -> "${face.symbol}'"
        else -> face.symbol.toString()
    }

    fun inverse(): Move = Move(face, (4 - turns) % 4)

    /**
     * 绕该面外法线旋转的弧度值（顺时针 90° 为 -π/2，逆时针 90° 为 +π/2，180° 为 -π）。
     */
    fun radAngle(): Float {
        val signedQuarter = if (turns == 3) -1 else turns
        return (-signedQuarter * (PI * 0.5)).toFloat()
    }

    fun zhLabel(): String {
        val deg = when (turns) {
            2 -> "180° · 转两下"
            3 -> "逆时针 90°"
            else -> "顺时针 90°"
        }
        return "${face.zh} · $deg"
    }

    override fun toString(): String = format()
}

object MoveNotation {

    fun parse(formula: String): List<Move> {
        val trimmed = formula.trim()
        if (trimmed.isEmpty()) return emptyList()
        val out = ArrayList<Move>()
        for (token in trimmed.split(Regex("\\s+"))) {
            if (token.isEmpty()) continue
            val face = Face.fromChar(token[0]) ?: continue
            val suffix = token.substring(1)
            val turns = when {
                suffix.contains("'") || suffix.contains("’") -> 3
                suffix.contains("2") -> 2
                else -> 1
            }
            out.add(Move(face, turns))
        }
        return out
    }

    fun formatSequence(seq: List<Move>): String = seq.joinToString(" ") { it.format() }

    /**
     * 化简步序：合并连续同面步，并处理对立面（可交换）之间的合并，如 U D U' -> D。
     */
    fun simplify(seq: List<Move>): List<Move> {
        val out = ArrayList<Move>(seq.size)
        for (m in seq) {
            var curFace = m.face
            var curTurns = ((m.turns % 4) + 4) % 4
            if (curTurns == 0) continue

            // 若与前一步同面直接合并；若与前两步同面且前一步为其对立面，也可跨对立面合并
            var merged = false
            if (out.isNotEmpty() && out.last().face == curFace) {
                val sum = (out.last().turns + curTurns) % 4
                out.removeAt(out.lastIndex)
                if (sum != 0) out.add(Move(curFace, sum))
                merged = true
            } else if (out.size >= 2 && out.last().face == curFace.opposite() && out[out.lastIndex - 1].face == curFace) {
                val opp = out.removeAt(out.lastIndex)
                val sum = (out.last().turns + curTurns) % 4
                out.removeAt(out.lastIndex)
                if (sum != 0) out.add(Move(curFace, sum))
                out.add(opp)
                merged = true
            }
            if (!merged) {
                out.add(Move(curFace, curTurns))
            }
        }
        return out
    }

    /**
     * 返回某款魔方在物理上合法的全部单层步集。
     * 关键约束：
     * - 3×2×1 严禁 U/D，仅允许 {R2, L2, F2, B2}。
     * - 2×2×3 / 3×3×2 的 U/D 允许 90°/180°/270°，R/L/F/B 仅允许 180°。
     */
    fun allowedMoves(puzzleId: PuzzleId): List<Move> = when (puzzleId) {
        PuzzleId.CUBE_3X3, PuzzleId.VOID_3X3 -> {
            Face.STANDARD_ORDER.flatMap { f -> listOf(Move(f, 1), Move(f, 2), Move(f, 3)) }
        }
        PuzzleId.CUBE_2X2 -> {
            listOf(Face.U, Face.R, Face.F).flatMap { f -> listOf(Move(f, 1), Move(f, 2), Move(f, 3)) }
        }
        PuzzleId.CUBOID_3X2X1 -> {
            listOf(Move(Face.R, 2), Move(Face.L, 2), Move(Face.F, 2), Move(Face.B, 2))
        }
        PuzzleId.CUBOID_2X2X3, PuzzleId.CUBOID_3X3X2 -> {
            listOf(
                Move(Face.U, 1), Move(Face.U, 2), Move(Face.U, 3),
                Move(Face.D, 1), Move(Face.D, 2), Move(Face.D, 3),
                Move(Face.R, 2), Move(Face.L, 2), Move(Face.F, 2), Move(Face.B, 2)
            )
        }
    }

    /**
     * 生成合法且非平凡的随机打乱步序。
     */
    fun makeScramble(
        puzzleId: PuzzleId,
        random: Random = Random.Default,
        length: Int? = null
    ): List<Move> {
        val targetLen = length ?: when (puzzleId) {
            PuzzleId.CUBE_3X3, PuzzleId.VOID_3X3 -> 18
            PuzzleId.CUBE_2X2 -> 10
            PuzzleId.CUBOID_3X2X1 -> 10
            PuzzleId.CUBOID_2X2X3 -> 14
            PuzzleId.CUBOID_3X3X2 -> 16
        }
        val pool = allowedMoves(puzzleId)
        val out = ArrayList<Move>(targetLen)
        var attempts = 0
        while (out.size < targetLen && attempts < targetLen * 10) {
            attempts++
            val lastFace = out.lastOrNull()?.face
            val prevFace = if (out.size >= 2) out[out.size - 2].face else null
            val candidates = pool.filter { mv ->
                mv.face != lastFace && !(lastFace == mv.face.opposite() && prevFace == mv.face)
            }
            if (candidates.isEmpty()) break
            out.add(candidates[random.nextInt(candidates.size)])
        }
        return simplify(out)
    }
}
