package research.p1

import com.kube.magcube.camera.CellKey
import com.kube.magcube.camera.CellPixelSampler
import com.kube.magcube.camera.CellSampleResult
import com.kube.magcube.camera.ColorScience
import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.MoveNotation
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.PuzzleModel
import com.kube.magcube.core.model.StandardCubeState
import com.kube.magcube.core.model.StickerColor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 合成魔方扫描物理前向模拟器（仅用于 P1 独立 A/B 基准，**不是实拍数据**）。
 *
 * 显式物理模型：
 * 1. 通过正式 [PuzzleModel] + [MoveNotation.makeScramble] 生成 100% 物理合法随机打乱态；
 * 2. 将每色线性 RGB 反射率乘以：光源色温残差增益 (gainR, gainG, gainB) × 曝光系数 × 单面受光倾斜系数 × 面内轻微照度梯度；
 * 3. 叠加镜面高光离群像素（白色加性反光）与高斯传感器噪声，转 sRGB 并 8-bit 截断（含 R 通道饱和削波）；
 * 4. 每格 49 像素（7×7）全部喂入**正式** [CellPixelSampler.aggregateSamples] 得到 [CellSampleResult]，
 *    严格复用既有 L1 去反光中位数采样链路。
 */
object SyntheticScanSimulator {

    data class LinearRgb(val r: Double, val g: Double, val b: Double)

    data class ScanCondition(
        val id: String,
        val description: String,
        val paletteName: String,
        val illuminantGain: LinearRgb,
        val exposure: Double,
        val perFaceGainRange: ClosedFloatingPointRange<Double>,
        val withinFaceGradient: Double,
        val specularFrac: Double,
        val specularStrength: Double,
        val noiseStd: Double,
        val randomizePerScan: Boolean = false,
        val perFaceAwbDrift: Double = 0.0,
        val cellVeilProb: Double = 0.0,
        val cellVeilMax: Double = 0.0,
        val centerBiasStrength: Double = 0.0
    )

    data class SimulatedScan(
        val conditionId: String,
        val seed: Int,
        val truthState: StandardCubeState,
        val rawSamples: Map<Face, List<CellSampleResult?>>
    )

    fun srgbToLinear(c: Double): Double =
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    fun linearToSrgb(c: Double): Double {
        val clamped = c.coerceIn(0.0, 1.0)
        return if (clamped <= 0.0031308) 12.92 * clamped else 1.055 * clamped.pow(1.0 / 2.4) - 0.055
    }

    private fun hexToLinear(hex: String): LinearRgb {
        val rgb = ColorScience.hexToRgbInt(hex)
        return LinearRgb(
            srgbToLinear(((rgb ushr 16) and 0xFF) / 255.0),
            srgbToLinear(((rgb ushr 8) and 0xFF) / 255.0),
            srgbToLinear((rgb and 0xFF) / 255.0)
        )
    }

    /** 标准无贴纸磁力魔方反射率（基于 StickerColor.defaultHex）。 */
    val standardPalette: Map<StickerColor, LinearRgb> = mapOf(
        StickerColor.W to hexToLinear("#EFEFE8"),
        StickerColor.Y to hexToLinear("#EDE026"),
        StickerColor.O to hexToLinear("#EE6C1B"),
        StickerColor.R to hexToLinear("#CC2226"),
        StickerColor.G to hexToLinear("#18B542"),
        StickerColor.B to hexToLinear("#1658CC")
    )

    /**
     * 低红-橙对比度魔方（“困难魔方”：亮珊瑚红 + 深橘橙，红橙在 Lab 下距离压缩约 35%）。
     * 用于压力测试高混色风险批次，真实分布仍需实拍样本标定。
     */
    val hardRoPalette: Map<StickerColor, LinearRgb> = mapOf(
        StickerColor.W to hexToLinear("#EFEFE8"),
        StickerColor.Y to hexToLinear("#EDE026"),
        StickerColor.O to hexToLinear("#E45620"), // 偏深偏红的橙
        StickerColor.R to hexToLinear("#D63626"), // 偏亮偏暖的珊瑚红
        StickerColor.G to hexToLinear("#18B542"),
        StickerColor.B to hexToLinear("#1658CC")
    )

