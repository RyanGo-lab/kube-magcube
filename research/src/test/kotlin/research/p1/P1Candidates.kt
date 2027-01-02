package research.p1

import com.kube.magcube.camera.CellConfidence
import com.kube.magcube.camera.CellKey
import com.kube.magcube.camera.CellSampleResult
import com.kube.magcube.camera.ColorScience
import com.kube.magcube.camera.LabColor
import com.kube.magcube.camera.LabColorResolver
import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.StandardCubeState
import com.kube.magcube.core.model.StickerColor
import com.kube.magcube.core.solver.StateValidator
import com.kube.magcube.core.solver.ValidationResult
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * P1 红橙误识别研究：基线复刻 + 3 个独立开源启发候选算法（均在研究目录隔离实现，不改正式源码）。
 *
 * 严格保留既有算法：
 * - L1 去反光中位数采样（CellPixelSampler.aggregateSamples）
 * - 动态中心锚点（LabColorResolver.buildDynamicPrototypes）
 * - 数量守恒匈牙利分配（LabColorResolver.solveQuantityConservedAssignment）
 * - CIEDE2000 & StateValidator 物理/群论校验
 *
 * 候选定义：
 * - Baseline_Formal：直接调用正式 LabColorResolver.auditScannedCube（真基线）
 * - Baseline_Replica：研究管线复刻（用于验证与正式基线一致性，同时导出 L2 阶段指标）
 * - CandB_OKLCh：OKLab / OKLCh 色相-明度代价（参考 Björn Ottosson OKLab，MIT）
 * - CandC_VonKries_LinearNorm：白中心+Shades-of-Gray 线性光 Von Kries 色适应 + 线性面间照度对齐（参考 Colour-Science，BSD-3），直接喂入正式 auditScannedCube
 * - CandD_CornerChirality：3×3 角块右手手性锚定 R/O + 实测角块精修 R/O 原型（受 rubiks-color-resolver 块拓扑约束启发，MIT，独立重写）
 * - Combo_C_plus_D：消融组合（仅作参考，与独立 A/B 分列）
 */
object P1Candidates {

    data class RunOutput(
        val method: String,
        val l2Assigned: Map<CellKey, StickerColor>,
        val finalState: StandardCubeState,
        val passedValidation: Boolean,
        val autoRepaired: Boolean,
        val cornerAnchorsUsed: Int = 0
    )

    // ==================== 色彩空间辅助（纯 JVM，无 8-bit 截断） ====================

    private const val XN = 0.95047
    private const val YN = 1.00000
    private const val ZN = 1.08883
    private const val EPS = 216.0 / 24389.0
    private const val KAPPA = 24389.0 / 27.0

    private fun labF(t: Double): Double =
        if (t > EPS) cbrt(t) else (KAPPA * t + 16.0) / 116.0

    private fun labFInv(f: Double): Double {
        val f3 = f * f * f
        return if (f3 > EPS) f3 else (116.0 * f - 16.0) / KAPPA
    }

    /** CIE Lab (D65) -> 线性 sRGB（不截断上限，保留 HDR 动态范围）。 */
    fun labToLinearRgb(lab: LabColor): DoubleArray {
        val fy = (lab.l + 16.0) / 116.0
        val fx = fy + lab.a / 500.0
        val fz = fy - lab.b / 200.0
        val x = labFInv(fx) * XN
        val y = labFInv(fy) * YN
        val z = labFInv(fz) * ZN
        val r = 3.2404542 * x - 1.5371385 * y - 0.4985314 * z
        val g = -0.9692660 * x + 1.8760108 * y + 0.0415560 * z
        val b = 0.0556434 * x - 0.2040259 * y + 1.0572252 * z
        return doubleArrayOf(max(0.0, r), max(0.0, g), max(0.0, b))
    }

    /** 线性 sRGB -> CIE Lab (D65)，无 8-bit 量化损失。 */
    fun linearRgbToLab(r: Double, g: Double, b: Double): LabColor {
        val cr = max(0.0, r)
        val cg = max(0.0, g)
        val cb = max(0.0, b)
        val x = (0.4124564 * cr + 0.3575761 * cg + 0.1804375 * cb) / XN
        val y = (0.2126729 * cr + 0.7151522 * cg + 0.0721750 * cb) / YN
        val z = (0.0193339 * cr + 0.1191920 * cg + 0.9503041 * cb) / ZN
        val fx = labF(x); val fy = labF(y); val fz = labF(z)
        return LabColor(116.0 * fy - 16.0, 500.0 * (fx - fy), 200.0 * (fy - fz))
    }

