package research.p0

import com.kube.magcube.camera.CubeDetectorMath
import com.kube.magcube.camera.LetterboxSpec
import com.kube.magcube.camera.NormRect
import com.kube.magcube.camera.ViewToImageMapper
import org.junit.Assert.assertTrue
import org.junit.Test
import research.ResearchIO
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.random.Random

/**
 * P0-G：几何链路诊断（YOLO letterbox 逆变换 / 旋转摆正 / PreviewView FILL_CENTER 映射 / 预览与分析视野不一致的影响量级）。
 *
 * 目的：用「正式代码」做往返一致性检验，**排除或确认**坐标映射是否为静态根因。
 * 结论（见 research/docs/P0_ROOT_CAUSE_ZH.md）：静态映射自洽（误差 ≤ 1px）；
 * 只有当 Preview 与 ImageAnalysis 的视野（FOV/裁切）不一致时才会产生系统性偏移，
 * 而正式代码没有 ViewPort/UseCaseGroup 来保证一致 —— 这是「设备相关风险」，不是录屏里可见的偏移来源。
 */
class P0GeometryConsistencyTest {

    private val rotations = listOf(0, 90, 180, 270)
    private val rawSizes = listOf(640 to 480, 1280 to 720, 1600 to 1200, 480 to 640)
    private val views = listOf(341f to 300f, 1080f to 1200f, 720f to 1560f, 1200f to 800f)

    /** G1: upright -> view (LetterboxSpec) 再 view -> raw (ViewToImageMapper) 必须等于 upright -> raw (LetterboxSpec)。 */
    @Test
    fun g1_uprightViewRawRoundTripIsConsistentForAllRotations() {
        val rng = Random(11)
        var worst = 0.0
        var n = 0
        for ((rw, rh) in rawSizes) for (rot in rotations) for ((vw, vh) in views) {
            val spec = LetterboxSpec.create(rw, rh, rot)
            repeat(200) {
                val ux = rng.nextFloat() * (spec.uprightWidth - 1)
                val uy = rng.nextFloat() * (spec.uprightHeight - 1)
                val viewRect = spec.uprightPxRectToView(NormRect(ux, uy, ux, uy), vw, vh)
                val (ixA, iyA) = ViewToImageMapper.mapViewPointToImage(viewRect.left, viewRect.top, vw, vh, rw, rh, rot)
                val (ixB, iyB) = spec.uprightToRaw(ux, uy)
                val err = hypot((ixA - ixB).toDouble(), (iyA - iyB).toDouble())
                worst = max(worst, err)
                n++
            }
        }
        ResearchIO.log("G1 round-trip worst error = ${"%.3f".format(worst)} px over $n samples")
        assertTrue("static mapping must be self-consistent (<=1.5px), worst=$worst", worst <= 1.5)
    }

    /** G2: mapImagePointToView 与 mapViewPointToImage 互逆。 */
    @Test
    fun g2_imageViewInverse() {
        val rng = Random(12)
        var worst = 0.0
        for ((rw, rh) in rawSizes) for (rot in rotations) for ((vw, vh) in views) repeat(100) {
            val ix = rng.nextFloat() * (rw - 1)
            val iy = rng.nextFloat() * (rh - 1)
            val (vx, vy) = ViewToImageMapper.mapImagePointToView(ix, iy, vw, vh, rw, rh, rot)
            val (jx, jy) = ViewToImageMapper.mapViewPointToImage(vx, vy, vw, vh, rw, rh, rot)
            worst = max(worst, hypot((ix - jx).toDouble(), (iy - jy).toDouble()))
        }
        ResearchIO.log("G2 inverse worst error = ${"%.4f".format(worst)} px")
        assertTrue(worst < 1e-2)
    }

