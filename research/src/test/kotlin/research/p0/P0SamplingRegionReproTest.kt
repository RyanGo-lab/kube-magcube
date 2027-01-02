package research.p0

import com.kube.magcube.camera.CellPixelSampler
import com.kube.magcube.camera.CellSampleResult
import com.kube.magcube.camera.ColorScience
import com.kube.magcube.camera.LabColorResolver
import com.kube.magcube.camera.LetterboxSpec
import com.kube.magcube.camera.NormRect
import com.kube.magcube.camera.ViewToImageMapper
import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.StickerColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import research.ResearchIO
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** 极简 RGBA 渲染（纯 JVM），用于用「正式采样代码」复现录屏里的误判形态。 */
class SynthImage(val w: Int, val h: Int) {
    val rgba = ByteArray(w * h * 4)
    fun fillRect(x0: Int, y0: Int, x1: Int, y1: Int, r: Int, g: Int, b: Int, rng: Random? = null, noise: Int = 0) {
        for (y in max(0, y0) until min(h, y1)) for (x in max(0, x0) until min(w, x1)) {
            val n = if (rng != null && noise > 0) rng.nextInt(-noise, noise + 1) else 0
            val i = (y * w + x) * 4
            rgba[i] = (r + n).coerceIn(0, 255).toByte()
            rgba[i + 1] = (g + n).coerceIn(0, 255).toByte()
            rgba[i + 2] = (b + n).coerceIn(0, 255).toByte()
            rgba[i + 3] = 255.toByte()
        }
    }
}

object SynthCube {
    val rgb = mapOf(
        StickerColor.W to intArrayOf(238, 238, 232), StickerColor.Y to intArrayOf(240, 214, 40),
        StickerColor.R to intArrayOf(200, 36, 40), StickerColor.O to intArrayOf(238, 112, 30),
        StickerColor.G to intArrayOf(30, 170, 70), StickerColor.B to intArrayOf(24, 88, 200)
    )
    val wall = intArrayOf(226, 222, 214)

    /** 画一面 3×3：faceRect 为「正面」像素矩形；sideStrip>0 时其下方再画一条侧面（3 个贴纸，颜色 sideColors）。 */
    fun render(
        w: Int, h: Int, faceRect: NormRect, colors: List<StickerColor>, sideStripH: Int = 0,
        sideColors: List<StickerColor> = listOf(StickerColor.B, StickerColor.W, StickerColor.R), seed: Int = 1
    ): SynthImage {
        val rng = Random(seed)
        val img = SynthImage(w, h)
        img.fillRect(0, 0, w, h, wall[0], wall[1], wall[2], rng, 3)
        val x0 = faceRect.left.toInt(); val y0 = faceRect.top.toInt()
        val fw = faceRect.width.toInt(); val fh = faceRect.height.toInt()
        img.fillRect(x0 - 5, y0 - 5, x0 + fw + 5, y0 + fh + 5 + sideStripH, 12, 12, 14, rng, 2) // 黑色塑料本体
        val cw = fw / 3; val ch = fh / 3; val gap = 4
        for (r in 0 until 3) for (c in 0 until 3) {
            val col = rgb[colors[r * 3 + c]]!!
            img.fillRect(x0 + c * cw + gap, y0 + r * ch + gap, x0 + (c + 1) * cw - gap, y0 + (r + 1) * ch - gap, col[0], col[1], col[2], rng, 3)
        }
        if (sideStripH > 0) {
            for (c in 0 until 3) {
                val col = rgb[sideColors[c]]!!
                img.fillRect(x0 + c * cw + gap, y0 + fh + 2, x0 + (c + 1) * cw - gap, y0 + fh + sideStripH - 2, col[0], col[1], col[2], rng, 3)
            }
        }
        return img
    }
}

/**
 * P0-R：局部采色区域复现。用**正式**的 buildCellBasesFromUprightBox + CellPixelSampler + classifyFaceWithLiveCenter，
 * 把「框偏移 / 框包含侧面(轮廓框)」喂进去，复现录屏 10s(右列→白) 与 14~18s(底行→蓝白红) 的误判形态。
 */