    /**
     * Björn Ottosson OKLab（MIT License）：线性 sRGB -> (L, a, b)。
     * 相比 CIE Lab，在红-橙-黄高饱和区域的等色相线更直，抗曝光缩放漂移更强。
     */
    data class OkLab(val l: Double, val a: Double, val b: Double) {
        val c: Double get() = hypot(a, b)
    }

    fun labToOkLab(lab: LabColor): OkLab {
        val rgb = labToLinearRgb(lab)
        val r = rgb[0]; val g = rgb[1]; val b = rgb[2]
        val l = 0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b
        val m = 0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b
        val s = 0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b
        val l_ = cbrt(max(0.0, l))
        val m_ = cbrt(max(0.0, m))
        val s_ = cbrt(max(0.0, s))
        return OkLab(
            l = 0.2104542553 * l_ + 0.7936177850 * m_ - 0.0040720468 * s_,
            a = 1.9779984951 * l_ - 2.4285922050 * m_ + 0.4505937099 * s_,
            b = 0.0259040371 * l_ + 0.7827717662 * m_ - 0.8086757660 * s_
        )
    }

    /** 候选 B：OKLCh 色相-色度加权代价（乘以 100 对齐 CIE Lab 数值量级，保证 L3 阈值一致）。 */
    fun okLchColorCost(lab: LabColor, proto: LabColor, color: StickerColor): Double {
        val ok1 = labToOkLab(lab)
        val ok2 = labToOkLab(proto)
        val dL = (ok1.l - ok2.l) * 100.0
        val da = (ok1.a - ok2.a) * 100.0
        val db = (ok1.b - ok2.b) * 100.0
        val c1 = ok1.c * 100.0
        val c2 = ok2.c * 100.0
        val cAvg = 0.5 * (c1 + c2)
        val dHueRad = if (c1 > 2.5 && c2 > 2.5) {
            var dh = abs(atan2(ok1.b, ok1.a) - atan2(ok2.b, ok2.a))
            if (dh > PI) dh = 2.0 * PI - dh
            dh
        } else 0.0
        val hueTerm = cAvg * dHueRad
        // 红/橙对色相角权重更高，减少明度与红通道削波干扰
        val hueWeight = if (color == StickerColor.R || color == StickerColor.O) 4.2 else 2.6
        val lWeight = if (color == StickerColor.R || color == StickerColor.O) 0.45 else 0.55
        var dist = sqrt(lWeight * dL * dL + 1.6 * da * da + 1.6 * db * db + hueWeight * hueTerm * hueTerm)
        // 保持与正式实现一致的白块低饱和护栏
        if (color == StickerColor.W) {
            val cAb = ColorScience.chroma(lab)
            if (cAb > 18.0) dist += (cAb - 18.0) * 1.6
            if (lab.l < proto.l - 16.0 && cAb > 14.0) dist += 25.0
            val (_, s1, _) = ColorScience.labToHsv(lab)
            if (lab.l < 52.0 && s1 > 0.38 && cAb > 6.0) dist += 40.0 + (s1 - 0.38) * 80.0
        }
        return dist
    }

    // ==================== 正式管线同款底层工具（复用 internal/public API） ====================

    private fun normalizeLabByFaceCenter(
        lab: LabColor,
        measuredCenterLab: LabColor,
        referenceCenterLab: LabColor
    ): LabColor {
        val rawGain = referenceCenterLab.l / measuredCenterLab.l.coerceAtLeast(18.0)
        val lGain = rawGain.coerceIn(0.72, 1.38)
        val chromaGain = (0.76 + 0.24 * lGain).coerceIn(0.85, 1.12)
        return LabColor(
            l = (lab.l * lGain).coerceIn(0.0, 100.0),
            a = lab.a * chromaGain,
            b = lab.b * chromaGain
        )
    }

    private fun collectSamples(rawSamples: Map<Face, List<CellSampleResult?>>): Pair<List<CellKey>, LinkedHashMap<CellKey, CellSampleResult>> {
        val allCells = ArrayList<CellKey>(54)
        val sampleMap = LinkedHashMap<CellKey, CellSampleResult>(54)
        for (face in Face.STANDARD_ORDER) {
            val list = rawSamples[face]?.let { ColorScience.recoverShadow(it) }
            for (r in 0 until 3) for (c in 0 until 3) {
                val key = CellKey(face, r, c)
                allCells.add(key)
                val s = list?.getOrNull(r * 3 + c)
                if (s != null) sampleMap[key] = s
            }
        }
        return allCells to sampleMap
    }

