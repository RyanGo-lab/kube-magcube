package com.kube.magcube.camera

import com.kube.magcube.core.model.StickerColor
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * CIE L*a*b* (D65) 色彩空间点。
 */
data class LabColor(
    val l: Double,
    val a: Double,
    val b: Double
) {
    fun isFinite(): Boolean = l.isFinite() && a.isFinite() && b.isFinite()
}

/**
 * 单格像素 L1 采样结果。
 */
data class CellSampleResult(
    val lab: LabColor,
    val previewRgb: Int,
    val overexposedRatio: Float,
    val isOverexposed: Boolean,
    val sampleCount: Int,
    val redClippedRatio: Float = 0f
)

/**
 * 纯离线 CIE Lab / CIEDE2000 色彩科学工具集（零 Android 运行时依赖，支持纯 JVM 单测）。
 */
object ColorScience {

    // D65 标准白点
    private const val XN = 0.95047
    private const val YN = 1.00000
    private const val ZN = 1.08883
    private const val EPS = 216.0 / 24389.0
    private const val KAPPA = 24389.0 / 27.0

    fun rgbToLab(r: Int, g: Int, b: Int): LabColor {
        val sr = srgbToLinear(r.coerceIn(0, 255) / 255.0)
        val sg = srgbToLinear(g.coerceIn(0, 255) / 255.0)
        val sb = srgbToLinear(b.coerceIn(0, 255) / 255.0)

        val x = (0.4124564 * sr + 0.3575761 * sg + 0.1804375 * sb) / XN
        val y = (0.2126729 * sr + 0.7151522 * sg + 0.0721750 * sb) / YN
        val z = (0.0193339 * sr + 0.1191920 * sg + 0.9503041 * sb) / ZN

        val fx = labF(x)
        val fy = labF(y)
        val fz = labF(z)

        return LabColor(
            l = 116.0 * fy - 16.0,
            a = 500.0 * (fx - fy),
            b = 200.0 * (fy - fz)
        )
    }

    // Estimate exposure from the brightest stickers, not the whole background.
    // Never stretch a near-black signal or replace the stored measurements.
    fun recoverShadow(samples: List<CellSampleResult?>): List<CellSampleResult?> {
        val levels = samples.mapNotNull { it?.previewRgb }.map {
            maxOf(it ushr 16 and 255,it ushr 8 and 255,it and 255)
        }.sorted()
        if (levels.size < 5) return samples
        val bright = levels[levels.size-2]
        if (bright !in 34..159) return samples
        val gain = minOf(2.8, 184.0 / bright)
        return samples.map { s ->
            if (s == null) null else {
                fun channel(shift: Int) = (((s.previewRgb ushr shift) and 255)*gain).roundToInt().coerceAtMost(255)
                val lab = rgbToLab(channel(16),channel(8),channel(0))
                s.copy(lab=lab,previewRgb=labToRgbInt(lab))
            }
        }
    }

    fun rgbIntToLab(rgb: Int): LabColor {
        val r = (rgb ushr 16) and 0xFF
        val g = (rgb ushr 8) and 0xFF
        val b = rgb and 0xFF
        return rgbToLab(r, g, b)
    }

    fun hexToRgbInt(hex: String): Int {
        val clean = hex.trim().removePrefix("#")
        val v = clean.toIntOrNull(16) ?: 0xFFFFFF
        return 0xFF000000.toInt() or (v and 0x00FFFFFF)
    }

    fun rgbIntToHex(rgb: Int): String {
        val r = (rgb ushr 16) and 0xFF
        val g = (rgb ushr 8) and 0xFF
        val b = rgb and 0xFF
        return "#%02X%02X%02X".format(r, g, b)
    }

    fun hexToLab(hex: String): LabColor = rgbIntToLab(hexToRgbInt(hex))

