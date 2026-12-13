package com.kube.magcube.camera

import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.IntOrtho
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.PuzzleModel
import com.kube.magcube.core.model.StandardCubeState
import com.kube.magcube.core.model.StickerColor
import com.kube.magcube.core.solver.StateValidator
import com.kube.magcube.core.solver.ValidationErrorType
import com.kube.magcube.core.solver.ValidationResult
import kotlin.math.abs
import kotlin.math.min

/**
 * 魔方任意一格的统一坐标键（三模共享：相机 / 3D 型号 / 2D 折纸）。
 */
data class CellKey(
    val face: Face,
    val row: Int,
    val col: Int
) {
    fun linearIndex(puzzleId: PuzzleId): Int {
        val (_, cols) = puzzleId.faceDims(face)
        return row * cols + col
    }
}

/**
 * 单个低置信度/异常格子的快修建议。
 */
data class SuspiciousCellFix(
    val cell: CellKey,
    val currentColor: StickerColor?,
    val candidateColors: List<StickerColor>, // 精确 2 个最可能候选色
    val confidenceMargin: Double,
    val reason: String
)

/**
 * 面向玩家的人话诊断结果。
 */
data class HumanDiagnosis(
    val title: String,
    val summary: String,
    val errorType: ValidationErrorType,
    val suspiciousCells: List<SuspiciousCellFix>
)

/**
 * 单格 L2 分配置信度详情。
 */
data class CellConfidence(
    val cell: CellKey,
    val assignedColor: StickerColor,
    val bestAlternative: StickerColor,
    val secondAlternative: StickerColor,
    val margin: Double,
    val overexposedRatio: Float
)

/**
 * CIE Lab L1→L4 全局终审输出。
 */
data class LabAuditResult(
    val passed: Boolean,
    val resolvedState: StandardCubeState,
    val validation: ValidationResult,
    val diagnosis: HumanDiagnosis?,
    val autoCorrectedCells: List<CellKey> = emptyList(),
    val cellConfidences: Map<CellKey, CellConfidence> = emptyMap(),
    val dynamicPrototypes: Map<StickerColor, LabColor> = emptyMap()
)

/**
 * CIE Lab L1→L4 全局终审引擎：
 * - L1：已去反光中位数采样的原始 CIE Lab 色值
 * - 动态基准：3×3 用 6 面中心色（24 手性朝向最优匹配），无中心魔方用引导式 K-Means 6 簇聚类
 * - L2：全局颜色数量守恒最优分配（精确 Kuhn-Munkres 匈牙利算法）+ 置信度差记录
 * - L3：物理块唯一性与对立色互斥纠偏（在低置信度格上做最小代价守恒互换/3-轮换）
 * - L4：调用 Round 1 StateValidator 物理与群论校验 + 生成人话诊断与 Top 2~4 格双色快修建议
 */
object LabColorResolver {

    /**
     * 快速单格实时预览色分类（CIE Lab (a*, b*) 色度轴向分离 + 现代无贴纸色卡）：
     * 1. 白/蓝低饱和度硬性护城河：(S < 0.28 || C_ab < 20.0) 且 L* > 42.0（或阴影中性白 S < 0.30 && C_ab < 22.0 && V > 0.28）直接判白；
     * 2. 色度优先加权距离：sqrt(0.35*dL² + 2.2*da² + 1.5*db² + 1.8*(C_avg*dHueRad)²)；
     * 3. 硬性防黄吞橙护栏：高饱和 (C_ab > 35) 且 a* > +18 且比黄锚点 a* 高 >= 20 时，严禁归类为黄色！
     */
    fun classifyPreviewColor(
        lab: LabColor,
        referencePalette: Map<StickerColor, LabColor> = ColorScience.stickerlessReferenceLabPalette(),
        wbShiftA: Double = 0.0,
        wbShiftB: Double = 0.0
    ): StickerColor {
        val adjLab = if (wbShiftA != 0.0 || wbShiftB != 0.0) {
            LabColor(lab.l, lab.a - wbShiftA, lab.b - wbShiftB)
        } else {
            lab
        }
        val (_, s, v) = ColorScience.labToHsv(adjLab)
        val cAb = ColorScience.chroma(adjLab)

        // 硬性白块护城河：严格中性白快捷通道（双条件同时满足），彻底杜绝暗蓝/冷蓝阴影被短路判白
        val isWhiteByLab = (s < 0.25 && cAb < 18.0) && adjLab.l > 46.0 && v > 0.30
        val isShadowNeutralWhite = (s < 0.22 && cAb < 15.0 && adjLab.l > 34.0 && v > 0.28)
        if (isWhiteByLab || isShadowNeutralWhite) {
            return StickerColor.W
        }

        val yellowAnchorA = (referencePalette[StickerColor.Y] ?: ColorScience.stickerlessReferenceLabPalette()[StickerColor.Y]!!).a
        val forbidYellow = cAb > 35.0 && adjLab.a > 18.0 && (adjLab.a - yellowAnchorA) >= 20.0

        var best = StickerColor.O
        var bestDist = Double.MAX_VALUE
        for ((color, proto) in referencePalette) {
            if (forbidYellow && color == StickerColor.Y) continue
            val d = weightedColorCost(adjLab, proto, color)
            if (d < bestDist) {
                bestDist = d
                best = color
            }
        }
        return best
    }

    /**
     * 色度优先加权 CIE Lab 距离（抑制亮橘橙因 L* 偏高被吸进黄色，强化 a* 红-绿轴与色相角分离）：
     * dist = sqrt(0.35 * dL² + 2.2 * da² + 1.5 * db² + 1.8 * (C_avg * dHueRad)²)
     */
    internal fun weightedColorCost(
        lab: LabColor,
        proto: LabColor,
        color: StickerColor
    ): Double {
        val dL = lab.l - proto.l
        val da = lab.a - proto.a
        // 暖光台灯下鲜红 (L* <= 55, a* >= 54) 的 b* 会被整体抬高，但低明度 + 极高红轴 a* 决定了其物理本质仍是鲜红
        val isWarmShiftedDeepRed = (color == StickerColor.R && lab.l <= 55.0 && lab.l <= proto.l + 5.0 && lab.a >= 54.0 && lab.b > proto.b)
        val rawDb = lab.b - proto.b
        val db = if (isWarmShiftedDeepRed) rawDb * 0.35 else rawDb
        val c1 = ColorScience.chroma(lab)
        val c2 = ColorScience.chroma(proto)
        val cAvg = 0.5 * (c1 + c2)
        val dHueRad = if (c1 > 4.0 && c2 > 4.0) {
            val h1 = kotlin.math.atan2(if (isWarmShiftedDeepRed) proto.b + db else lab.b, lab.a)
            val h2 = kotlin.math.atan2(proto.b, proto.a)
            var dh = abs(h1 - h2)
            if (dh > kotlin.math.PI) dh = 2.0 * kotlin.math.PI - dh
            dh
        } else {
            0.0
        }
        val hueTerm = cAvg * dHueRad
        var dist = kotlin.math.sqrt(
            0.35 * dL * dL +
                2.2 * da * da +
                1.5 * db * db +
                1.8 * hueTerm * hueTerm
        )
        // 高饱和非白块额外远离白色原型，防止浅荧光黄在高光下误吸附至白
        if (color == StickerColor.W) {
            // 补偿白色原型 hueTerm=0 的距离偏置，防止阴天暗蓝/暗红掉入中低色度区被白块吸走
            if (c1 > 18.0) {
                dist += (c1 - 18.0) * 1.6
            }
            // 明显比白原型暗且带色度的色块，严禁吸附到白色
            if (lab.l < proto.l - 16.0 && c1 > 14.0) {
                dist += 25.0
            }
            // 暗光下绝对色度 C_ab 会塌缩，但 HSV 饱和度 S 不受亮度影响：
            // 明显暗于白原型且高饱和的有彩色块（如阴天深蓝），严禁被白块吸走
            val (_, s1, _) = ColorScience.labToHsv(lab)
            if (lab.l < 52.0 && s1 > 0.38 && c1 > 6.0) {
                dist += 40.0 + (s1 - 0.38) * 80.0
            }
        }
        return dist
    }