    private fun buildState(assigned: Map<CellKey, StickerColor>): StandardCubeState {
        val faceMap = LinkedHashMap<Face, List<StickerColor?>>(6)
        for (face in Face.STANDARD_ORDER) {
            val list = ArrayList<StickerColor?>(9)
            for (r in 0 until 3) for (c in 0 until 3) list.add(assigned[CellKey(face, r, c)])
            faceMap[face] = list
        }
        return StandardCubeState(PuzzleId.CUBE_3X3, faceMap)
    }

    private fun computeConfidences(
        cells: List<CellKey>,
        assigned: Map<CellKey, StickerColor>,
        costByCell: Map<CellKey, DoubleArray>,
        sampleMap: Map<CellKey, CellSampleResult>
    ): Map<CellKey, CellConfidence> {
        val out = LinkedHashMap<CellKey, CellConfidence>(cells.size)
        for (cell in cells) {
            val cur = assigned[cell] ?: continue
            val costs = costByCell[cell] ?: continue
            val curCost = costs[cur.ordinal]
            val others = StickerColor.entries.filter { it != cur }.sortedBy { costs[it.ordinal] }
            val rawMargin = costs[others[0].ordinal] - curCost
            val overExp = sampleMap[cell]?.overexposedRatio ?: 0f
            out[cell] = CellConfidence(cell, cur, others[0], others[1], rawMargin - overExp * 18.0, overExp)
        }
        return out
    }