    fun labToRgbInt(lab: LabColor): Int {
        val fy = (lab.l + 16.0) / 116.0
        val fx = fy + lab.a / 500.0
        val fz = fy - lab.b / 200.0

        val x = labFInv(fx) * XN
        val y = labFInv(fy) * YN
        val z = labFInv(fz) * ZN

        val lr = 3.2404542 * x - 1.5371385 * y - 0.4985314 * z
        val lg = -0.9692660 * x + 1.8760108 * y + 0.0415560 * z
        val lb = 0.0556434 * x - 0.2040259 * y + 1.0572252 * z

        val r = (linearToSrgb(lr) * 255.0).roundToInt().coerceIn(0, 255)
        val g = (linearToSrgb(lg) * 255.0).roundToInt().coerceIn(0, 255)
        val b = (linearToSrgb(lb) * 255.0).roundToInt().coerceIn(0, 255)
        return 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
    }

    /**
     * sRGB [0..255] 转 HSV（H ∈ [0, 360), S ∈ [0, 1], V ∈ [0, 1]），用于前置白/蓝分离约束。
     */
    fun rgbToHsv(r: Int, g: Int, b: Int): Triple<Double, Double, Double> {
        val rf = r.coerceIn(0, 255) / 255.0
        val gf = g.coerceIn(0, 255) / 255.0
        val bf = b.coerceIn(0, 255) / 255.0
        val cMax = max(rf, max(gf, bf))
        val cMin = min(rf, min(gf, bf))
        val delta = cMax - cMin
        val h = when {
            delta < 1e-6 -> 0.0
            cMax == rf -> 60.0 * (((gf - bf) / delta) % 6.0)
            cMax == gf -> 60.0 * (((bf - rf) / delta) + 2.0)
            else -> 60.0 * (((rf - gf) / delta) + 4.0)
        }.let { if (it < 0.0) it + 360.0 else it }
        val s = if (cMax <= 1e-6) 0.0 else delta / cMax
        return Triple(h, s, cMax)
    }

    fun labToHsv(lab: LabColor): Triple<Double, Double, Double> {
        val rgb = labToRgbInt(lab)
        return rgbToHsv((rgb ushr 16) and 0xFF, (rgb ushr 8) and 0xFF, rgb and 0xFF)
    }

    /**
     * CIE Lab 色度半径 C* = sqrt(a^2 + b^2)，用于白/蓝强分离铁律护城河。
     */
    fun chroma(lab: LabColor): Double = hypot(lab.a, lab.b)

    /**
     * 块面内相对动态白平衡：从已扫+当前帧中挑选低饱和度（S < 0.30）、高明度（V > 0.35）的近白像素组，
     * 估算环境光 a* 与 b* 白点漂移量（抵消显示器蓝光或台灯暖光偏色）。
     */
    fun estimateWhitePointShift(labs: List<LabColor>): Pair<Double, Double> {
        if (labs.isEmpty()) return 0.0 to 0.0
        val whiteCandidates = labs.filter { lab ->
            val (_, s, v) = labToHsv(lab)
            (s < 0.28 && chroma(lab) < 22.0) && v > 0.35
        }.sortedByDescending { it.l }
        if (whiteCandidates.isEmpty()) return 0.0 to 0.0
        val topCount = max(1, (whiteCandidates.size * 0.40).roundToInt())
        val top = whiteCandidates.subList(0, topCount)
        val medA = top.map { it.a }.sorted().let { it[it.size / 2] }
        val medB = top.map { it.b }.sorted().let { it[it.size / 2] }
        // 温和钳位，防止异常色块带偏全局白点
        return medA.coerceIn(-12.0, 12.0) to medB.coerceIn(-16.0, 16.0)
    }

    fun defaultReferenceLabPalette(
        hexOverrides: Map<StickerColor, String> = emptyMap()
    ): Map<StickerColor, LabColor> {
        if (hexOverrides.isEmpty()) {
            return stickerlessReferenceLabPalette()
        }
        return StickerColor.entries.associateWith { color ->
            val ov = hexOverrides[color]
            if (ov != null) hexToLab(ov) else stickerlessReferenceLabPalette()[color]!!
        }
    }