class P0SamplingRegionReproTest {

    private val W = 480
    private val H = 640
    private val faceRect = NormRect(150f, 220f, 300f, 370f) // 150px 正面，cell=50px
    private val cell = 50f

    private fun classify(img: SynthImage, box: NormRect, truthFace: List<StickerColor>): Pair<List<StickerColor?>, Double> {
        val spec = LetterboxSpec.create(W, H, 0)
        val bases = ViewToImageMapper.buildCellBasesFromUprightBox(PuzzleId.CUBE_3X3, Face.F, box, spec, 0.12f)
        val samples = MutableList<CellSampleResult?>(9) { null }
        var contamination = 0.0
        for (b in bases) {
            if (b == null) continue
            val res = CellPixelSampler.sampleFromRgbaArray(img.rgba, W, H, W * 4, 4, b.cx, b.cy, b.ux, b.uy, b.vx, b.vy, b.excludeCenterLogo)
            samples[b.row * 3 + b.col] = res
            // 污染度：采样窗口中心点是否落在真实该格颜色上（用 Lab 距离近似）
        }
        val cols = LabColorResolver.classifyFaceWithLiveCenter(
            PuzzleId.CUBE_3X3, Face.F, samples, ColorScience.stickerlessReferenceLabPalette(), 0.0, 0.0
        )
        return cols to contamination
    }

    private fun errors(pred: List<StickerColor?>, truth: List<StickerColor>): List<Int> =
        pred.indices.filter { pred[it] != truth[it] }

    private fun boxShift(dxCells: Float, dyCells: Float, grow: Float = 0f) = NormRect(
        faceRect.left + dxCells * cell, faceRect.top + dyCells * cell,
        faceRect.right + dxCells * cell, faceRect.bottom + dyCells * cell + grow
    )

    @Test
    fun reproduceRecordedMisclassificationShapes() {
        // 录屏 10s：绿色面（第 5/6 面·左），框向右滞后 → 右列采到白墙
        val green = List(9) { StickerColor.G }
        val yellow = List(9) { StickerColor.Y }
        val sb = StringBuilder("case,box,wrong_cells(idx row-major 0..8),predicted\n")

        val imgG = SynthCube.render(W, H, faceRect, green, sideStripH = 0)
        // 1) 未透视压缩的正面(150×150) + 下方 44px 侧面条：总轮廓 150×194，cropToAspect(1:1) 会裁掉上下各 22px
        val imgYTall = SynthCube.render(W, H, faceRect, yellow, sideStripH = 44)
        // 2) 录屏 14.6s 实测比例(face 73×46, box 83×76)：倾斜透视压缩后正面 150×95 + 下方露出侧面 55px → 总轮廓恰为 150×150 正方形
        val tiltedFace = NormRect(faceRect.left, faceRect.top, faceRect.right, faceRect.top + 95f)
        val imgYTilted = SynthCube.render(W, H, tiltedFace, yellow, sideStripH = 55)

        data class Case(val name: String, val img: SynthImage, val truth: List<StickerColor>, val box: NormRect)

        val cases = listOf(
            Case("green/ideal", imgG, green, faceRect),
            Case("green/lag_dx=+0.15cell", imgG, green, boxShift(0.15f, 0f)),
            Case("green/lag_dx=+0.30cell", imgG, green, boxShift(0.30f, 0f)),
            Case("green/lag_dx=+0.50cell(12%内缩保护内)", imgG, green, boxShift(0.50f, 0f)),
            Case("green/lag_dx=+0.75cell(越过内缩边界)", imgG, green, boxShift(0.75f, 0f)),
            Case("green/lag_dx=+1.40cell(10.2s实测)", imgG, green, boxShift(1.40f, 0f)),
            Case("yellow/ideal(仅正面)", imgYTall, yellow, faceRect),
            Case("yellow/tall_silhouette(未压缩+44px被crop保护)", imgYTall, yellow, NormRect(faceRect.left, faceRect.top, faceRect.right, faceRect.bottom + 44f)),
            Case("yellow/tilted_foreshortened(14.6s实测比例150x95+55)", imgYTilted, yellow, faceRect),
            Case("yellow/lag_dx=+0.28w(19.2s实测)", imgYTall, yellow, boxShift(0.28f * 3f, 0f))
        )
        val results = HashMap<String, List<StickerColor?>>()
        for (c in cases) {
            val (pred, _) = classify(c.img, c.box, c.truth)
            val wrong = errors(pred, c.truth)
            results[c.name] = pred
            sb.append("${c.name},\"${"%.0f,%.0f,%.0f,%.0f".format(c.box.left, c.box.top, c.box.right, c.box.bottom)}\",\"${wrong.joinToString(" ")}\",\"${pred.joinToString("") { it?.code?.toString() ?: "-" }}\"\n")
        }
        ResearchIO.write("P0_sampling_repro_R1.csv", sb.toString())
        ResearchIO.log("P0 sampling repro\n$sb")

        assertEquals("ideal green must classify perfectly", 0, errors(results["green/ideal"]!!, green).size)
        assertEquals("ideal yellow must classify perfectly", 0, errors(results["yellow/ideal(仅正面)"]!!, yellow).size)
        // 12% 内缩的几何容忍边界约 0.74 格宽；超过后右列直接采到白墙（复现 10.2s & 19.2s）
        assertEquals("lag 0.75 cell corrupts right column to W", listOf(2, 5, 8), errors(results["green/lag_dx=+0.75cell(越过内缩边界)"]!!, green))
        assertEquals(StickerColor.W, results["green/lag_dx=+1.40cell(10.2s实测)"]!![2])
        assertEquals(StickerColor.W, results["yellow/lag_dx=+0.28w(19.2s实测)"]!![2])
        // 倾斜透视压缩后轮廓为 1:1 正方形，cropToAspect(1:1) 不裁切侧面条 → 底行直接误判为蓝/白/红（复现 14.6s）
        val tiltedPred = results["yellow/tilted_foreshortened(14.6s实测比例150x95+55)"]!!
        assertEquals("tilted foreshortened bottom row must sample side strip B/W/R", listOf(StickerColor.B, StickerColor.W, StickerColor.R), tiltedPred.subList(6, 9))
    }