    /** 复刻正式 L3 Auto-Heal（1-swap / 2-swap / 3-cycle），直接复用 internal findInvalidPieceCells 和 StateValidator。 */
    private fun attemptL3RepairReplica(
        initialAssigned: Map<CellKey, StickerColor>,
        costByCell: Map<CellKey, DoubleArray>,
        confidences: Map<CellKey, CellConfidence>,
        lockedKeys: Set<CellKey>
    ): Pair<Map<CellKey, StickerColor>, ValidationResult>? {
        val initState = buildState(initialAssigned)
        val badBlockCells = LabColorResolver.findInvalidPieceCells(initState)

        fun isSameFamilyPair(a: StickerColor, b: StickerColor): Boolean =
            (a == StickerColor.R && b == StickerColor.O) || (a == StickerColor.O && b == StickerColor.R) ||
                (a == StickerColor.W && b == StickerColor.Y) || (a == StickerColor.Y && b == StickerColor.W) ||
                (a == StickerColor.G && b == StickerColor.B) || (a == StickerColor.B && b == StickerColor.G)

        val top8Ambiguous = confidences.values.asSequence()
            .filter { it.cell !in lockedKeys }
            .sortedBy { c -> c.margin + if (isSameFamilyPair(c.assignedColor, c.bestAlternative)) -4.0 else 0.0 }
            .map { it.cell }.take(8).toList()

        val badPool = confidences.values.asSequence()
            .filter { it.cell !in lockedKeys && it.cell in badBlockCells }
            .sortedBy { it.margin }.map { it.cell }.take(8).toList()

        val candidateSet = LinkedHashSet<CellKey>(14)
        candidateSet.addAll(badPool); candidateSet.addAll(top8Ambiguous)
        val orderedCandidates = candidateSet.take(12)
        if (orderedCandidates.size < 2) return null

        data class SwapCand(val a: CellKey, val b: CellKey, val deltaCost: Double, val sameFamily: Boolean)
        val swaps = ArrayList<SwapCand>()
        for (i in orderedCandidates.indices) {
            val a = orderedCandidates[i]; val ca = initialAssigned[a] ?: continue; val cA = costByCell[a] ?: continue
            for (j in i + 1 until orderedCandidates.size) {
                val b = orderedCandidates[j]; val cb = initialAssigned[b] ?: continue
                if (ca == cb) continue
                val cB = costByCell[b] ?: continue
                val delta = (cA[cb.ordinal] + cB[ca.ordinal]) - (cA[ca.ordinal] + cB[cb.ordinal])
                if (delta <= 65.0) swaps.add(SwapCand(a, b, delta, isSameFamilyPair(ca, cb)))
            }
        }
        swaps.sortBy { it.deltaCost }

        var bestResult: Pair<Map<CellKey, StickerColor>, ValidationResult>? = null
        var bestDelta = Double.POSITIVE_INFINITY

        for (sw in swaps) {
            if (sw.deltaCost >= bestDelta) break
            val trial = HashMap(initialAssigned)
            trial[sw.a] = initialAssigned[sw.b]!!; trial[sw.b] = initialAssigned[sw.a]!!
            val vr = StateValidator.validate(buildState(trial))
            if (vr.isValid) { bestResult = trial to vr; bestDelta = sw.deltaCost; break }
        }

        val prioritized = swaps.sortedWith(compareByDescending<SwapCand> { it.sameFamily }.thenBy { it.deltaCost }).take(28)
        data class DoubleSwapCand(val s1: SwapCand, val s2: SwapCand, val totalDelta: Double, val famScore: Int)
        val doubleSwaps = ArrayList<DoubleSwapCand>(400)
        for (i in prioritized.indices) {
            val s1 = prioritized[i]
            for (j in i + 1 until prioritized.size) {
                val s2 = prioritized[j]
                if (s1.a == s2.a || s1.a == s2.b || s1.b == s2.a || s1.b == s2.b) continue
                val td = s1.deltaCost + s2.deltaCost
                if (td > 95.0) continue
                doubleSwaps.add(DoubleSwapCand(s1, s2, td, (if (s1.sameFamily) 1 else 0) + (if (s2.sameFamily) 1 else 0)))
            }
        }
        doubleSwaps.sortWith(compareBy<DoubleSwapCand> { it.totalDelta }.thenByDescending { it.famScore })
        var tested = 0
        for (ds in doubleSwaps) {
            if (tested >= 400 || ds.totalDelta >= bestDelta) break
            tested++
            val trial = HashMap(initialAssigned)
            val t1 = trial[ds.s1.a]!!; trial[ds.s1.a] = trial[ds.s1.b]!!; trial[ds.s1.b] = t1
            val t2 = trial[ds.s2.a]!!; trial[ds.s2.a] = trial[ds.s2.b]!!; trial[ds.s2.b] = t2
            val vr = StateValidator.validate(buildState(trial))
            if (vr.isValid) { bestResult = trial to vr; bestDelta = ds.totalDelta; break }
        }
        if (bestResult != null) return bestResult

        val top8 = orderedCandidates.take(8)
        data class Cycle3(val a: CellKey, val b: CellKey, val c: CellKey, val fwd: Boolean, val delta: Double)
        val cycles = ArrayList<Cycle3>()
        for (i in top8.indices) {
            val a = top8[i]; val ca = initialAssigned[a] ?: continue; val cA = costByCell[a] ?: continue
            for (j in i + 1 until top8.size) {
                val b = top8[j]; val cb = initialAssigned[b] ?: continue; val cB = costByCell[b] ?: continue
                for (k in j + 1 until top8.size) {
                    val c = top8[k]; val cc = initialAssigned[c] ?: continue; val cC = costByCell[c] ?: continue
                    if (ca == cb && cb == cc) continue
                    val base = cA[ca.ordinal] + cB[cb.ordinal] + cC[cc.ordinal]
                    val d1 = (cA[cc.ordinal] + cB[ca.ordinal] + cC[cb.ordinal]) - base
                    if (d1 <= 75.0) cycles.add(Cycle3(a, b, c, true, d1))
                    val d2 = (cA[cb.ordinal] + cB[cc.ordinal] + cC[ca.ordinal]) - base
                    if (d2 <= 75.0) cycles.add(Cycle3(a, b, c, false, d2))
                }
            }
        }
        cycles.sortBy { it.delta }
        for (cy in cycles.take(80)) {
            val trial = HashMap(initialAssigned)
            val ca = trial[cy.a]!!; val cb = trial[cy.b]!!; val cc = trial[cy.c]!!
            if (cy.fwd) { trial[cy.a] = cc; trial[cy.b] = ca; trial[cy.c] = cb }
            else { trial[cy.a] = cb; trial[cy.b] = cc; trial[cy.c] = ca }
            val vr = StateValidator.validate(buildState(trial))
            if (vr.isValid) return trial to vr
        }
        return null
    }

    // ==================== 候选 C 预处理器：Von Kries 色适应 + 线性面间照度对齐 ====================