    /**
     * 针对现代无贴纸亮色磁力魔方（压曝 -1.2 EV 下）的 CIE Lab 初始基准锚点：
     * - YELLOW 为荧光柠檬黄，核心特征是 a* 微负 (-6)
     * - ORANGE 为亮橘橙，核心特征是 a* 强正 (+42) 且 b* 高 (+62)
     * - RED 为鲜红，核心特征是 a* 极高 (+64)、b* 明显低于橙 (+32) 且 L* 较低 (46)
     */
    fun stickerlessReferenceLabPalette(): Map<StickerColor, LabColor> = linkedMapOf(
        StickerColor.W to LabColor(88.0, 0.0, 0.0),
        StickerColor.Y to LabColor(86.0, -6.0, 72.0),
        StickerColor.O to LabColor(66.0, 42.0, 62.0),
        StickerColor.R to LabColor(46.0, 64.0, 32.0),
        StickerColor.G to LabColor(58.0, -54.0, 34.0),
        StickerColor.B to LabColor(36.0, 14.0, -56.0)
    )

    /**
     * CIE76 欧氏色差（快速粗比较与稳帧抖动检测）。
     */
    fun deltaE76(c1: LabColor, c2: LabColor): Double {
        val dl = c1.l - c2.l
        val da = c1.a - c2.a
        val db = c1.b - c2.b
        return sqrt(dl * dl + da * da + db * db)
    }

    /**
     * 完整 CIEDE2000 感知色差（在暖光下大幅提升红/橙、白/黄、绿/蓝区分度）。
     */
    fun deltaE2000(c1: LabColor, c2: LabColor): Double {
        val l1 = c1.l; val a1 = c1.a; val b1 = c1.b
        val l2 = c2.l; val a2 = c2.a; val b2 = c2.b

        val c1Star = hypot(a1, b1)
        val c2Star = hypot(a2, b2)
        val cBar = 0.5 * (c1Star + c2Star)
        val cBar7 = cBar.pow(7.0)
        val g = 0.5 * (1.0 - sqrt(cBar7 / (cBar7 + 25.0.pow(7.0))))

        val a1Prime = (1.0 + g) * a1
        val a2Prime = (1.0 + g) * a2
        val c1Prime = hypot(a1Prime, b1)
        val c2Prime = hypot(a2Prime, b2)

        val h1Prime = hueAngleDeg(b1, a1Prime)
        val h2Prime = hueAngleDeg(b2, a2Prime)

        val deltaLPrime = l2 - l1
        val deltaCPrime = c2Prime - c1Prime

        val deltaSmallHPrime = when {
            c1Prime * c2Prime == 0.0 -> 0.0
            abs(h2Prime - h1Prime) <= 180.0 -> h2Prime - h1Prime
            h2Prime - h1Prime > 180.0 -> (h2Prime - h1Prime) - 360.0
            else -> (h2Prime - h1Prime) + 360.0
        }
        val deltaBigHPrime = 2.0 * sqrt(c1Prime * c2Prime) * sin(Math.toRadians(deltaSmallHPrime * 0.5))

        val lBarPrime = 0.5 * (l1 + l2)
        val cBarPrime = 0.5 * (c1Prime + c2Prime)
        val hBarPrime = when {
            c1Prime * c2Prime == 0.0 -> h1Prime + h2Prime
            abs(h1Prime - h2Prime) <= 180.0 -> 0.5 * (h1Prime + h2Prime)
            (h1Prime + h2Prime) < 360.0 -> 0.5 * (h1Prime + h2Prime + 360.0)
            else -> 0.5 * (h1Prime + h2Prime - 360.0)
        }

        val t = 1.0 -
            0.17 * cos(Math.toRadians(hBarPrime - 30.0)) +
            0.24 * cos(Math.toRadians(2.0 * hBarPrime)) +
            0.32 * cos(Math.toRadians(3.0 * hBarPrime + 6.0)) -
            0.20 * cos(Math.toRadians(4.0 * hBarPrime - 63.0))

        val deltaTheta = 30.0 * exp(-((hBarPrime - 275.0) / 25.0).pow(2.0))
        val cBarPrime7 = cBarPrime.pow(7.0)
        val rC = 2.0 * sqrt(cBarPrime7 / (cBarPrime7 + 25.0.pow(7.0)))
        val lMinus50Sq = (lBarPrime - 50.0).pow(2.0)
        val sL = 1.0 + (0.015 * lMinus50Sq) / sqrt(20.0 + lMinus50Sq)
        val sC = 1.0 + 0.045 * cBarPrime
        val sH = 1.0 + 0.015 * cBarPrime * t
        val rT = -sin(Math.toRadians(2.0 * deltaTheta)) * rC

        val termL = deltaLPrime / sL
        val termC = deltaCPrime / sC
        val termH = deltaBigHPrime / sH

        return sqrt(max(0.0, termL * termL + termC * termC + termH * termH + rT * termC * termH))
    }