    /**
     * 实时「边扫边学」活体中心锚点混合（weight = 0.85 直接用实拍中心接管对应颜色锚点）。
     */
    fun blendLiveAnchor(base: LabColor, measured: LabColor, weight: Double = 0.85): LabColor {
        val w = weight.coerceIn(0.0, 1.0)
        return LabColor(
            l = base.l * (1.0 - w) + measured.l * w,
            a = base.a * (1.0 - w) + measured.a * w,
            b = base.b * (1.0 - w) + measured.b * w
        )
    }

    /**
     * 汇总所有已锁定面的实拍中心块，以 0.85 高权重动态接管活体 6 色锚点表。
     */
    fun buildLivePaletteFromLockedCenters(
        puzzleId: PuzzleId,
        basePalette: Map<StickerColor, LabColor>,
        scannedFaces: Set<Face>,
        rawSamples: Map<Face, List<CellSampleResult?>>,
        faces: Map<Face, List<StickerColor?>>
    ): Map<StickerColor, LabColor> {
        val out = LinkedHashMap<StickerColor, LabColor>(basePalette)
        for (face in scannedFaces) {
            val hasCenter = puzzleId == PuzzleId.CUBE_3X3 ||
                (puzzleId == PuzzleId.CUBOID_3X3X2 && (face == Face.U || face == Face.D))
            if (!hasCenter) continue
            val centerColor = faces[face]?.getOrNull(4) ?: continue
            val centerSample = rawSamples[face]?.getOrNull(4) ?: continue
            val base = out[centerColor] ?: ColorScience.stickerlessReferenceLabPalette()[centerColor]!!
            out[centerColor] = blendLiveAnchor(base, centerSample.lab, weight = 0.85)
        }
        return out
    }

    /**
     * 同面光照平面归一化：用本面已锁定中心块的实测 Lab 与其标准参考 Lab 的亮度比，
     * 把整面所有格子对齐到同一受光基准（钳制增益，防止极端噪点把整面拉飞）。
     * 仅作用于 L* 与色度幅值，不改变色相，用于消除「不同面倾斜受光不均」造成的明暗差。
     */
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

    /**
     * 单帧实时分类整面（含「当前帧活体中心同步接管」专克同面黄橙同框误判）：
     * - 先分类中心块，若稳妥判为 6 色之一则立即以该实测中心 Lab 作为本帧临时活体锚点；
     * - 再用该活体锚点表 + 防黄吞橙护栏（若 a* 比中心黄块高出 > 20 严禁判黄）分类其余格！
     */
    fun classifyFaceWithLiveCenter(
        puzzleId: PuzzleId,
        face: Face,
        standardOrderedSamples: List<CellSampleResult?>,
        baseLivePalette: Map<StickerColor, LabColor>,
        wbShiftA: Double = 0.0,
        wbShiftB: Double = 0.0
    ): List<StickerColor?> {
        val hasCenter = (puzzleId == PuzzleId.CUBE_3X3 ||
            (puzzleId == PuzzleId.CUBOID_3X3X2 && (face == Face.U || face == Face.D))) &&
            standardOrderedSamples.size == 9

        val framePalette = LinkedHashMap<StickerColor, LabColor>(baseLivePalette)
        var centerColor: StickerColor? = null
        // 同面光照平面归一化基准（仅当中心块稳妥分类且未过曝时建立）
        var faceNormMeasuredLab: LabColor? = null
        var faceNormRefLab: LabColor? = null

        if (hasCenter) {
            val centerSample = standardOrderedSamples[4]
            if (centerSample != null) {
                centerColor = classifyPreviewColor(centerSample.lab, framePalette, wbShiftA, wbShiftB)
                if (!centerSample.isOverexposed) {
                    val refCenter = baseLivePalette[centerColor]
                    if (refCenter != null) {
                        faceNormMeasuredLab = centerSample.lab
                        faceNormRefLab = refCenter
                    }
                    val adjCenterLab = LabColor(
                        centerSample.lab.l,
                        centerSample.lab.a - wbShiftA,
                        centerSample.lab.b - wbShiftB
                    )
                    val prevAnchor = framePalette[centerColor]
                    if (prevAnchor != null && centerColor != StickerColor.W) {
                        val lRatio = (adjCenterLab.l / prevAnchor.l.coerceAtLeast(1.0)).coerceIn(0.45, 1.0)
                        if (lRatio < 0.85) {
                            // 阴天/暗光欠曝态：色度整体缩水而非环境偏蓝 → 同步缩放其余非白锚点
                            val chromaScale = 0.35 + 0.65 * lRatio
                            for (c in StickerColor.entries) {
                                if (c == centerColor || c == StickerColor.W) continue
                                val p = framePalette[c] ?: continue
                                framePalette[c] = LabColor(p.l * lRatio, p.a * chromaScale, p.b * chromaScale)
                            }
                        } else {
                            // 正常亮度下保留原有暖光 envShiftB 补偿逻辑，但禁止负向偏移把蓝色锚点越推越负
                            // 计算当前活体中心相对基准锚点的环境色温 b* 漂移（如暖黄台灯导致整面偏黄），
                            // 温和联动补偿其余非白锚点，防止暖光下真红因 b* 抬高漂向橙色
                            val envShiftB = (adjCenterLab.b - prevAnchor.b).coerceIn(-18.0, 22.0)
                            if (abs(envShiftB) >= 6.0) {
                                for (c in StickerColor.entries) {
                                    if (c == centerColor || c == StickerColor.W) continue
                                    if (c == StickerColor.B && envShiftB < 0.0) continue
                                    val p = framePalette[c] ?: continue
                                    framePalette[c] = LabColor(p.l, p.a, p.b + envShiftB * 0.65)
                                }
                            }
                        }
                    } else if (prevAnchor != null && centerColor == StickerColor.W) {
                        // 阴天/暗光下按白中心块亮度同步缩放其余 5 色锚点（强光下 lRatio 收敛到 1.0 不触发）
                        val lRatio = (adjCenterLab.l / prevAnchor.l.coerceAtLeast(1.0)).coerceIn(0.50, 1.0)
                        if (lRatio < 0.88) {
                            val chromaScale = 0.35 + 0.65 * lRatio
                            for (c in StickerColor.entries) {
                                if (c == StickerColor.W) continue
                                val p = framePalette[c] ?: continue
                                framePalette[c] = LabColor(p.l * lRatio, p.a * chromaScale, p.b * chromaScale)
                            }
                        }
                    }
                    // 直接用本帧实测中心 Lab 接管该色临时活体锚点（同面相对色差最精准）
                    framePalette[centerColor] = adjCenterLab
                    if (centerColor == StickerColor.R) {
                        val baseO = framePalette[StickerColor.O]
                        if (baseO != null) {
                            framePalette[StickerColor.O] = LabColor(
                                l = maxOf(baseO.l, adjCenterLab.l + 13.0),
                                a = maxOf(baseO.a, adjCenterLab.a - 8.0),
                                b = maxOf(baseO.b, adjCenterLab.b + 14.0)
                            )
                        }
                    }
                }
            }
        }

        return standardOrderedSamples.mapIndexed { idx, sample ->
            if (sample == null) {
                null
            } else if (hasCenter && idx == 4 && centerColor != null) {
                centerColor
            } else {
                // 同面光照平面归一化：其余 8 格统一对齐到本面中心块的受光基准，消除面内/面间明暗差
                val measuredCenter = faceNormMeasuredLab
                val refCenter = faceNormRefLab
                val cellLab = if (measuredCenter != null && refCenter != null) {
                    normalizeLabByFaceCenter(sample.lab, measuredCenter, refCenter)
                } else {
                    sample.lab
                }
                classifyPreviewColor(cellLab, framePalette, wbShiftA, wbShiftB)
            }
        }
    }