    /**
     * 候选 C：纯前处理（不改 L2/L3/L4），做两件事：
     * 1. 在线性 RGB 空间估计全局光源增益（白中心锚点 + Shades-of-Gray p=6 混合）并做 Von Kries 对角色适应；
     * 2. 用 6 面中心线性亮度比对每面全部 9 格（含中心自身！）做统一线性照度对齐，
     *    消除正式 auditScannedCube 中「其他格做了面归一化、但跨面颜色原型未归一化」的参照系不一致。
     */
    fun preprocessVonKriesLinearNorm(
        rawSamples: Map<Face, List<CellSampleResult?>>,
        referencePalette: Map<StickerColor, LabColor> = ColorScience.defaultReferenceLabPalette()
    ): Map<Face, List<CellSampleResult?>> {
        val (_, sampleMap) = collectSamples(rawSamples)
        if (sampleMap.size < 54) return rawSamples

        val (_, lockedCenters) = LabColorResolver.buildDynamicPrototypes(PuzzleId.CUBE_3X3, sampleMap, referencePalette)

        // 转线性 RGB
        val linMap = LinkedHashMap<CellKey, DoubleArray>(54)
        for ((k, v) in sampleMap) linMap[k] = labToLinearRgb(v.lab)

        // 1) Shades-of-Gray (Minkowski p=6) 光源估计
        var sr = 0.0; var sg = 0.0; var sb = 0.0
        for (rgb in linMap.values) {
            sr += rgb[0].pow(6.0); sg += rgb[1].pow(6.0); sb += rgb[2].pow(6.0)
        }
        val n = linMap.size.toDouble()
        var sogR = (sr / n).pow(1.0 / 6.0)
        var sogG = (sg / n).pow(1.0 / 6.0)
        var sogB = (sb / n).pow(1.0 / 6.0)
        val sogY = (0.2126 * sogR + 0.7152 * sogG + 0.0722 * sogB).coerceAtLeast(1e-4)
        sogR /= sogY; sogG /= sogY; sogB /= sogY

        // 2) 白中心锚点光源估计（若白中心未过曝）
        val whiteCenterKey = lockedCenters.entries.firstOrNull { it.value == StickerColor.W }?.key
        val whiteSample = whiteCenterKey?.let { sampleMap[it] }
        val (estR, estG, estB) = if (whiteCenterKey != null && whiteSample != null && !whiteSample.isOverexposed) {
            val w = linMap[whiteCenterKey]!!
            val wy = (0.2126 * w[0] + 0.7152 * w[1] + 0.0722 * w[2]).coerceAtLeast(1e-4)
            val wr = w[0] / wy; val wg = w[1] / wy; val wb = w[2] / wy
            Triple(0.75 * wr + 0.25 * sogR, 0.75 * wg + 0.25 * sogG, 0.75 * wb + 0.25 * sogB)
        } else {
            Triple(sogR, sogG, sogB)
        }

        val adaptR = (1.0 / estR.coerceAtLeast(0.25)).coerceIn(0.55, 1.85)
        val adaptG = (1.0 / estG.coerceAtLeast(0.25)).coerceIn(0.55, 1.85)
        val adaptB = (1.0 / estB.coerceAtLeast(0.25)).coerceIn(0.55, 1.85)

        // 纯全局 Von Kries 线性色适应（不做按硬编码参考色板的逐面亮度硬缩放，避免破坏非标低对比魔方本身的红橙明度差）
        val out = LinkedHashMap<Face, List<CellSampleResult?>>(6)
        for (face in Face.STANDARD_ORDER) {
            val list = ArrayList<CellSampleResult?>(9)
            for (r in 0 until 3) for (c in 0 until 3) {
                val k = CellKey(face, r, c)
                val orig = sampleMap[k]!!
                val rgb = linMap[k]!!
                val newLab = linearRgbToLab(rgb[0] * adaptR, rgb[1] * adaptG, rgb[2] * adaptB)
                list.add(orig.copy(lab = newLab, previewRgb = ColorScience.labToRgbInt(newLab)))
            }
            out[face] = list
        }
        return out
    }

    // ==================== 候选 D：3×3 角块手性锚定 R/O + 实测角块精修原型 ====================

    /** 3×3 的 8 个角块，每个角块 3 个 CellKey 按右手外法线顺序列出：(f0 × f1) · f2 == +1。 */
    private val corners3x3RightHanded: List<List<CellKey>> by lazy {
        val byCoord = LinkedHashMap<Triple<Int, Int, Int>, MutableList<CellKey>>()
        for (face in Face.STANDARD_ORDER) {
            for (r in listOf(0, 2)) for (c in listOf(0, 2)) {
                val coord = faceCellToGrid3x3(face, r, c)
                byCoord.getOrPut(coord) { ArrayList(3) }.add(CellKey(face, r, c))
            }
        }
        byCoord.values.map { list ->
            require(list.size == 3)
            val a = list[0].face; val b = list[1].face; val c = list[2].face
            val det = crossDot(a.ax, a.ay, a.az, b.ax, b.ay, b.az, c.ax, c.ay, c.az)
            if (det > 0) listOf(list[0], list[1], list[2]) else listOf(list[0], list[2], list[1])
        }
    }