    private fun hueAngleDeg(b: Double, aPrime: Double): Double {
        if (b == 0.0 && aPrime == 0.0) return 0.0
        val deg = Math.toDegrees(atan2(b, aPrime))
        return if (deg >= 0.0) deg else deg + 360.0
    }

    private fun srgbToLinear(c: Double): Double =
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun linearToSrgb(c: Double): Double {
        val clamped = c.coerceIn(0.0, 1.0)
        return if (clamped <= 0.0031308) 12.92 * clamped else 1.055 * clamped.pow(1.0 / 2.4) - 0.055
    }

    private fun labF(t: Double): Double =
        if (t > EPS) t.pow(1.0 / 3.0) else (KAPPA * t + 16.0) / 116.0

    private fun labFInv(f: Double): Double {
        val f3 = f * f * f
        return if (f3 > EPS) f3 else (116.0 * f - 16.0) / KAPPA
    }
}

/**
 * L1 像素采样器（抗 45% Logo 环带 + 镜面高光过曝检测与离群点剔除 + CIE Lab 主色中位数）。
 *
 * 单元格采样以局部基描述：
 * 像素位置 P(u, v) = (cx + u * ux + v * vx, cy + u * uy + v * vy)
 * 其中 u, v ∈ [-0.5, +0.5] 覆盖整个单元格。
 */
object CellPixelSampler {

    // 3×3 / 3×3×2 中心块严格避开正中央 45%×45% Logo 印刷区（半宽 = 0.225），
    // 仅采样外圈纯色环带 55%～82% 范围（半宽 0.275 ~ 0.41）
    const val LOGO_EXCLUSION_HALF_SIZE = 0.225f
    const val RING_INNER_HALF_SIZE = 0.275f
    const val RING_OUTER_HALF_SIZE = 0.41f
    // 普通块仅采样最核心 35%×35% 区域（半宽 = 0.175），彻底远离边缘暗影与倒角
    const val STANDARD_INNER_HALF_SIZE = 0.175f
    const val OVEREXPOSE_RATIO_THRESHOLD = 0.60f

    // 预生成普通格 7×7 归一化采样点 (u, v)，覆盖中心 40%×40%
    private val standardOffsets: List<Pair<Float, Float>> by lazy {
        val pts = ArrayList<Pair<Float, Float>>(49)
        val n = 7
        for (iy in 0 until n) {
            val v = -STANDARD_INNER_HALF_SIZE + (2f * STANDARD_INNER_HALF_SIZE) * iy / (n - 1)
            for (ix in 0 until n) {
                val u = -STANDARD_INNER_HALF_SIZE + (2f * STANDARD_INNER_HALF_SIZE) * ix / (n - 1)
                pts.add(u to v)
            }
        }
        pts
    }