    /** G3: YOLO letterbox 归一化框 -> upright 像素框 逆变换，对所有旋转/尺寸往返。 */
    @Test
    fun g3_letterboxInverseRoundTrip() {
        val rng = Random(13)
        var worst = 0.0
        for ((rw, rh) in rawSizes) for (rot in rotations) {
            val spec = LetterboxSpec.create(rw, rh, rot)
            repeat(200) {
                // 在 upright 图内随机一个框
                val w = 30f + rng.nextFloat() * (spec.uprightWidth * 0.5f)
                val h = 30f + rng.nextFloat() * (spec.uprightHeight * 0.5f)
                val l = rng.nextFloat() * (spec.uprightWidth - w)
                val t = rng.nextFloat() * (spec.uprightHeight - h)
                val (lx0, ly0) = spec.uprightToLetterbox(l, t)
                val (lx1, ly1) = spec.uprightToLetterbox(l + w, t + h)
                val cx = (lx0 + lx1) / 2f / spec.inputSize
                val cy = (ly0 + ly1) / 2f / spec.inputSize
                val bw = (lx1 - lx0) / spec.inputSize
                val bh = (ly1 - ly0) / spec.inputSize
                val r = spec.letterboxNormBoxToUprightPx(cx, cy, bw, bh)
                worst = max(worst, max(abs(r.left - l), max(abs(r.top - t), max(abs(r.right - (l + w)), abs(r.bottom - (t + h))))).toDouble())
            }
        }
        ResearchIO.log("G3 letterbox inverse worst error = ${"%.4f".format(worst)} px")
        assertTrue(worst < 1e-2)
    }

    /**
     * G4（量化风险，非根因断言）：若 Preview 实际输出宽高比与 ImageAnalysis 不同（典型：Preview 16:9 / Analysis 4:3），
     * 且没有共用 ViewPort，则用分析帧坐标画在 PreviewView 上的框，相对 Preview 画面里真实魔方的垂直偏差。
     * 这里只做解析计算，写入 results/P0_aspect_mismatch_R1.csv。
     */
    @Test
    fun g4_quantifyPreviewAnalysisFovMismatch() {
        val viewW = 341f
        val viewH = 300f // 录屏取景区尺寸（dp≈px，来自抽帧）
        val sb = StringBuilder("analysis_aspect,preview_aspect,object_pos_in_view(y_frac_from_center),overlay_err_px,overlay_err_in_cells(cell=85px)\n")
        val pairs = listOf((4f / 3f) to (4f / 3f), (4f / 3f) to (16f / 9f), (16f / 9f) to (4f / 3f))
        for ((aA, aP) in pairs) {
            // 竖屏：upright 宽=1，高=aspect
            fun visibleFracH(aspect: Float): Float {
                // FILL_CENTER: 取 max(viewW/upW, viewH/upH)，upW=1,upH=aspect
                val s = max(viewW / 1f, viewH / aspect)
                return (viewH / s) / aspect // 视野覆盖 upright 高度的比例
            }
            val visA = visibleFracH(aA)
            val visP = visibleFracH(aP)
            for (yFrac in listOf(-0.3f, 0.0f, 0.3f)) { // 魔方在取景区内相对中心的纵向位置(占 viewH 的比例)
                // Preview 画面里物体实际像素位置 = yFrac*viewH（所见即所得）；
                // 叠加层按 Analysis 坐标映射：物体在 upright 高度中的归一化位置(相对中心) = yFrac*visP（物体真实在 Preview 视野中的位置）
                // 用 Analysis 视野换算回屏幕：y' = (yFrac*visP)/visA * viewH
                val drawn = yFrac * visP / visA * viewH
                val err = drawn - yFrac * viewH
                sb.append("%.3f,%.3f,%.2f,%.1f,%.2f\n".format(aA, aP, yFrac, err, err / 85f))
            }
        }
        ResearchIO.write("P0_aspect_mismatch_R1.csv", sb.toString())
        ResearchIO.log("G4 written P0_aspect_mismatch_R1.csv\n$sb")
    }

    /** G5: 输入数值范围自检 —— YOLO 输出按 0..1 归一化 letterbox 坐标解析；若模型输出改为像素值(0..320)，框会整体飞出图外并被 coerceIn 夹边。 */
    @Test
    fun g5_parseAssumesNormalizedOutput() {
        val spec = LetterboxSpec.create(640, 480, 90)
        val norm = arrayOf(floatArrayOf(0.5f, 0.5f, 0.3f, 0.3f, 0.9f))
        val okBox = CubeDetectorMath.parseBestDetection(norm, spec)
        val pixel = arrayOf(floatArrayOf(160f, 160f, 96f, 96f, 0.9f))
        val pxBox = CubeDetectorMath.parseBestDetection(pixel, spec)
        ResearchIO.log("G5 normalized -> $okBox ; pixel-scale -> ${pxBox?.uprightBox}")
        assertTrue(okBox != null)
        // 像素尺度输入会被夹到整幅图边缘 => 面积占比≈整帧(而非3%~30%)，在真机上表现为「巨大框」而不是小偏移
        assertTrue(pxBox == null || pxBox.areaFraction > 0.9f)
    }
}