    val allConditions: List<ScanCondition> = listOf(
        ScanCondition(
            id = "C1_daylight_clean",
            description = "日光 D65 / 正常曝光 / 轻微面间照度差",
            paletteName = "standard",
            illuminantGain = LinearRgb(1.00, 1.00, 1.00),
            exposure = 0.92,
            perFaceGainRange = 0.92..1.08,
            withinFaceGradient = 0.04,
            specularFrac = 0.05,
            specularStrength = 0.55,
            noiseStd = 3.5
        ),
        ScanCondition(
            id = "C2_warm_tungsten",
            description = "暖光台灯(~2900K) + AWB 未完全校正",
            paletteName = "standard",
            illuminantGain = LinearRgb(1.38, 1.00, 0.58),
            exposure = 0.96,
            perFaceGainRange = 0.88..1.12,
            withinFaceGradient = 0.06,
            specularFrac = 0.08,
            specularStrength = 0.65,
            noiseStd = 4.5
        ),
        ScanCondition(
            id = "C3_warm_red_clip",
            description = "暖光 + 轻过曝（红/橙 R 通道接近 255 削波）",
            paletteName = "standard",
            illuminantGain = LinearRgb(1.48, 1.04, 0.56),
            exposure = 1.18,
            perFaceGainRange = 0.86..1.16,
            withinFaceGradient = 0.07,
            specularFrac = 0.12,
            specularStrength = 0.75,
            noiseStd = 4.5
        ),
        ScanCondition(
            id = "C4_dim_cool",
            description = "阴天/暗光欠曝 + 传感器噪声升高",
            paletteName = "standard",
            illuminantGain = LinearRgb(0.88, 0.98, 1.18),
            exposure = 0.52,
            perFaceGainRange = 0.84..1.16,
            withinFaceGradient = 0.06,
            specularFrac = 0.04,
            specularStrength = 0.45,
            noiseStd = 7.5
        ),
        ScanCondition(
            id = "C5_cross_face_tilt",
            description = "微暖光 + 6 面翻面受光不均(0.70~1.35x)",
            paletteName = "standard",
            illuminantGain = LinearRgb(1.24, 1.00, 0.74),
            exposure = 0.95,
            perFaceGainRange = 0.70..1.35,
            withinFaceGradient = 0.10,
            specularFrac = 0.08,
            specularStrength = 0.65,
            noiseStd = 4.5
        ),
        ScanCondition(
            id = "C6_hard_cube_warm",
            description = "低红橙对比度魔方 + 暖光 + 翻面照度差",
            paletteName = "hard_ro",
            illuminantGain = LinearRgb(1.32, 1.00, 0.64),
            exposure = 0.96,
            perFaceGainRange = 0.82..1.20,
            withinFaceGradient = 0.08,
            specularFrac = 0.10,
            specularStrength = 0.65,
            noiseStd = 5.0
        ),
        ScanCondition(
            id = "C7_mixed_stress",
            description = "混合域随机压力（色温/曝光/面差/红橙距离全随机）",
            paletteName = "mixed",
            illuminantGain = LinearRgb(1.0, 1.0, 1.0),
            exposure = 1.0,
            perFaceGainRange = 0.74..1.28,
            withinFaceGradient = 0.09,
            specularFrac = 0.10,
            specularStrength = 0.65,
            noiseStd = 5.5,
            randomizePerScan = true
        ),
        ScanCondition(
            id = "C8_per_face_awb_drift",
            description = "未锁 AWB 导致 6 面间色温漂移(±18%) + 困难红橙魔方",
            paletteName = "hard_ro",
            illuminantGain = LinearRgb(1.32, 1.00, 0.62),
            exposure = 0.98,
            perFaceGainRange = 0.76..1.28,
            withinFaceGradient = 0.08,
            specularFrac = 0.08,
            specularStrength = 0.60,
            noiseStd = 5.0,
            perFaceAwbDrift = 0.18
        ),
        ScanCondition(
            id = "C9_veiling_glare_warm",
            description = "暖光 + 整格漫反射反光面纱(L1中位数无法剔除) + 困难红橙",
            paletteName = "hard_ro",
            illuminantGain = LinearRgb(1.36, 1.00, 0.60),
            exposure = 1.02,
            perFaceGainRange = 0.80..1.22,
            withinFaceGradient = 0.08,
            specularFrac = 0.10,
            specularStrength = 0.65,
            noiseStd = 5.0,
            cellVeilProb = 0.35,
            cellVeilMax = 0.13
        ),
        ScanCondition(
            id = "C10_center_anchor_bias",
            description = "困难红橙 + 红/橙中心块受单面反光/阴影偏移（单点原型脆弱性测试）",
            paletteName = "hard_ro",
            illuminantGain = LinearRgb(1.30, 1.00, 0.64),
            exposure = 0.98,
            perFaceGainRange = 0.78..1.24,
            withinFaceGradient = 0.08,
            specularFrac = 0.08,
            specularStrength = 0.60,
            noiseStd = 5.0,
            centerBiasStrength = 0.12
        ),
        ScanCondition(
            id = "C11_extreme_compound",
            description = "复合极限工况（困难红橙 + 2700K暖光 + 面间AWB漂移 + 反光面纱 + 中心偏置）",
            paletteName = "hard_ro",
            illuminantGain = LinearRgb(1.42, 1.02, 0.54),
            exposure = 1.08,
            perFaceGainRange = 0.75..1.28,
            withinFaceGradient = 0.09,
            specularFrac = 0.10,
            specularStrength = 0.65,
            noiseStd = 5.5,
            perFaceAwbDrift = 0.14,
            cellVeilProb = 0.30,
            cellVeilMax = 0.10,
            centerBiasStrength = 0.10
        )
    )