    // 预生成抗 Logo 外圈纯色环带采样点：严格排除中央 45% 印刷区并落在外圈 55%~82% 环带
    val centerRingOffsets: List<Pair<Float, Float>> by lazy {
        val pts = ArrayList<Pair<Float, Float>>(96)
        val n = 15
        for (iy in 0 until n) {
            val v = -RING_OUTER_HALF_SIZE + (2f * RING_OUTER_HALF_SIZE) * iy / (n - 1)
            for (ix in 0 until n) {
                val u = -RING_OUTER_HALF_SIZE + (2f * RING_OUTER_HALF_SIZE) * ix / (n - 1)
                val maxCoord = max(abs(u), abs(v))
                // 仅保留 55% ~ 82% 外圈纯色环带，彻底跳过中央 45% Logo 及边缘晕染
                if (maxCoord < RING_INNER_HALF_SIZE - 1e-4f || maxCoord > RING_OUTER_HALF_SIZE + 1e-4f) {
                    continue
                }
                // 避开四角 Florian Cut 倒角圆弧边缘
                if (hypot(u.toDouble(), v.toDouble()) > 0.495) continue
                pts.add(u to v)
            }
        }
        pts
    }

    /**
     * 直接从 CameraX RGBA_8888 ByteBuffer 采样一格。
     */
    fun sampleFromRgbaBuffer(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        cx: Float,
        cy: Float,
        ux: Float,
        uy: Float,
        vx: Float,
        vy: Float,
        excludeCenterLogo: Boolean
    ): CellSampleResult {
        val offsets = if (excludeCenterLogo) centerRingOffsets else standardOffsets
        val rList = IntArray(offsets.size)
        val gList = IntArray(offsets.size)
        val bList = IntArray(offsets.size)
        var count = 0
        val cap = buffer.capacity()

        for ((u, v) in offsets) {
            val px = (cx + u * ux + v * vx).roundToInt()
            val py = (cy + u * uy + v * vy).roundToInt()
            if (px < 0 || px >= width || py < 0 || py >= height) continue
            val idx = py * rowStride + px * pixelStride
            if (idx < 0 || idx + 2 >= cap) continue
            rList[count] = buffer.get(idx).toInt() and 0xFF
            gList[count] = buffer.get(idx + 1).toInt() and 0xFF
            bList[count] = buffer.get(idx + 2).toInt() and 0xFF
            count++
        }

        return aggregateSamples(rList, gList, bList, count)
    }

    /**
     * 从纯 JVM RGBA_8888 ByteArray 采样一格（用于离线验证与单元测试）。
     */
    fun sampleFromRgbaArray(
        rgba: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int = width * 4,
        pixelStride: Int = 4,
        cx: Float,
        cy: Float,
        ux: Float,
        uy: Float,
        vx: Float,
        vy: Float,
        excludeCenterLogo: Boolean
    ): CellSampleResult {
        val offsets = if (excludeCenterLogo) centerRingOffsets else standardOffsets
        val rList = IntArray(offsets.size)
        val gList = IntArray(offsets.size)
        val bList = IntArray(offsets.size)
        var count = 0

        for ((u, v) in offsets) {
            val px = (cx + u * ux + v * vx).roundToInt()
            val py = (cy + u * uy + v * vy).roundToInt()
            if (px < 0 || px >= width || py < 0 || py >= height) continue
            val idx = py * rowStride + px * pixelStride
            if (idx < 0 || idx + 2 >= rgba.size) continue
            rList[count] = rgba[idx].toInt() and 0xFF
            gList[count] = rgba[idx + 1].toInt() and 0xFF
            bList[count] = rgba[idx + 2].toInt() and 0xFF
            count++
        }

        return aggregateSamples(rList, gList, bList, count)
    }