    /**
     * 中心颜色重复实时防呆检测（用于 3×3 全部 6 面及 3×3×2 的 U/D 中心面）：
     * 若当前实时检测到的中心色与此前已锁定某面中心色分类相同且 ΔE2000 < 14.0，则返回该已扫面以拦截重扫。
     */
    fun findDuplicateScannedCenter(
        puzzleId: PuzzleId,
        activeFace: Face,
        currentCenterLab: LabColor?,
        currentCenterColor: StickerColor?,
        scannedFaces: Set<Face>,
        rawSamples: Map<Face, List<CellSampleResult?>>,
        faces: Map<Face, List<StickerColor?>>,
        deltaEThreshold: Double = 14.0
    ): Face? {
        if (currentCenterLab == null || currentCenterColor == null) return null
        fun hasFixedCenter(f: Face): Boolean =
            puzzleId == PuzzleId.CUBE_3X3 ||
                (puzzleId == PuzzleId.CUBOID_3X3X2 && (f == Face.U || f == Face.D))

        if (!hasFixedCenter(activeFace)) return null

        for (prevFace in scannedFaces) {
            if (prevFace == activeFace || !hasFixedCenter(prevFace)) continue
            val prevColor = faces[prevFace]?.getOrNull(4) ?: continue
            if (prevColor != currentCenterColor) continue
            val prevLab = rawSamples[prevFace]?.getOrNull(4)?.lab
            if (prevLab != null) {
                val de = ColorScience.deltaE2000(currentCenterLab, prevLab)
                if (de < deltaEThreshold) return prevFace
            } else {
                return prevFace
            }
        }
        return null
    }

    /**
     * 计算指定魔方 6 种颜色的物理守恒格数。
     */
    fun expectedColorCounts(puzzleId: PuzzleId): Map<StickerColor, Int> {
        val counts = LinkedHashMap<StickerColor, Int>(6)
        for (c in StickerColor.entries) counts[c] = 0
        for (face in Face.STANDARD_ORDER) {
            val (rows, cols) = puzzleId.faceDims(face)
            val n = if (puzzleId.isVoid) 8 else rows * cols
            counts[face.defaultColor] = (counts[face.defaultColor] ?: 0) + n
        }
        return counts
    }

    /**
     * 判断某格是否是 Void 物理挖空禁用格。
     */
    fun isVoidCenter(puzzleId: PuzzleId, row: Int, col: Int): Boolean =
        puzzleId.isVoid && row == 1 && col == 1