    private fun faceCellToGrid3x3(face: Face, r: Int, c: Int): Triple<Int, Int, Int> = when (face) {
        Face.U -> Triple(2 * c - 2, 2, 2 * r - 2)
        Face.R -> Triple(2, 2 - 2 * r, 2 - 2 * c)
        Face.F -> Triple(2 * c - 2, 2 - 2 * r, 2)
        Face.D -> Triple(2 * c - 2, -2, 2 - 2 * r)
        Face.L -> Triple(-2, 2 - 2 * r, 2 * c - 2)
        Face.B -> Triple(2 - 2 * c, 2 - 2 * r, -2)
    }

    private fun crossDot(ax: Int, ay: Int, az: Int, bx: Int, by: Int, bz: Int, cx: Int, cy: Int, cz: Int): Int {
        val rx = ay * bz - az * by
        val ry = az * bx - ax * bz
        val rz = ax * by - ay * bx
        return rx * cx + ry * cy + rz * cz
    }

    private fun cross(ax: Int, ay: Int, az: Int, bx: Int, by: Int, bz: Int): IntArray =
        intArrayOf(ay * bz - az * by, az * bx - ax * bz, ax * by - ay * bx)

    private data class CornerRoAnchor(val cell: CellKey, val forcedColor: StickerColor, val confidence: Double)

    /**
     * 从初版代价矩阵提取高置信度角块手性 R/O 锚点：
     * 在右手标准配色 (W:+Y, Y:-Y, G:+Z, B:-Z, R:+X, O:-X) 下，任何合法转法均属于 SO(3) (det=+1)。
     * 故若角块上已有清晰判定的 {W,Y} 与 {G,B}，则第三格的 {R,O} 由叉积唯一决定！
     */
    private fun inferCornerRoAnchors(
        costByCell: Map<CellKey, DoubleArray>,
        initialL2: Map<CellKey, StickerColor>,
        minNonWarmMargin: Double = 3.5
    ): List<CornerRoAnchor> {
        val raw = ArrayList<CornerRoAnchor>(8)
        for (corner in corners3x3RightHanded) {
            val cList = corner.mapNotNull { initialL2[it] }
            if (cList.size != 3) continue

            // 找一个 {W,Y}、一个 {G,B}、一个剩余格（且剩余格为暖色或次优为暖色）
            val wyIdx = cList.indexOfFirst { it == StickerColor.W || it == StickerColor.Y }
            val gbIdx = cList.indexOfFirst { it == StickerColor.G || it == StickerColor.B }
            if (wyIdx < 0 || gbIdx < 0 || wyIdx == gbIdx) continue
            val roIdx = 3 - wyIdx - gbIdx
            val roCol = cList[roIdx]
            if (roCol != StickerColor.R && roCol != StickerColor.O) continue

            // 计算 {W,Y} 与 {G,B} 两格的判别裕度（相对非本色的最小代价）
            fun marginOf(cell: CellKey, assigned: StickerColor): Double {
                val arr = costByCell[cell] ?: return 0.0
                val self = arr[assigned.ordinal]
                val bestOther = StickerColor.entries.filter { it != assigned }.minOf { arr[it.ordinal] }
                return bestOther - self
            }
            val mWY = marginOf(corner[wyIdx], cList[wyIdx])
            val mGB = marginOf(corner[gbIdx], cList[gbIdx])
            val conf = minOf(mWY, mGB)
            if (conf < minNonWarmMargin) continue

            // 右手顺序 (0,1,2)：若 (wyIdx, gbIdx, roIdx) 为偶排列则 h(RO) = h(WY) × h(GB)，否则反向
            val isEven = (wyIdx == 0 && gbIdx == 1) || (wyIdx == 1 && gbIdx == 2) || (wyIdx == 2 && gbIdx == 0)
            val fWY = cList[wyIdx].homeFace
            val fGB = cList[gbIdx].homeFace
            val vec = if (isEven) {
                cross(fWY.ax, fWY.ay, fWY.az, fGB.ax, fGB.ay, fGB.az)
            } else {
                cross(fGB.ax, fGB.ay, fGB.az, fWY.ax, fWY.ay, fWY.az)
            }
            val forced = when {
                vec[0] == 1 && vec[1] == 0 && vec[2] == 0 -> StickerColor.R
                vec[0] == -1 && vec[1] == 0 && vec[2] == 0 -> StickerColor.O
                else -> continue
            }
            raw.add(CornerRoAnchor(corner[roIdx], forced, conf))
        }

        // 物理守恒守卫：3×3 最多 4 个红角块、4 个橙角块；超额时按置信度截断
        val rAnchors = raw.filter { it.forcedColor == StickerColor.R }.sortedByDescending { it.confidence }.take(4)
        val oAnchors = raw.filter { it.forcedColor == StickerColor.O }.sortedByDescending { it.confidence }.take(4)
        return rAnchors + oAnchors
    }