    /**
     * 恢复策略候选：格线吸附(lattice snap)。在检测框附近搜索平移/缩放，使 4 条竖线+4 条横线落在深色缝隙(黑色塑料)上，
     * 且格心区域无深色。对墙面（无缝隙）得分≈0，可作为「内容合理性」闸门。——仅合成渲染验证，**未在真实帧上验证**。
     */
    @Test
    fun latticeSnapRecoversShiftedAndSilhouetteBoxesAndRejectsWall() {
        val yellow = List(9) { StickerColor.Y }
        val img = SynthCube.render(W, H, faceRect, yellow, sideStripH = 44)
        val wallOnly = SynthCube.render(W, H, NormRect(-400f, -400f, -250f, -250f), yellow)

        val sb = StringBuilder("case,start_box,refined_box,score_before,score_after,iou_to_truth_before,iou_to_truth_after\n")
        val starts = listOf(
            "shift_dx=+0.30cell" to boxShift(0.30f, 0f),
            "shift_dx=+0.75cell" to boxShift(0.75f, 0f),
            "shift_dx=+1.40cell" to boxShift(1.40f, 0f),
            "silhouette(+44px)" to NormRect(faceRect.left, faceRect.top, faceRect.right, faceRect.bottom + 44f),
            "silhouette+dx=0.3" to NormRect(faceRect.left + 15f, faceRect.top, faceRect.right + 15f, faceRect.bottom + 44f)
        )
        var recovered = 0
        for ((name, start) in starts) {
            val before = LatticeRefiner.score(img, start)
            val refined = LatticeRefiner.refine(img, start)
            val after = LatticeRefiner.score(img, refined)
            sb.append("$name,${fmt(start)},${fmt(refined)},${"%.3f".format(before)},${"%.3f".format(after)},${"%.2f".format(iou(start, faceRect))},${"%.2f".format(iou(refined, faceRect))}\n")
            if (iou(refined, faceRect) >= 0.8f) recovered++
        }
        val wallScore = LatticeRefiner.score(wallOnly, faceRect)
        val idealScore = LatticeRefiner.score(img, faceRect)
        sb.append("wall_only(ideal-position box),,,${"%.3f".format(wallScore)},,,\n")
        sb.append("real-face ideal box score,,,${"%.3f".format(idealScore)},,,\n")
        ResearchIO.write("P0_lattice_snap_R1.csv", sb.toString())
        ResearchIO.log("P0 lattice snap (synthetic only)\n$sb")
        assertTrue("wall score ($wallScore) must be far below real face ($idealScore)", wallScore < 0.4f * idealScore)
        assertTrue("snap should recover >=3 of ${starts.size} synthetic cases, got $recovered", recovered >= 3)
    }