    /**
     * L1 去高光过曝离群点 + CIE Lab 核心众数/中位数聚合。
     */
    internal fun aggregateSamples(
        rArr: IntArray,
        gArr: IntArray,
        bArr: IntArray,
        count: Int
    ): CellSampleResult {
        if (count <= 0) {
            return CellSampleResult(
                lab = LabColor(50.0, 0.0, 0.0),
                previewRgb = 0xFF808080.toInt(),
                overexposedRatio = 0f,
                isOverexposed = false,
                sampleCount = 0
            )
        }

        var overexposedCount = 0
        var redClippedCount = 0
        val cleanLabs = ArrayList<LabColor>(count)
        val allLabs = ArrayList<LabColor>(count)

        for (i in 0 until count) {
            val r = rArr[i]
            val g = gArr[i]
            val b = bArr[i]
            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            // 镜面反光削波判据：三通道高饱和溢出接近纯白上限（>=248）或高亮无色斑
            val isClippedSpecular = (r >= 248 && g >= 248 && b >= 248) ||
                (maxC >= 254 && (maxC - minC) <= 8)
            if (isClippedSpecular) overexposedCount++
            // 橙/红 R 通道爆表监测（R >= 252 且 G/B 明显偏低，说明高光导致橙色即将漂黄）
            if (r >= 252 && b <= 180 && (r - b) >= 60) redClippedCount++

            val lab = ColorScience.rgbToLab(r, g, b)
            allLabs.add(lab)

            // 剔除高光过曝像素与无色纯黑缝隙（保留阴天高饱和深蓝等暗色贴纸像素）
            val isDarkNeutralGap = lab.l < 14.0 && lab.b > -6.0 && (maxC - minC) < 18
            if (!isClippedSpecular && !isDarkNeutralGap) {
                cleanLabs.add(lab)
            }
        }

        val overexposedRatio = overexposedCount.toFloat() / count.toFloat()
        val redClippedRatio = redClippedCount.toFloat() / count.toFloat()
        val isOverexposed = overexposedRatio > OVEREXPOSE_RATIO_THRESHOLD

        // 若剔除过曝/黑缝后仍有足够像素（至少 25% 或 >= 6 点），优先使用干净像素集；
        // 否则（如极亮灯光下的白贴纸）退回全部非极暗像素
        val workingRaw = when {
            cleanLabs.size >= max(6, (count * 0.25f).roundToInt()) -> cleanLabs
            else -> allLabs.filter { it.l >= 10.0 }.ifEmpty { allLabs }
        }

        // 剔除最亮 15%（镜面反光）和最暗 15%（边缘暗影），再求核心中位 Lab/RGB
        val working = if (workingRaw.size >= 10) {
            val byLightness = workingRaw.sortedBy { it.l }
            val trimEach = max(1, (byLightness.size * 0.15).roundToInt())
            val startIdx = trimEach.coerceAtMost(byLightness.size - 1)
            val endIdx = (byLightness.size - trimEach).coerceAtLeast(startIdx + 1)
            byLightness.subList(startIdx, endIdx)
        } else {
            workingRaw
        }

        // 第一轮：求各通道中位数作为粗主色锚点
        val medL = median(working.map { it.l })
        val medA = median(working.map { it.a })
        val medB = median(working.map { it.b })
        val roughMedian = LabColor(medL, medA, medB)

        // 第二轮：按到粗中位数的 Lab 距离排序，仅保留最密集的核心 65% 主色簇（强抗残留 Logo 边/反光杂点）
        val sortedByDist = working.sortedBy { ColorScience.deltaE76(it, roughMedian) }
        val coreSize = max(1, (sortedByDist.size * 0.65).roundToInt())
        val core = sortedByDist.subList(0, coreSize)

        val finalLab = LabColor(
            l = median(core.map { it.l }),
            a = median(core.map { it.a }),
            b = median(core.map { it.b })
        )

        return CellSampleResult(
            lab = finalLab,
            previewRgb = ColorScience.labToRgbInt(finalLab),
            overexposedRatio = overexposedRatio,
            isOverexposed = isOverexposed,
            sampleCount = count,
            redClippedRatio = redClippedRatio
        )
    }

    private fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else 0.5 * (sorted[mid - 1] + sorted[mid])
    }
}