    // ==================== 统一评测入口 ====================

    fun runBaselineFormal(
        rawSamples: Map<Face, List<CellSampleResult?>>,
        referencePalette: Map<StickerColor, LabColor> = ColorScience.defaultReferenceLabPalette()
    ): RunOutput {
        val res = LabColorResolver.auditScannedCube(PuzzleId.CUBE_3X3, rawSamples, referencePalette)
        val finalMap = SyntheticScanSimulator.truthMap(res.resolvedState)
        return RunOutput(
            method = "Baseline_Formal",
            l2Assigned = finalMap, // formal 接口不单独暴露 L2，L2 指标由 Baseline_Replica 给出
            finalState = res.resolvedState,
            passedValidation = res.passed,
            autoRepaired = res.autoCorrectedCells.isNotEmpty()
        )
    }

    fun runCandCVonKriesFormal(
        rawSamples: Map<Face, List<CellSampleResult?>>,
        referencePalette: Map<StickerColor, LabColor> = ColorScience.defaultReferenceLabPalette()
    ): RunOutput {
        val adapted = preprocessVonKriesLinearNorm(rawSamples, referencePalette)
        // 用内部 Replica 拿 L2，用正式 auditScannedCube 拿最终态（两者一致）
        val rep = runConfigurable("CandC_VonKries", adapted, referencePalette, useOkLch = false, useCornerChirality = false)
        val formal = LabColorResolver.auditScannedCube(PuzzleId.CUBE_3X3, adapted, referencePalette)
        return RunOutput(
            method = "CandC_VonKries",
            l2Assigned = rep.l2Assigned,
            finalState = formal.resolvedState,
            passedValidation = formal.passed,
            autoRepaired = formal.autoCorrectedCells.isNotEmpty()
        )
    }