    private fun fmt(r: NormRect) = "%.0f/%.0f/%.0f/%.0f".format(r.left, r.top, r.right, r.bottom)
}

/** 研究原型：格线吸附评分/搜索（纯 JVM，输入 RGBA upright 图）。 */
object LatticeRefiner {
    private fun dark(img: SynthImage, x: Int, y: Int): Boolean {
        if (x < 0 || y < 0 || x >= img.w || y >= img.h) return false
        val i = (y * img.w + x) * 4
        val r = img.rgba[i].toInt() and 255; val g = img.rgba[i + 1].toInt() and 255; val b = img.rgba[i + 2].toInt() and 255
        val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
        val lum = 0.299 * r + 0.587 * g + 0.114 * b
        return lum < 55 && (mx - mn) < 45 // 深色近中性 = 黑色塑料缝
    }

    /** 分数 = 缝线上深色占比 - 0.6*格心深色占比 ；墙面 ≈ 0。 */
    fun score(img: SynthImage, box: NormRect): Float {
        val cw = box.width / 3f; val ch = box.height / 3f
        var seamHit = 0; var seamN = 0
        for (k in 0..3) {
            val x = box.left + k * cw
            val y = box.top + k * ch
            var ty = box.top + 0.08f * box.height
            while (ty < box.bottom - 0.08f * box.height) { seamN++; if (darkNear(img, x, ty)) seamHit++; ty += 3f }
            var tx = box.left + 0.08f * box.width
            while (tx < box.right - 0.08f * box.width) { seamN++; if (darkNear(img, tx, y)) seamHit++; tx += 3f }
        }
        var coreHit = 0; var coreN = 0
        for (r in 0 until 3) for (c in 0 until 3) {
            val cx = box.left + (c + 0.5f) * cw; val cy = box.top + (r + 0.5f) * ch
            for (dy in -3..3) for (dx in -3..3) { coreN++; if (dark(img, (cx + dx * cw * 0.08f).toInt(), (cy + dy * ch * 0.08f).toInt())) coreHit++ }
        }
        val seam = seamHit.toFloat() / max(1, seamN)
        val core = coreHit.toFloat() / max(1, coreN)
        return seam - 0.6f * core
    }

    private fun darkNear(img: SynthImage, x: Float, y: Float): Boolean {
        for (d in -2..2) if (dark(img, x.toInt() + d, y.toInt()) || dark(img, x.toInt(), y.toInt() + d)) return true
        return false
    }

    fun refine(img: SynthImage, start: NormRect): NormRect {
        var best = start
        var bestScore = score(img, start)
        val cw = start.width / 3f; val ch = start.height / 3f
        val steps = 14
        for (si in listOf(0.80f, 0.85f, 0.90f, 0.95f, 1.0f, 1.05f, 1.10f, 1.15f)) {
            for (sj in listOf(0.80f, 0.85f, 0.90f, 0.95f, 1.0f, 1.05f, 1.10f, 1.15f)) {
                val w = start.width * si; val h = start.height * sj
                for (ix in -steps..steps) for (iy in -steps..steps) {
                    val cx = start.centerX + ix * cw * 0.1f
                    val cy = start.centerY + iy * ch * 0.1f
                    val cand = NormRect(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
                    val s = score(img, cand) - 0.01f * (abs(ix) + abs(iy)) / steps // 轻微偏好小位移
                    if (s > bestScore) { bestScore = s; best = cand }
                }
            }
        }
        return best
    }
}