    private fun nextGaussian(rng: Random): Double {
        val u1 = rng.nextDouble().coerceAtLeast(1e-12)
        val u2 = rng.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
    }

    private fun sampleRange(rng: Random, r: ClosedFloatingPointRange<Double>): Double =
        r.start + rng.nextDouble() * (r.endInclusive - r.start)

    fun simulate(condition: ScanCondition, seed: Int): SimulatedScan {
        val rng = Random(seed)
        val model = PuzzleModel(PuzzleId.CUBE_3X3)
        model.applyMoves(MoveNotation.makeScramble(PuzzleId.CUBE_3X3, rng, 20))
        val truth = model.exportStandardState()

        val palette = when (condition.paletteName) {
            "hard_ro" -> hardRoPalette
            "mixed" -> if (rng.nextDouble() < 0.5) standardPalette else hardRoPalette
            else -> standardPalette
        }

        val illum = if (condition.randomizePerScan) {
            // t ∈ [0,1]: 0=偏冷 7000K, 1=强暖光 2700K
            val t = rng.nextDouble()
            LinearRgb(
                r = 0.88 + 0.62 * t,
                g = 0.98 + 0.06 * t,
                b = 1.18 - 0.64 * t
            )
        } else {
            condition.illuminantGain
        }
        val baseExp = if (condition.randomizePerScan) 0.58 + rng.nextDouble() * 0.64 else condition.exposure

        val rawSamples = LinkedHashMap<Face, List<CellSampleResult?>>(6)
        for (face in Face.STANDARD_ORDER) {
            val faceGain = sampleRange(rng, condition.perFaceGainRange)
            val faceAwbR = 1.0 + (rng.nextDouble() * 2.0 - 1.0) * condition.perFaceAwbDrift
            val faceAwbG = 1.0 + (rng.nextDouble() * 2.0 - 1.0) * (condition.perFaceAwbDrift * 0.55)
            val faceAwbB = 1.0 + (rng.nextDouble() * 2.0 - 1.0) * condition.perFaceAwbDrift
            val gradX = (rng.nextDouble() * 2.0 - 1.0) * condition.withinFaceGradient
            val gradY = (rng.nextDouble() * 2.0 - 1.0) * condition.withinFaceGradient
            val faceTruth = truth.faces[face]!!
            val samples = ArrayList<CellSampleResult?>(9)
            for (r in 0 until 3) {
                for (c in 0 until 3) {
                    val col = faceTruth[r * 3 + c]!!
                    val refl = palette[col]!!
                    val isCenter = r == 1 && c == 1
                    // 单格轻微色差/老化微扰（±2%）
                    val cellTint = 1.0 + nextGaussian(rng) * 0.015
                    val cellGrad = (1.0 + (c - 1) * gradX + (r - 1) * gradY).coerceIn(0.75, 1.25)
                    var mult = baseExp * faceGain * cellGrad * cellTint

                    // 整格均匀漫反射面纱（塑料反光覆盖整格，中位数无法剔除）
                    var veil = if (condition.cellVeilProb > 0.0 && rng.nextDouble() < condition.cellVeilProb) {
                        rng.nextDouble() * condition.cellVeilMax
                    } else 0.0

                    // 红/橙中心单点受反光或阴影偏置（测试单点中心原型脆弱性）
                    if (isCenter && condition.centerBiasStrength > 0.0) {
                        if (col == StickerColor.R) {
                            veil += condition.centerBiasStrength * (0.5 + 0.5 * rng.nextDouble())
                        } else if (col == StickerColor.O) {
                            mult *= (1.0 - condition.centerBiasStrength * (1.2 + 0.8 * rng.nextDouble())).coerceAtLeast(0.65)
                        }
                    }

                    val n = 49
                    val rArr = IntArray(n)
                    val gArr = IntArray(n)
                    val bArr = IntArray(n)
                    for (i in 0 until n) {
                        val ir = illum.r * faceAwbR
                        val ig = illum.g * faceAwbG
                        val ib = illum.b * faceAwbB
                        var lr = refl.r * ir * mult + veil * ir
                        var lg = refl.g * ig * mult + veil * ig
                        var lb = refl.b * ib * mult + veil * ib
                        if (rng.nextDouble() < condition.specularFrac) {
                            val sp = condition.specularStrength * (0.5 + 0.5 * rng.nextDouble())
                            lr += sp * ir
                            lg += sp * ig
                            lb += sp * ib
                        }
                        val sr = linearToSrgb(lr) * 255.0 + nextGaussian(rng) * condition.noiseStd
                        val sg = linearToSrgb(lg) * 255.0 + nextGaussian(rng) * condition.noiseStd
                        val sb = linearToSrgb(lb) * 255.0 + nextGaussian(rng) * condition.noiseStd
                        rArr[i] = sr.roundToInt().coerceIn(0, 255)
                        gArr[i] = sg.roundToInt().coerceIn(0, 255)
                        bArr[i] = sb.roundToInt().coerceIn(0, 255)
                    }
                    samples.add(CellPixelSampler.aggregateSamples(rArr, gArr, bArr, n))
                }
            }
            rawSamples[face] = samples
        }

        return SimulatedScan(condition.id, seed, truth, rawSamples)
    }

    fun truthMap(state: StandardCubeState): Map<CellKey, StickerColor> {
        val out = LinkedHashMap<CellKey, StickerColor>(54)
        for (face in Face.STANDARD_ORDER) {
            val list = state.faces[face]!!
            for (r in 0 until 3) for (c in 0 until 3) {
                out[CellKey(face, r, c)] = list[r * 3 + c]!!
            }
        }
        return out
    }
}