    /**
     * 完整 L1→L4 终审入口（用于 6 面相机扫齐后，或混合了手动修改的草稿）。
     */
    fun auditScannedCube(
        puzzleId: PuzzleId,
        rawSamples: Map<Face, List<CellSampleResult?>>,
        referencePalette: Map<StickerColor, LabColor> = ColorScience.defaultReferenceLabPalette(),
        manualOverrides: Map<CellKey, StickerColor> = emptyMap()
    ): LabAuditResult {
        // 收集所有有效格
        val allCells = ArrayList<CellKey>(54)
        val sampleMap = LinkedHashMap<CellKey, CellSampleResult>(54)
        for (face in Face.STANDARD_ORDER) {
            val (rows, cols) = puzzleId.faceDims(face)
            val list = rawSamples[face]
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    if (isVoidCenter(puzzleId, r, c)) continue
                    val key = CellKey(face, r, c)
                    allCells.add(key)
                    val s = list?.getOrNull(r * cols + c)
                    if (s != null) sampleMap[key] = s
                }
            }
        }

        // 若缺少原始样本（例如某面未扫完），尝试与 manualOverrides 拼成状态直接走 L4 诊断
        if (sampleMap.size < allCells.size) {
            val fallbackState = buildFallbackState(puzzleId, sampleMap, referencePalette, manualOverrides)
            return auditManualState(fallbackState, sampleMap, referencePalette)
        }

        // 1. 建立 6 色动态基准原型
        val (prototypes, lockedCenters) = buildDynamicPrototypes(puzzleId, sampleMap, referencePalette)

        // 合并锁定格：3×3 自动识别的 6 中心 + 用户手动修改锁定的格
        val effectiveLocked = LinkedHashMap<CellKey, StickerColor>()
        for ((k, v) in lockedCenters) effectiveLocked[k] = v
        for ((k, v) in manualOverrides) effectiveLocked[k] = v

        // 2. L2 全局颜色数量守恒最优分配（加权红-橙色相角 Lab 距离 + 匈牙利算法）
        val expectedCounts = expectedColorCounts(puzzleId)
        // 同面光照平面归一化基准：face → (该面中心色, 该面实测中心 Lab)；无中心魔方为空，保持原始 Lab
        val faceCenterAnchors = LinkedHashMap<Face, Pair<StickerColor, LabColor>>(6)
        for ((centerKey, centerCol) in lockedCenters) {
            if (centerKey.row != 1 || centerKey.col != 1) continue
            val measuredCenterLab = sampleMap[centerKey]?.lab ?: continue
            faceCenterAnchors[centerKey.face] = centerCol to measuredCenterLab
        }
        val costMatrixByCell = LinkedHashMap<CellKey, DoubleArray>(allCells.size)
        for (cell in allCells) {
            val rawLab = sampleMap[cell]!!.lab
            val anchor = faceCenterAnchors[cell.face]
            val refCenter = if (anchor != null) referencePalette[anchor.first] else null
            val normLab = if (anchor != null && refCenter != null) {
                normalizeLabByFaceCenter(rawLab, anchor.second, refCenter)
            } else {
                rawLab
            }
            val costs = DoubleArray(6) { ci ->
                val color = StickerColor.entries[ci]
                val baseProto = prototypes[color] ?: referencePalette[color]!!
                // 该色正是本面中心色时，原型同步换成归一化后的中心 Lab，保证与格子处于同一参照系
                val proto = if (anchor != null && refCenter != null && color == anchor.first) {
                    normalizeLabByFaceCenter(baseProto, anchor.second, refCenter)
                } else {
                    baseProto
                }
                weightedColorCost(normLab, proto, color)
            }
            costMatrixByCell[cell] = costs
        }

        val assigned = solveQuantityConservedAssignment(
            cells = allCells,
            costByCell = costMatrixByCell,
            expectedCounts = expectedCounts,
            lockedCells = effectiveLocked
        )

        // 计算每格最优/次优置信度差
        val confidences = computeConfidences(allCells, assigned, costMatrixByCell, sampleMap)

        // 3. L3 物理块唯一性与对立色互斥纠偏 + L4 终审
        var currentState = buildStateFromMap(puzzleId, assigned)
        var validation = StateValidator.validate(currentState)
        val autoCorrected = ArrayList<CellKey>()

        if (!validation.isValid) {
            val repaired = attemptL3Repair(
                puzzleId = puzzleId,
                initialAssigned = assigned,
                costByCell = costMatrixByCell,
                confidences = confidences,
                lockedKeys = effectiveLocked.keys
            )
            if (repaired != null) {
                for ((k, newCol) in repaired.first) {
                    if (assigned[k] != newCol) autoCorrected.add(k)
                }
                currentState = buildStateFromMap(puzzleId, repaired.first)
                validation = repaired.second
            }
        }

        val diagnosis = if (validation.isValid) {
            null
        } else {
            buildHumanDiagnosis(
                state = currentState,
                validation = validation,
                confidences = confidences,
                costByCell = costMatrixByCell
            )
        }

        return LabAuditResult(
            passed = validation.isValid,
            resolvedState = currentState,
            validation = validation,
            diagnosis = diagnosis,
            autoCorrectedCells = autoCorrected,
            cellConfidences = confidences,
            dynamicPrototypes = prototypes
        )
    }

    /**
     * 手动录入态或快修后的直接 L4 终审与人话诊断（保留低置信度 Lab 辅助定位）。
     */
    fun auditManualState(
        state: StandardCubeState,
        rawSamples: Map<CellKey, CellSampleResult> = emptyMap(),
        referencePalette: Map<StickerColor, LabColor> = ColorScience.defaultReferenceLabPalette()
    ): LabAuditResult {
        val validation = StateValidator.validate(state)
        val costByCell = LinkedHashMap<CellKey, DoubleArray>()
        val confidences = LinkedHashMap<CellKey, CellConfidence>()

        if (rawSamples.isNotEmpty()) {
            val prototypes = if (state.puzzleId == PuzzleId.CUBE_3X3) {
                val centerProto = LinkedHashMap<StickerColor, LabColor>()
                for (face in Face.STANDARD_ORDER) {
                    val cColor = state.faces[face]?.getOrNull(4)
                    val cLab = rawSamples[CellKey(face, 1, 1)]?.lab
                    if (cColor != null && cLab != null) centerProto[cColor] = cLab
                }
                if (centerProto.size == 6) centerProto else referencePalette
            } else {
                referencePalette
            }

            val assigned = LinkedHashMap<CellKey, StickerColor>()
            for (face in Face.STANDARD_ORDER) {
                val (rows, cols) = state.puzzleId.faceDims(face)
                val list = state.faces[face] ?: continue
                for (r in 0 until rows) {
                    for (c in 0 until cols) {
                        if (isVoidCenter(state.puzzleId, r, c)) continue
                        val key = CellKey(face, r, c)
                        val col = list.getOrNull(r * cols + c) ?: continue
                        assigned[key] = col
                        val sample = rawSamples[key] ?: continue
                        costByCell[key] = DoubleArray(6) { ci ->
                            val sc = StickerColor.entries[ci]
                            ColorScience.deltaE2000(sample.lab, prototypes[sc] ?: referencePalette[sc]!!)
                        }
                    }
                }
            }
            val validKeys = costByCell.keys.toList()
            confidences.putAll(computeConfidences(validKeys, assigned, costByCell, rawSamples))
        }

        val diagnosis = if (validation.isValid) {
            null
        } else {
            buildHumanDiagnosis(
                state = state,
                validation = validation,
                confidences = confidences,
                costByCell = costByCell
            )
        }

        return LabAuditResult(
            passed = validation.isValid,
            resolvedState = state,
            validation = validation,
            diagnosis = diagnosis,
            cellConfidences = confidences,
            dynamicPrototypes = referencePalette
        )
    }

    /**
     * 建立 6 色动态 CIE Lab 基准：
     * - 3×3：直接取 6 面实拍中心块 Lab，在 24 种物理手性朝向中选择 ΔE2000 总代价最小者绑定色名
     * - 无中心魔方（Void / 2×2 / 3 款长方体）：执行引导式 K-Means 6 簇聚类并用 6×6 匈牙利匹配色名
     */
    internal fun buildDynamicPrototypes(
        puzzleId: PuzzleId,
        sampleMap: Map<CellKey, CellSampleResult>,
        referencePalette: Map<StickerColor, LabColor>
    ): Pair<Map<StickerColor, LabColor>, Map<CellKey, StickerColor>> {
        if (puzzleId == PuzzleId.CUBE_3X3) {
            val centerLabs = Face.STANDARD_ORDER.associateWith { face ->
                sampleMap[CellKey(face, 1, 1)]!!.lab
            }
            // 在全部 24 种右手标准配色朝向中寻优，既抗极端暖光色偏又确保对立色手性 100% 合法
            var bestOrientMap: Map<Face, StickerColor>? = null
            var bestScore = Double.MAX_VALUE
            for (rot in IntOrtho.ALL_24_ROTATIONS) {
                var score = 0.0
                val candMap = HashMap<Face, StickerColor>(6)
                for (face in Face.STANDARD_ORDER) {
                    val mappedVec = IntOrtho.mulVec(rot, face.ax, face.ay, face.az)
                    val mappedFace = vectorToFace(mappedVec[0], mappedVec[1], mappedVec[2])
                    val mappedColor = mappedFace.defaultColor
                    candMap[face] = mappedColor
                    score += ColorScience.deltaE2000(centerLabs[face]!!, referencePalette[mappedColor]!!)
                }
                if (score < bestScore) {
                    bestScore = score
                    bestOrientMap = candMap
                }
            }
            val finalOrient = bestOrientMap ?: Face.STANDARD_ORDER.associateWith { it.defaultColor }
            val prototypes = LinkedHashMap<StickerColor, LabColor>(6)
            val lockedCenters = LinkedHashMap<CellKey, StickerColor>(6)
            for (face in Face.STANDARD_ORDER) {
                val color = finalOrient[face]!!
                prototypes[color] = centerLabs[face]!!
                lockedCenters[CellKey(face, 1, 1)] = color
            }
            return prototypes to lockedCenters
        }

        // 无固定 6 中心魔方：引导式 K-Means 6 簇聚类
        val allLabs = sampleMap.values.map { it.lab }
        val prototypes = clusterSixPrototypesKMeans(allLabs, referencePalette)
        return prototypes to emptyMap()
    }

    /**
     * 引导式 K-Means 6 簇聚类（先做色温均值平移对齐先验，再迭代 18 轮收敛，最后 6×6 匈牙利命名）。
     */
    internal fun clusterSixPrototypesKMeans(
        samples: List<LabColor>,
        referencePalette: Map<StickerColor, LabColor>
    ): Map<StickerColor, LabColor> {
        if (samples.size < 6) return referencePalette

        // 计算全局色温漂移补偿（将参考色板质心平移至实测样本质心，显著提升暖光下初始选种精度）
        val sampleMeanL = samples.map { it.l }.average()
        val sampleMeanA = samples.map { it.a }.average()
        val sampleMeanB = samples.map { it.b }.average()
        val refVals = StickerColor.entries.map { referencePalette[it]!! }
        val refMeanL = refVals.map { it.l }.average()
        val refMeanA = refVals.map { it.a }.average()
        val refMeanB = refVals.map { it.b }.average()

        val shiftL = (sampleMeanL - refMeanL).coerceIn(-18.0, 18.0)
        val shiftA = (sampleMeanA - refMeanA).coerceIn(-18.0, 18.0)
        val shiftB = (sampleMeanB - refMeanB).coerceIn(-25.0, 25.0)

        // 为 6 个参考色挑选互不重复的最近实测样本作为初始质心
        val usedSeed = BooleanArray(samples.size)
        val centroids = Array(6) { ci ->
            val ref = refVals[ci]
            val shiftedRef = LabColor(ref.l + shiftL, ref.a + shiftA, ref.b + shiftB)
            var bestIdx = -1
            var bestDist = Double.MAX_VALUE
            for (si in samples.indices) {
                if (usedSeed[si]) continue
                val d = ColorScience.deltaE2000(samples[si], shiftedRef)
                if (d < bestDist) {
                    bestDist = d
                    bestIdx = si
                }
            }
            if (bestIdx >= 0) {
                usedSeed[bestIdx] = true
                samples[bestIdx]
            } else {
                shiftedRef
            }
        }

        val assignments = IntArray(samples.size)
        repeat(18) {
            var changed = false
            val clusterCounts = IntArray(6)
            for (si in samples.indices) {
                var bestC = 0
                var bestD = Double.MAX_VALUE
                for (ci in 0 until 6) {
                    val d = ColorScience.deltaE2000(samples[si], centroids[ci])
                    if (d < bestD) {
                        bestD = d
                        bestC = ci
                    }
                }
                if (assignments[si] != bestC) {
                    assignments[si] = bestC
                    changed = true
                }
                clusterCounts[bestC]++
            }

            // 更新质心；若出现空簇则从误差最大的样本处分裂
            for (ci in 0 until 6) {
                if (clusterCounts[ci] == 0) {
                    var worstIdx = 0
                    var worstDist = -1.0
                    for (si in samples.indices) {
                        val d = ColorScience.deltaE2000(samples[si], centroids[assignments[si]])
                        if (d > worstDist) {
                            worstDist = d
                            worstIdx = si
                        }
                    }
                    centroids[ci] = samples[worstIdx]
                    assignments[worstIdx] = ci
                } else {
                    var sumL = 0.0; var sumA = 0.0; var sumB = 0.0
                    for (si in samples.indices) {
                        if (assignments[si] == ci) {
                            sumL += samples[si].l
                            sumA += samples[si].a
                            sumB += samples[si].b
                        }
                    }
                    val n = clusterCounts[ci].toDouble()
                    centroids[ci] = LabColor(sumL / n, sumA / n, sumB / n)
                }
            }
            if (!changed) return@repeat
        }

        // 用 6×6 匈牙利算法将 6 个聚类质心一对一映射到 StickerColor（加入平移后参考色减少暖光漂移误判）
        val cost6 = Array(6) { ci ->
            DoubleArray(6) { colorIdx ->
                val ref = refVals[colorIdx]
                val shiftedRef = LabColor(ref.l + shiftL * 0.7, ref.a + shiftA * 0.7, ref.b + shiftB * 0.7)
                ColorScience.deltaE2000(centroids[ci], shiftedRef)
            }
        }
        val match = hungarianMinCost(cost6)
        val result = LinkedHashMap<StickerColor, LabColor>(6)
        for (ci in 0 until 6) {
            val color = StickerColor.entries[match[ci]]
            result[color] = centroids[ci]
        }
        return result
    }

    /**
     * L2 数量守恒最优分配：将 N 个格通过 Kuhn-Munkres 精确分配到总和为 N 的 6 色槽位。
     */
    internal fun solveQuantityConservedAssignment(
        cells: List<CellKey>,
        costByCell: Map<CellKey, DoubleArray>,
        expectedCounts: Map<StickerColor, Int>,
        lockedCells: Map<CellKey, StickerColor>
    ): MutableMap<CellKey, StickerColor> {
        val result = LinkedHashMap<CellKey, StickerColor>(cells.size)
        val remainingCounts = HashMap(expectedCounts)

        // 先应用锁定格（仅当该色仍有配额时扣减）
        val freeCells = ArrayList<CellKey>(cells.size)
        for (cell in cells) {
            val locked = lockedCells[cell]
            val rem = if (locked != null) (remainingCounts[locked] ?: 0) else 0
            if (locked != null && rem > 0) {
                result[cell] = locked
                remainingCounts[locked] = rem - 1
            } else {
                freeCells.add(cell)
            }
        }

        if (freeCells.isEmpty()) return result

        // 展开列槽位（每色重复 remainingCounts[color] 次）
        val slotColors = ArrayList<StickerColor>(freeCells.size)
        for (c in StickerColor.entries) {
            val cnt = remainingCounts[c] ?: 0
            repeat(cnt) { slotColors.add(c) }
        }

        val n = freeCells.size
        require(slotColors.size == n) { "Slot count (${slotColors.size}) != free cell count ($n)" }

        val matrix = Array(n) { r ->
            val costs = costByCell[freeCells[r]]!!
            DoubleArray(n) { col ->
                costs[slotColors[col].ordinal]
            }
        }

        val assignment = hungarianMinCost(matrix)
        for (r in 0 until n) {
            result[freeCells[r]] = slotColors[assignment[r]]
        }
        return result
    }

    /**
     * 经典 O(N^3) Kuhn-Munkres 匈牙利最小权完美匹配算法（支持任意实数矩阵，数值稳定）。
     * 返回 rowToCol[r] = c。
     */
    internal fun hungarianMinCost(cost: Array<DoubleArray>): IntArray {
        val n = cost.size
        if (n == 0) return IntArray(0)
        val u = DoubleArray(n + 1)
        val v = DoubleArray(n + 1)
        val p = IntArray(n + 1)
        val way = IntArray(n + 1)

        for (i in 1..n) {
            p[0] = i
            var j0 = 0
            val minv = DoubleArray(n + 1) { Double.POSITIVE_INFINITY }
            val used = BooleanArray(n + 1)
            do {
                used[j0] = true
                val i0 = p[j0]
                var delta = Double.POSITIVE_INFINITY
                var j1 = 0
                for (j in 1..n) {
                    if (!used[j]) {
                        val cur = cost[i0 - 1][j - 1] - u[i0] - v[j]
                        if (cur < minv[j]) {
                            minv[j] = cur
                            way[j] = j0
                        }
                        if (minv[j] < delta) {
                            delta = minv[j]
                            j1 = j
                        }
                    }
                }
                for (j in 0..n) {
                    if (used[j]) {
                        u[p[j]] += delta
                        v[j] -= delta
                    } else {
                        minv[j] -= delta
                    }
                }
                j0 = j1
            } while (p[j0] != 0)

            do {
                val j1 = way[j0]
                p[j0] = p[j1]
                j0 = j1
            } while (j0 != 0)
        }

        val rowToCol = IntArray(n)
        for (j in 1..n) {
            if (p[j] in 1..n) {
                rowToCol[p[j] - 1] = j - 1
            }
        }
        return rowToCol
    }

    /**
     * 计算每格的最优/次优色置信度差（结合过曝惩罚）。
     */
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
            val others = StickerColor.entries
                .filter { it != cur }
                .sortedBy { costs[it.ordinal] }
            val bestAlt = others[0]
            val secondAlt = others[1]
            val rawMargin = costs[bestAlt.ordinal] - curCost
            val overExp = sampleMap[cell]?.overexposedRatio ?: 0f
            // 过曝比例越高，置信度显著降低
            val adjustedMargin = rawMargin - overExp * 18.0
            out[cell] = CellConfidence(
                cell = cell,
                assignedColor = cur,
                bestAlternative = bestAlt,
                secondAlternative = secondAlt,
                margin = adjustedMargin,
                overexposedRatio = overExp
            )
        }
        return out
    }

    /**
     * 阶段 2 群论合法性自动自愈回溯引擎（Auto-Heal，耗时 < 30ms）：
     * - 挑出非法/重复块所在格 + 全局 margin 最小的 Top-8 模糊非中心格（重点覆盖红↔橙、白↔黄、绿↔蓝）；
     * - 在保持每色物理数量守恒前提下，穷举 1-swap（单对互换）与 2-swap（双对互换，上限 400 次，优先同色系对）及 3-cycle；
     * - 在所有通过 StateValidator 校验的候选状态中，返回全局 Lab 总代价最小的真状态！
     */
    private fun attemptL3Repair(
        puzzleId: PuzzleId,
        initialAssigned: Map<CellKey, StickerColor>,
        costByCell: Map<CellKey, DoubleArray>,
        confidences: Map<CellKey, CellConfidence>,
        lockedKeys: Set<CellKey>
    ): Pair<Map<CellKey, StickerColor>, ValidationResult>? {
        val initState = buildStateFromMap(puzzleId, initialAssigned)
        val badBlockCells = findInvalidPieceCells(initState)

        fun isSameFamilyPair(a: StickerColor, b: StickerColor): Boolean =
            (a == StickerColor.R && b == StickerColor.O) || (a == StickerColor.O && b == StickerColor.R) ||
                (a == StickerColor.W && b == StickerColor.Y) || (a == StickerColor.Y && b == StickerColor.W) ||
                (a == StickerColor.G && b == StickerColor.B) || (a == StickerColor.B && b == StickerColor.G)

        // 候选池：合并「margin 最小 Top-8 模糊非锁定格」+「报错非法/重复块中的低置信度格」
        val top8Ambiguous = confidences.values
            .asSequence()
            .filter { it.cell !in lockedKeys }
            .sortedBy { c ->
                val familyBonus = if (isSameFamilyPair(c.assignedColor, c.bestAlternative)) -4.0 else 0.0
                c.margin + familyBonus
            }
            .map { it.cell }
            .take(8)
            .toList()

        val badPool = confidences.values
            .asSequence()
            .filter { it.cell !in lockedKeys && it.cell in badBlockCells }
            .sortedBy { it.margin }
            .map { it.cell }
            .take(8)
            .toList()

        val candidateSet = LinkedHashSet<CellKey>(14)
        candidateSet.addAll(badPool)
        candidateSet.addAll(top8Ambiguous)
        val orderedCandidates = candidateSet.take(12)

        if (orderedCandidates.size < 2) return null

        // 生成所有单对守恒互换候选（含同色系优先标记）
        data class SwapCand(
            val a: CellKey,
            val b: CellKey,
            val deltaCost: Double,
            val sameFamily: Boolean
        )

        val swaps = ArrayList<SwapCand>()
        for (i in orderedCandidates.indices) {
            val a = orderedCandidates[i]
            val ca = initialAssigned[a] ?: continue
            val costsA = costByCell[a] ?: continue
            for (j in i + 1 until orderedCandidates.size) {
                val b = orderedCandidates[j]
                val cb = initialAssigned[b] ?: continue
                if (ca == cb) continue
                val costsB = costByCell[b] ?: continue
                val delta = (costsA[cb.ordinal] + costsB[ca.ordinal]) - (costsA[ca.ordinal] + costsB[cb.ordinal])
                if (delta <= 65.0) {
                    swaps.add(SwapCand(a, b, delta, isSameFamilyPair(ca, cb)))
                }
            }
        }
        swaps.sortBy { it.deltaCost }

        var bestResult: Pair<Map<CellKey, StickerColor>, ValidationResult>? = null
        var bestDelta = Double.POSITIVE_INFINITY

        // 2A：单对互换（1-swap，最多 C(12,2)=66 次；已按 deltaCost 升序，首个通过即为最小 1-swap）
        for (sw in swaps) {
            if (sw.deltaCost >= bestDelta) break
            val trial = HashMap(initialAssigned)
            val ca = trial[sw.a]!!
            val cb = trial[sw.b]!!
            trial[sw.a] = cb
            trial[sw.b] = ca
            val st = buildStateFromMap(puzzleId, trial)
            val vr = StateValidator.validate(st)
            if (vr.isValid) {
                bestResult = trial to vr
                bestDelta = sw.deltaCost
                break
            }
        }

        // 2B：双对独立互换（2-swap，优先同色系红↔橙/白↔黄/绿↔蓝，上限 400 次，寻找全局更低代价真状态）
        val prioritizedSwaps = swaps
            .sortedWith(compareByDescending<SwapCand> { it.sameFamily }.thenBy { it.deltaCost })
            .take(28)

        data class DoubleSwapCand(val s1: SwapCand, val s2: SwapCand, val totalDelta: Double, val familyScore: Int)
        val doubleSwaps = ArrayList<DoubleSwapCand>(400)
        for (i in prioritizedSwaps.indices) {
            val s1 = prioritizedSwaps[i]
            for (j in i + 1 until prioritizedSwaps.size) {
                val s2 = prioritizedSwaps[j]
                if (s1.a == s2.a || s1.a == s2.b || s1.b == s2.a || s1.b == s2.b) continue
                val totalDelta = s1.deltaCost + s2.deltaCost
                if (totalDelta > 95.0) continue
                val famScore = (if (s1.sameFamily) 1 else 0) + (if (s2.sameFamily) 1 else 0)
                doubleSwaps.add(DoubleSwapCand(s1, s2, totalDelta, famScore))
            }
        }
        doubleSwaps.sortWith(compareBy<DoubleSwapCand> { it.totalDelta }.thenByDescending { it.familyScore })

        var tested2Swap = 0
        for (ds in doubleSwaps) {
            if (tested2Swap >= 400) break
            if (ds.totalDelta >= bestDelta) break
            tested2Swap++
            val trial = HashMap(initialAssigned)
            val t1 = trial[ds.s1.a]!!; trial[ds.s1.a] = trial[ds.s1.b]!!; trial[ds.s1.b] = t1
            val t2 = trial[ds.s2.a]!!; trial[ds.s2.a] = trial[ds.s2.b]!!; trial[ds.s2.b] = t2
            val st = buildStateFromMap(puzzleId, trial)
            val vr = StateValidator.validate(st)
            if (vr.isValid) {
                bestResult = trial to vr
                bestDelta = ds.totalDelta
                break
            }
        }

        if (bestResult != null) return bestResult

        // 2C：三格守恒轮换兜底（3-cycle）
        val top8 = orderedCandidates.take(8)
        data class Cycle3Cand(val a: CellKey, val b: CellKey, val c: CellKey, val forward: Boolean, val deltaCost: Double)
        val cycles = ArrayList<Cycle3Cand>()
        for (i in top8.indices) {
            val a = top8[i]; val ca = initialAssigned[a] ?: continue; val cA = costByCell[a] ?: continue
            for (j in i + 1 until top8.size) {
                val b = top8[j]; val cb = initialAssigned[b] ?: continue; val cB = costByCell[b] ?: continue
                for (k in j + 1 until top8.size) {
                    val c = top8[k]; val cc = initialAssigned[c] ?: continue; val cC = costByCell[c] ?: continue
                    if (ca == cb && cb == cc) continue
                    val base = cA[ca.ordinal] + cB[cb.ordinal] + cC[cc.ordinal]
                    val d1 = (cA[cc.ordinal] + cB[ca.ordinal] + cC[cb.ordinal]) - base
                    if (d1 <= 75.0) cycles.add(Cycle3Cand(a, b, c, true, d1))
                    val d2 = (cA[cb.ordinal] + cB[cc.ordinal] + cC[ca.ordinal]) - base
                    if (d2 <= 75.0) cycles.add(Cycle3Cand(a, b, c, false, d2))
                }
            }
        }
        cycles.sortBy { it.deltaCost }
        for (cy in cycles.take(80)) {
            val trial = HashMap(initialAssigned)
            val ca = trial[cy.a]!!; val cb = trial[cy.b]!!; val cc = trial[cy.c]!!
            if (cy.forward) {
                trial[cy.a] = cc; trial[cy.b] = ca; trial[cy.c] = cb
            } else {
                trial[cy.a] = cb; trial[cy.b] = cc; trial[cy.c] = ca
            }
            val st = buildStateFromMap(puzzleId, trial)
            val vr = StateValidator.validate(st)
            if (vr.isValid) return trial to vr
        }

        return null
    }

    /**
     * 基于 PuzzleModel 真实 3D 模板块拓扑，精准找出所有落在非法块或重复块上的格。
     * 自动适配 6 款魔方（含 3×2×1 薄片合法对立色共存、Void 挖空等）。
     */
    internal fun findInvalidPieceCells(state: StandardCubeState): Set<CellKey> {
        val puzzleId = state.puzzleId
        val template = PuzzleModel(puzzleId)
        val nx = puzzleId.nx; val ny = puzzleId.ny; val nz = puzzleId.nz
        val maxGx = nx - 1; val maxGy = ny - 1; val maxGz = nz - 1

        // 合法模板块的多重色集清单（用排序后的颜色列表作为签名）
        val validPieceMultisets = HashMap<List<StickerColor>, Int>()
        for (pc in template.pieces) {
            val sig = pc.localColors.filterNotNull().sortedBy { it.ordinal }
            validPieceMultisets[sig] = (validPieceMultisets[sig] ?: 0) + 1
        }

        // 将当前状态映射到每个网格块的格列表
        val pieceCellsByCoord = LinkedHashMap<Long, MutableList<Pair<CellKey, StickerColor>>>()
        for (face in Face.STANDARD_ORDER) {
            val (rows, cols) = puzzleId.faceDims(face)
            val list = state.faces[face] ?: continue
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    if (isVoidCenter(puzzleId, r, c)) continue
                    val col = list.getOrNull(r * cols + c) ?: continue
                    val (gx, gy, gz) = faceCellToGrid(face, r, c, maxGx, maxGy, maxGz)
                    val key = ((gx + 16).toLong() shl 16) or ((gy + 16).toLong() shl 8) or (gz + 16).toLong()
                    pieceCellsByCoord.getOrPut(key) { ArrayList(3) }.add(CellKey(face, r, c) to col)
                }
            }
        }

        val badCells = LinkedHashSet<CellKey>()
        val seenCount = HashMap<List<StickerColor>, MutableList<List<CellKey>>>()

        for ((_, entries) in pieceCellsByCoord) {
            val sig = entries.map { it.second }.sortedBy { it.ordinal }
            val cellKeys = entries.map { it.first }
            val allowed = validPieceMultisets[sig] ?: 0
            if (allowed == 0) {
                // 非法颜色组合（例如同块同色或物理互斥对立色）
                badCells.addAll(cellKeys)
            } else {
                seenCount.getOrPut(sig) { ArrayList() }.add(cellKeys)
            }
        }

        // 超过模板合法出现次数的重复块
        for ((sig, occurrences) in seenCount) {
            val allowed = validPieceMultisets[sig] ?: 0
            if (occurrences.size > allowed) {
                for (cells in occurrences) badCells.addAll(cells)
            }
        }

        return badCells
    }

    /**
     * 生成面向玩家的人话诊断与 Top 2~4 低置信度/异常格双色快修方案。
     */
    private fun buildHumanDiagnosis(
        state: StandardCubeState,
        validation: ValidationResult,
        confidences: Map<CellKey, CellConfidence>,
        costByCell: Map<CellKey, DoubleArray>
    ): HumanDiagnosis {
        val puzzleId = state.puzzleId
        val expectedCounts = expectedColorCounts(puzzleId)
        val actualCounts = IntArray(6)
        val missingCells = ArrayList<CellKey>()

        for (face in Face.STANDARD_ORDER) {
            val (rows, cols) = puzzleId.faceDims(face)
            val list = state.faces[face]
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    if (isVoidCenter(puzzleId, r, c)) continue
                    val col = list?.getOrNull(r * cols + c)
                    if (col == null) {
                        missingCells.add(CellKey(face, r, c))
                    } else {
                        actualCounts[col.ordinal]++
                    }
                }
            }
        }

        // 缺少与多出的颜色列表（用于手动模式下智能推荐候选色）
        val deficitColors = StickerColor.entries
            .filter { actualCounts[it.ordinal] < (expectedCounts[it] ?: 0) }
            .sortedBy { actualCounts[it.ordinal] - (expectedCounts[it] ?: 0) }
        val surplusColors = StickerColor.entries
            .filter { actualCounts[it.ordinal] > (expectedCounts[it] ?: 0) }
            .toSet()

        val badBlockCells = findInvalidPieceCells(state)

        val (title, summary) = when (validation.errorType) {
            ValidationErrorType.INCOMPLETE_STATE -> {
                "还有 ${missingCells.size} 格未填色" to
                    "${validation.message}。请补齐空白格后再次校验。"
            }
            ValidationErrorType.COLOR_COUNT_MISMATCH -> {
                val extraDesc = StickerColor.entries.mapNotNull { c ->
                    val diff = actualCounts[c.ordinal] - (expectedCounts[c] ?: 0)
                    when {
                        diff > 0 -> "${c.zhName}色多了 $diff 格"
                        diff < 0 -> "${c.zhName}色少了 ${-diff} 格"
                        else -> null
                    }
                }.joinToString("，")
                "颜色数量不守恒（缺色 / 多色）" to
                    "$extraDesc。常见于暖光下红/橙或白/黄混色，点击下方高亮格一键改色。"
            }
            ValidationErrorType.INVALID_OR_DUPLICATE_PIECE -> {
                "存在非法或重复的物理块" to
                    "${validation.message}。同一物理块上不能出现重复色或不可能共存的配色，请核对脉冲高亮格。"
            }
            ValidationErrorType.CORNER_ORIENTATION_ERROR -> {
                "单角朝向异常（疑似掰角或录反）" to
                    "全部角块都齐全，但角块扭转总和不对：请检查魔方是否有单个角块被物理掰转，或核对高亮角块的颜色朝向。"
            }
            ValidationErrorType.EDGE_ORIENTATION_ERROR -> {
                "单棱装反异常（疑似翻棱或录反）" to
                    "全部棱块都齐全，但有奇数条棱处于翻转状态：请检查是否有单条棱被拆装装反，或核对高亮棱块的两面颜色。"
            }
            ValidationErrorType.PARITY_CONFLICT -> {
                "两块位置互换（奇偶冲突）" to
                    "角块与棱块置换奇偶不一致，物理上无法直接拧回。通常是某两个相近色格子录反了，请核对高亮格。"
            }
            ValidationErrorType.NONE -> "校验通过" to "色态合法"
        }

        // 挑选 Top 2~4 最可疑的快修格
        val rankedCells = LinkedHashSet<CellKey>()

        if (validation.errorType == ValidationErrorType.INCOMPLETE_STATE) {
            rankedCells.addAll(missingCells.take(4))
        } else {
            // 1) 优先取落在非法块中且置信度最低的格
            val badSorted = badBlockCells.sortedBy { confidences[it]?.margin ?: 0.0 }
            rankedCells.addAll(badSorted.take(4))

            // 2) 若为颜色多/少，优先加入属于多出颜色且置信度最低的格
            if (validation.errorType == ValidationErrorType.COLOR_COUNT_MISMATCH && surplusColors.isNotEmpty()) {
                val surplusCells = ArrayList<CellKey>()
                for (face in Face.STANDARD_ORDER) {
                    val (rows, cols) = puzzleId.faceDims(face)
                    val list = state.faces[face] ?: continue
                    for (r in 0 until rows) {
                        for (c in 0 until cols) {
                            if (isVoidCenter(puzzleId, r, c)) continue
                            val col = list.getOrNull(r * cols + c)
                            if (col in surplusColors) surplusCells.add(CellKey(face, r, c))
                        }
                    }
                }
                surplusCells.sortBy { confidences[it]?.margin ?: 0.0 }
                for (sc in surplusCells) {
                    if (rankedCells.size >= 4) break
                    rankedCells.add(sc)
                }
            }

            // 3) 补充全局置信度最低的格（优先角块/棱块匹配错误类型）
            val remainingByConf = confidences.values
                .sortedBy { it.margin }
                .map { it.cell }
            for (c in remainingByConf) {
                if (rankedCells.size >= 4) break
                if (puzzleId == PuzzleId.CUBE_3X3 && c.row == 1 && c.col == 1) continue
                rankedCells.add(c)
            }

            // 4) 若纯手动录入且没有 Lab 置信度，根据错误类型推荐典型角/棱位置（确保至少 2 个快修入口）
            if (rankedCells.size < 2) {
                val fallback = fallbackSuspiciousCellsForManual(puzzleId, validation.errorType)
                for (fc in fallback) {
                    if (rankedCells.size >= 3) break
                    rankedCells.add(fc)
                }
            }
        }

        val fixes = rankedCells.take(4).map { cell ->
            val curCol = state.get(cell.face, cell.row, cell.col)
            val conf = confidences[cell]
            val cands = pickTwoCandidateColors(
                cell = cell,
                currentColor = curCol,
                conf = conf,
                costs = costByCell[cell],
                deficitColors = deficitColors
            )
            val reason = when {
                curCol == null -> "空位待填"
                cell in badBlockCells -> "位于非法/重复块"
                conf != null && conf.overexposedRatio > 0.35f -> "强反光低置信"
                conf != null -> "相近色易混（Δ=${"%.1f".format(conf.margin)}）"
                curCol in surplusColors -> "${curCol.zhName}色超额"
                else -> "待复核格"
            }
            SuspiciousCellFix(
                cell = cell,
                currentColor = curCol,
                candidateColors = cands,
                confidenceMargin = conf?.margin ?: 0.0,
                reason = reason
            )
        }

        return HumanDiagnosis(
            title = title,
            summary = summary,
            errorType = validation.errorType,
            suspiciousCells = fixes
        )
    }

    private fun pickTwoCandidateColors(
        cell: CellKey,
        currentColor: StickerColor?,
        conf: CellConfidence?,
        costs: DoubleArray?,
        deficitColors: List<StickerColor>
    ): List<StickerColor> {
        val result = LinkedHashSet<StickerColor>(2)

        // 1) 若存在缺色，且当前色不属于缺色，优先推荐缺色里 Lab 代价最小的
        if (deficitColors.isNotEmpty()) {
            val sortedDeficits = if (costs != null) {
                deficitColors.sortedBy { costs[it.ordinal] }
            } else {
                deficitColors
            }
            for (d in sortedDeficits) {
                if (d != currentColor && result.size < 2) result.add(d)
            }
        }

        // 2) 使用 Lab 最优/次优备选色
        if (conf != null) {
            if (conf.bestAlternative != currentColor && result.size < 2) result.add(conf.bestAlternative)
            if (conf.secondAlternative != currentColor && result.size < 2) result.add(conf.secondAlternative)
        }

        // 3) 物理常见易混色对兜底（红↔橙、白↔黄、绿↔蓝）
        val confusableFallback = when (currentColor) {
            StickerColor.R -> listOf(StickerColor.O, StickerColor.Y)
            StickerColor.O -> listOf(StickerColor.R, StickerColor.Y)
            StickerColor.W -> listOf(StickerColor.Y, StickerColor.B)
            StickerColor.Y -> listOf(StickerColor.W, StickerColor.O)
            StickerColor.G -> listOf(StickerColor.B, StickerColor.Y)
            StickerColor.B -> listOf(StickerColor.G, StickerColor.W)
            null -> listOf(cell.face.defaultColor, StickerColor.W)
        }
        for (c in confusableFallback) {
            if (c != currentColor && result.size < 2) result.add(c)
        }
        for (c in StickerColor.entries) {
            if (c != currentColor && result.size < 2) result.add(c)
        }

        return result.take(2)
    }

    private fun fallbackSuspiciousCellsForManual(
        puzzleId: PuzzleId,
        errorType: ValidationErrorType
    ): List<CellKey> {
        return when (errorType) {
            ValidationErrorType.CORNER_ORIENTATION_ERROR -> listOf(
                CellKey(Face.U, puzzleId.faceDims(Face.U).first - 1, puzzleId.faceDims(Face.U).second - 1),
                CellKey(Face.F, 0, puzzleId.faceDims(Face.F).second - 1),
                CellKey(Face.R, 0, 0)
            )
            ValidationErrorType.EDGE_ORIENTATION_ERROR -> listOf(
                CellKey(Face.U, puzzleId.faceDims(Face.U).first - 1, puzzleId.faceDims(Face.U).second / 2),
                CellKey(Face.F, 0, puzzleId.faceDims(Face.F).second / 2)
            )
            else -> listOf(
                CellKey(Face.F, 0, 0),
                CellKey(Face.R, 0, 0)
            )
        }
    }

    private fun buildStateFromMap(
        puzzleId: PuzzleId,
        assigned: Map<CellKey, StickerColor>
    ): StandardCubeState {
        val faceMap = LinkedHashMap<Face, List<StickerColor?>>(6)
        for (face in Face.STANDARD_ORDER) {
            val (rows, cols) = puzzleId.faceDims(face)
            val list = ArrayList<StickerColor?>(rows * cols)
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    if (isVoidCenter(puzzleId, r, c)) {
                        list.add(null)
                    } else {
                        list.add(assigned[CellKey(face, r, c)])
                    }
                }
            }
            faceMap[face] = list
        }
        return StandardCubeState(puzzleId, faceMap)
    }

    private fun buildFallbackState(
        puzzleId: PuzzleId,
        sampleMap: Map<CellKey, CellSampleResult>,
        referencePalette: Map<StickerColor, LabColor>,
        manualOverrides: Map<CellKey, StickerColor>
    ): StandardCubeState {
        val faceMap = LinkedHashMap<Face, List<StickerColor?>>(6)
        for (face in Face.STANDARD_ORDER) {
            val (rows, cols) = puzzleId.faceDims(face)
            val list = ArrayList<StickerColor?>(rows * cols)
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    if (isVoidCenter(puzzleId, r, c)) {
                        list.add(null)
                    } else {
                        val key = CellKey(face, r, c)
                        val manual = manualOverrides[key]
                        val sample = sampleMap[key]
                        list.add(manual ?: sample?.let { classifyPreviewColor(it.lab, referencePalette) })
                    }
                }
            }
            faceMap[face] = list
        }
        return StandardCubeState(puzzleId, faceMap)
    }

    private fun vectorToFace(x: Int, y: Int, z: Int): Face = when {
        y == 1 -> Face.U
        y == -1 -> Face.D
        x == 1 -> Face.R
        x == -1 -> Face.L
        z == 1 -> Face.F
        else -> Face.B
    }

    private fun faceCellToGrid(
        face: Face, r: Int, c: Int,
        maxGx: Int, maxGy: Int, maxGz: Int
    ): Triple<Int, Int, Int> = when (face) {
        Face.U -> Triple(2 * c - maxGx, maxGy, 2 * r - maxGz)
        Face.R -> Triple(maxGx, maxGy - 2 * r, maxGz - 2 * c)
        Face.F -> Triple(2 * c - maxGx, maxGy - 2 * r, maxGz)
        Face.D -> Triple(2 * c - maxGx, -maxGy, maxGz - 2 * r)
        Face.L -> Triple(-maxGx, maxGy - 2 * r, 2 * c - maxGz)
        Face.B -> Triple(maxGx - 2 * c, maxGy - 2 * r, -maxGz)
    }
}