    fun runConfigurable(
        name: String,
        rawSamples: Map<Face, List<CellSampleResult?>>,
        referencePalette: Map<StickerColor, LabColor> = ColorScience.defaultReferenceLabPalette(),
        useOkLch: Boolean = false,
        useCornerChirality: Boolean = false,
        preprocessVonKries: Boolean = false
    ): RunOutput {
        val inputSamples = if (preprocessVonKries) preprocessVonKriesLinearNorm(rawSamples, referencePalette) else rawSamples
        val (allCells, sampleMap) = collectSamples(inputSamples)
        val (prototypes, lockedCenters) = LabColorResolver.buildDynamicPrototypes(PuzzleId.CUBE_3X3, sampleMap, referencePalette)
        val expectedCounts = LabColorResolver.expectedColorCounts(PuzzleId.CUBE_3X3)

        val faceCenterAnchors = LinkedHashMap<Face, Pair<StickerColor, LabColor>>(6)
        for ((centerKey, centerCol) in lockedCenters) {
            if (centerKey.row != 1 || centerKey.col != 1) continue
            faceCenterAnchors[centerKey.face] = centerCol to sampleMap[centerKey]!!.lab
        }

        val normLabByCell = LinkedHashMap<CellKey, LabColor>(54)
        val costMatrixByCell = LinkedHashMap<CellKey, DoubleArray>(54)
        for (cell in allCells) {
            val rawLab = sampleMap[cell]!!.lab
            val anchor = faceCenterAnchors[cell.face]
            val refCenter = anchor?.let { referencePalette[it.first] }
            val normLab = if (anchor != null && refCenter != null) {
                normalizeLabByFaceCenter(rawLab, anchor.second, refCenter)
            } else rawLab
            normLabByCell[cell] = normLab

            val costs = DoubleArray(6) { ci ->
                val color = StickerColor.entries[ci]
                val baseProto = prototypes[color] ?: referencePalette[color]!!
                val proto = if (anchor != null && refCenter != null && color == anchor.first) {
                    normalizeLabByFaceCenter(baseProto, anchor.second, refCenter)
                } else baseProto
                if (useOkLch) okLchColorCost(normLab, proto, color)
                else LabColorResolver.weightedColorCost(normLab, proto, color)
            }
            costMatrixByCell[cell] = costs
        }

        var assigned = LabColorResolver.solveQuantityConservedAssignment(
            cells = allCells,
            costByCell = costMatrixByCell,
            expectedCounts = expectedCounts,
            lockedCells = lockedCenters
        )

        var anchorsCount = 0
        if (useCornerChirality) {
            val anchors = inferCornerRoAnchors(costMatrixByCell, assigned)
            anchorsCount = anchors.size
            if (anchors.isNotEmpty()) {
                val anchorCells = anchors.associate { it.cell to it.forcedColor }

                // 1) 角块手性软约束：对违背角块手性的另一暖色施加高惩罚
                for (a in anchors) {
                    val c = costMatrixByCell[a.cell]!!
                    val opp = if (a.forcedColor == StickerColor.R) StickerColor.O else StickerColor.R
                    c[opp.ordinal] += 38.0
                }

                // 2) 用「R/O 中心 + 手性锚定的 R/O 角块」共最多 5+5 实测样本精修 R/O 原型，供剩余 8 个棱块暖色格重估
                val rSamples = ArrayList<Pair<LabColor, Double>>()
                val oSamples = ArrayList<Pair<LabColor, Double>>()
                for ((k, col) in lockedCenters) {
                    if (col == StickerColor.R) rSamples.add(normLabByCell[k]!! to 1.5)
                    if (col == StickerColor.O) oSamples.add(normLabByCell[k]!! to 1.5)
                }
                for (a in anchors) {
                    if (a.forcedColor == StickerColor.R) rSamples.add(normLabByCell[a.cell]!! to 1.0)
                    if (a.forcedColor == StickerColor.O) oSamples.add(normLabByCell[a.cell]!! to 1.0)
                }

                fun weightedMean(pts: List<Pair<LabColor, Double>>): LabColor {
                    var wl = 0.0; var wa = 0.0; var wb = 0.0; var ws = 0.0
                    for ((lab, w) in pts) { wl += lab.l * w; wa += lab.a * w; wb += lab.b * w; ws += w }
                    return LabColor(wl / ws, wa / ws, wb / ws)
                }

                if (rSamples.size >= 2 && oSamples.size >= 2) {
                    val muR = weightedMean(rSamples)
                    val muO = weightedMean(oSamples)
                    for (cell in allCells) {
                        if (cell in lockedCenters || cell in anchorCells) continue
                        val costs = costMatrixByCell[cell]!!
                        val minWarm = minOf(costs[StickerColor.R.ordinal], costs[StickerColor.O.ordinal])
                        val minCool = minOf(
                            costs[StickerColor.W.ordinal], costs[StickerColor.Y.ordinal],
                            costs[StickerColor.G.ordinal], costs[StickerColor.B.ordinal]
                        )
                        // 仅对属于或接近红/橙族的自由格（棱块/未锚定角块）精修 R/O 代价
                        if (minWarm <= minCool + 18.0) {
                            val lab = normLabByCell[cell]!!
                            val newR = if (useOkLch) okLchColorCost(lab, muR, StickerColor.R)
                            else LabColorResolver.weightedColorCost(lab, muR, StickerColor.R)
                            val newO = if (useOkLch) okLchColorCost(lab, muO, StickerColor.O)
                            else LabColorResolver.weightedColorCost(lab, muO, StickerColor.O)
                            costs[StickerColor.R.ordinal] = 0.65 * newR + 0.35 * costs[StickerColor.R.ordinal]
                            costs[StickerColor.O.ordinal] = 0.65 * newO + 0.35 * costs[StickerColor.O.ordinal]
                        }
                    }
                }

                // 重新执行 L2 数量守恒匈牙利分配
                assigned = LabColorResolver.solveQuantityConservedAssignment(
                    cells = allCells,
                    costByCell = costMatrixByCell,
                    expectedCounts = expectedCounts,
                    lockedCells = lockedCenters
                )
            }
        }

        val l2Snapshot = HashMap(assigned)
        val confidences = computeConfidences(allCells, assigned, costMatrixByCell, sampleMap)
        var currentState = buildState(assigned)
        var validation = StateValidator.validate(currentState)
        var repairedFlag = false

        if (!validation.isValid) {
            val repaired = attemptL3RepairReplica(assigned, costMatrixByCell, confidences, lockedCenters.keys)
            if (repaired != null) {
                currentState = buildState(repaired.first)
                validation = repaired.second
                repairedFlag = true
            }
        }

        return RunOutput(
            method = name,
            l2Assigned = l2Snapshot,
            finalState = currentState,
            passedValidation = validation.isValid,
            autoRepaired = repairedFlag,
            cornerAnchorsUsed = anchorsCount
        )
    }
}
