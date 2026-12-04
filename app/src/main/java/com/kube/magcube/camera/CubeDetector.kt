package com.kube.magcube.camera

import android.content.Context
import com.kube.magcube.core.model.StickerColor
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 归一化或像素矩形（纯 JVM 可单测，不依赖 android.graphics.RectF）。
 */
data class NormRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
    val area: Float get() = width * height

    /**
     * 按目标宽高比（cols/rows）以检测框中心居中裁切：
     * - 正方形面（targetAspect ≈ 1）：强制取 side = min(width, height) 对齐成严格正方形，
     *   彻底消除手指扶住魔方下沿把框拉长导致底行整排采样漂移出方块。
     * - 长方体侧面：按当前面真实宽高比居中内切。
     */
    fun cropToAspect(targetAspect: Float): NormRect {
        val w = width
        val h = height
        if (w <= 1e-4f || h <= 1e-4f) return this
        val safeAspect = targetAspect.coerceIn(0.25f, 4.0f)
        val curAspect = w / h
        val newW: Float
        val newH: Float
        if (curAspect > safeAspect) {
            newH = h
            newW = h * safeAspect
        } else {
            newW = w
            newH = w / safeAspect
        }
        val cx = centerX
        val cy = centerY
        return NormRect(
            left = cx - newW * 0.5f,
            top = cy - newH * 0.5f,
            right = cx + newW * 0.5f,
            bottom = cy + newH * 0.5f
        )
    }

    /**
     * 按比例向内收缩（默认 12% 避开魔方黑框边沿、手指与底边暗影）。
     */
    fun insetByFraction(fraction: Float): NormRect {
        val f = fraction.coerceIn(0f, 0.35f)
        val dx = width * f
        val dy = height * f
        return NormRect(
            left = left + dx,
            top = top + dy,
            right = (right - dx).coerceAtLeast(left + dx + 1e-4f),
            bottom = (bottom - dy).coerceAtLeast(top + dy + 1e-4f)
        )
    }
}

/**
 * 320×320 Letterbox 等比缩放几何参数（支持正逆坐标映射与 CameraX 0/90/180/270 摆正）。
 */
data class LetterboxSpec(
    val inputSize: Int,
    val rawWidth: Int,
    val rawHeight: Int,
    val rotationDegrees: Int,
    val uprightWidth: Int,
    val uprightHeight: Int,
    val scale: Float,
    val padX: Float,
    val padY: Float,
    val scaledWidth: Float,
    val scaledHeight: Float
) {
    /**
     * 正向映射：摆正后图像像素坐标 (ux, uy) -> Letterbox 像素坐标 (lx, ly)。
     */
    fun uprightToLetterbox(ux: Float, uy: Float): Pair<Float, Float> =
        (ux * scale + padX) to (uy * scale + padY)

    /**
     * 逆向映射：Letterbox 像素坐标 (lx, ly) -> 摆正后图像像素坐标 (ux, uy)。
     */
    fun letterboxToUpright(lx: Float, ly: Float): Pair<Float, Float> =
        ((lx - padX) / scale) to ((ly - padY) / scale)

    /**
     * 将 Letterbox 归一化框 [cx, cy, w, h] 逆映射回摆正后图像像素坐标框 NormRect。
     */
    fun letterboxNormBoxToUprightPx(cx: Float, cy: Float, w: Float, h: Float): NormRect {
        val ux = (cx * inputSize - padX) / scale
        val uy = (cy * inputSize - padY) / scale
        val uw = (w * inputSize) / scale
        val uh = (h * inputSize) / scale
        val halfW = uw * 0.5f
        val halfH = uh * 0.5f
        return NormRect(
            left = (ux - halfW).coerceIn(0f, uprightWidth.toFloat()),
            top = (uy - halfH).coerceIn(0f, uprightHeight.toFloat()),
            right = (ux + halfW).coerceIn(0f, uprightWidth.toFloat()),
            bottom = (uy + halfH).coerceIn(0f, uprightHeight.toFloat())
        )
    }

    /**
     * 将摆正后图像像素坐标框映射至 PreviewView (ScaleType.FILL_CENTER) 屏幕坐标系。
     */
    fun uprightPxRectToView(rect: NormRect, viewWidth: Float, viewHeight: Float): NormRect {
        if (viewWidth <= 1f || viewHeight <= 1f || uprightWidth <= 0 || uprightHeight <= 0) {
            return NormRect(0f, 0f, 0f, 0f)
        }
        val viewScale = max(viewWidth / uprightWidth.toFloat(), viewHeight / uprightHeight.toFloat())
        val offX = (viewWidth - uprightWidth * viewScale) * 0.5f
        val offY = (viewHeight - uprightHeight * viewScale) * 0.5f
        return NormRect(
            left = rect.left * viewScale + offX,
            top = rect.top * viewScale + offY,
            right = rect.right * viewScale + offX,
            bottom = rect.bottom * viewScale + offY
        )
    }

    /**
     * 摆正后像素坐标 (ux, uy) -> 原始未旋转 CameraX RGBA 帧坐标 (ix, iy)。
     */
    fun uprightToRaw(ux: Float, uy: Float): Pair<Float, Float> = when (rotationDegrees) {
        90 -> uy to (rawHeight - 1f - ux)
        180 -> (rawWidth - 1f - ux) to (rawHeight - 1f - uy)
        270 -> (rawWidth - 1f - uy) to ux
        else -> ux to uy
    }

    companion object {
        const val DEFAULT_INPUT_SIZE = 320
        const val PAD_VALUE_NORM = 114f / 255f

        fun create(
            rawWidth: Int,
            rawHeight: Int,
            rotationDegrees: Int,
            inputSize: Int = DEFAULT_INPUT_SIZE
        ): LetterboxSpec {
            val rot = ((rotationDegrees % 360) + 360) % 360
            val rotated = (rot == 90 || rot == 270)
            val upW = if (rotated) rawHeight else rawWidth
            val upH = if (rotated) rawWidth else rawHeight
            val safeW = max(1, upW)
            val safeH = max(1, upH)
            val scale = min(inputSize.toFloat() / safeW, inputSize.toFloat() / safeH)
            val scaledW = safeW * scale
            val scaledH = safeH * scale
            val padX = (inputSize - scaledW) * 0.5f
            val padY = (inputSize - scaledH) * 0.5f
            return LetterboxSpec(
                inputSize = inputSize,
                rawWidth = rawWidth,
                rawHeight = rawHeight,
                rotationDegrees = rot,
                uprightWidth = safeW,
                uprightHeight = safeH,
                scale = scale,
                padX = padX,
                padY = padY,
                scaledWidth = scaledW,
                scaledHeight = scaledH
            )
        }
    }
}

/**
 * 单帧 TFLite 原始检测候选结果。
 */
data class CubeDetectionResult(
    val uprightBox: NormRect,
    val confidence: Float,
    val aspectRatio: Float,
    val areaFraction: Float
)

/**
 * 检测引擎锁定状态：
 * - SEARCHING：青色待机态，隐藏「继续 ↻」按钮
 * - LOCKED：亮橙识别锁定态，3D 实时涂色并弹出「继续 ↻」按钮
 */
enum class DetectionLockState {
    SEARCHING,
    LOCKED
}

data class DetectionLockSnapshot(
    val state: DetectionLockState,
    val smoothedViewBox: NormRect?,
    val smoothedUprightBox: NormRect?,
    val confidence: Float,
    val hitStreak: Int
)

/**
 * 纯 JVM 可单测的 TFLite 前后处理逻辑（零 Android 运行时依赖）：
 * - 输入：[1, 320, 320, 3] float32 NHWC, RGB [0..1], Letterbox 灰边 114/255
 * - 输出：[1, 2100, 5] float32 (绝不是 1×5×2100)，每行 [cx, cy, w, h, conf]
 * - 几何过滤：宽高比 [0.45, 2.2] 且面积占比 >= 3%
 */
object CubeDetectorMath {

    const val INPUT_SIZE = 320
    const val NUM_CANDIDATES = 2100
    const val STRIDE_VALUES = 5
    const val MIN_ASPECT_RATIO = 0.45f
    const val MAX_ASPECT_RATIO = 2.2f
    const val MIN_AREA_FRACTION = 0.03f

    /**
     * 将 CameraX RGBA_8888 ByteBuffer 一步完成：按 rotationDegrees 摆正 + 等比 Letterbox 缩放 +
     * 短边对称填充 114/255 + 归一化 [0..1] 写入预分配 float32 NHWC 缓冲区（零 Bitmap 分配）。
     */
    fun fillLetterboxInputBuffer(
        rgbaBuffer: ByteBuffer,
        rowStride: Int,
        pixelStride: Int,
        spec: LetterboxSpec,
        outInputBuffer: ByteBuffer
    ) {
        outInputBuffer.rewind()
        val size = spec.inputSize
        val padVal = LetterboxSpec.PAD_VALUE_NORM
        val minX = spec.padX
        val maxX = spec.padX + spec.scaledWidth
        val minY = spec.padY
        val maxY = spec.padY + spec.scaledHeight
        val rawW = spec.rawWidth
        val rawH = spec.rawHeight
        val cap = rgbaBuffer.capacity()
        val inv255 = 1f / 255f

        for (ly in 0 until size) {
            val lyCenter = ly + 0.5f
            val inY = lyCenter >= minY && lyCenter < maxY
            val uy = if (inY) ((lyCenter - spec.padY) / spec.scale - 0.5f).coerceIn(0f, (spec.uprightHeight - 1).toFloat()) else 0f

            for (lx in 0 until size) {
                val lxCenter = lx + 0.5f
                if (!inY || lxCenter < minX || lxCenter >= maxX) {
                    outInputBuffer.putFloat(padVal)
                    outInputBuffer.putFloat(padVal)
                    outInputBuffer.putFloat(padVal)
                    continue
                }
                val ux = ((lxCenter - spec.padX) / spec.scale - 0.5f).coerceIn(0f, (spec.uprightWidth - 1).toFloat())
                val (ixF, iyF) = spec.uprightToRaw(ux, uy)
                val ix = ixF.roundToInt().coerceIn(0, rawW - 1)
                val iy = iyF.roundToInt().coerceIn(0, rawH - 1)
                val idx = iy * rowStride + ix * pixelStride
                if (idx >= 0 && idx + 2 < cap) {
                    val r = (rgbaBuffer.get(idx).toInt() and 0xFF) * inv255
                    val g = (rgbaBuffer.get(idx + 1).toInt() and 0xFF) * inv255
                    val b = (rgbaBuffer.get(idx + 2).toInt() and 0xFF) * inv255
                    outInputBuffer.putFloat(r)
                    outInputBuffer.putFloat(g)
                    outInputBuffer.putFloat(b)
                } else {
                    outInputBuffer.putFloat(padVal)
                    outInputBuffer.putFloat(padVal)
                    outInputBuffer.putFloat(padVal)
                }
            }
        }
        outInputBuffer.rewind()
    }

    /**
     * 解析精确 `[1, 2100, 5]` 输出张量（行主序 `output[0][i] = [cx, cy, w, h, conf]`）。
     * 取满足宽高比 [0.45, 2.2] 且面积 >= 画面 3% 的候选中 `conf` 最高者。
     */
    fun parseBestDetection(
        candidates: Array<FloatArray>,
        spec: LetterboxSpec,
        minConfidence: Float = 0.05f
    ): CubeDetectionResult? {
        val frameArea = (spec.uprightWidth.toFloat() * spec.uprightHeight.toFloat()).coerceAtLeast(1f)
        var best: CubeDetectionResult? = null
        var bestConf = minConfidence

        val count = min(candidates.size, NUM_CANDIDATES)
        for (i in 0 until count) {
            val row = candidates[i]
            if (row.size < STRIDE_VALUES) continue
            val conf = row[4]
            if (!conf.isFinite() || conf < bestConf) continue

            val cx = row[0]
            val cy = row[1]
            val w = row[2]
            val h = row[3]
            if (!cx.isFinite() || !cy.isFinite() || !w.isFinite() || !h.isFinite()) continue
            if (w <= 0f || h <= 0f) continue

            val uprightBox = spec.letterboxNormBoxToUprightPx(cx, cy, w, h)
            val bw = uprightBox.width
            val bh = uprightBox.height
            if (bw <= 1f || bh <= 1f) continue

            val aspect = bw / bh
            if (aspect < MIN_ASPECT_RATIO || aspect > MAX_ASPECT_RATIO) continue

            val areaFrac = (bw * bh) / frameArea
            if (areaFrac < MIN_AREA_FRACTION) continue

            bestConf = conf
            best = CubeDetectionResult(
                uprightBox = uprightBox,
                confidence = conf,
                aspectRatio = aspect,
                areaFraction = areaFrac
            )
        }
        return best
    }
}

/**
 * 迟滞双阈值 + 连续 3 帧确认 + 650ms 失锁防抖 + EMA (alpha=0.35) 坐标平滑状态机。
 */
class CubeDetectionLockStateMachine(
    val enterConfThreshold: Float = 0.50f,
    val exitConfThreshold: Float = 0.25f,
    val requiredConsecutiveHits: Int = 3,
    val exitHoldMs: Long = 650L,
    val emaAlpha: Float = 0.35f
) {
    private var lockState: DetectionLockState = DetectionLockState.SEARCHING
    private var consecutiveHits: Int = 0
    private var lowConfSinceMs: Long = -1L
    private var cooldownUntilMs: Long = 0L

    private var smoothedUpright: NormRect? = null
    private var smoothedView: NormRect? = null

    val currentState: DetectionLockState get() = lockState

    /**
     * 重置回青色待机态（例如点击「继续 ↻」翻面后或重置草稿后调用）。
     * cooldownMs 内强制保持青色待机，杜绝翻面动画期间抢先误锁。
     */
    fun resetToSearching(nowMs: Long = 0L, cooldownMs: Long = 0L) {
        lockState = DetectionLockState.SEARCHING
        consecutiveHits = 0
        lowConfSinceMs = -1L
        smoothedUpright = null
        smoothedView = null
        cooldownUntilMs = if (cooldownMs > 0L) nowMs + cooldownMs else 0L
    }

    fun update(
        detection: CubeDetectionResult?,
        viewBox: NormRect?,
        nowMs: Long
    ): DetectionLockSnapshot {
        // 翻面冷却窗口内强制保持青色待机态
        if (nowMs < cooldownUntilMs) {
            lockState = DetectionLockState.SEARCHING
            consecutiveHits = 0
            lowConfSinceMs = -1L
            smoothedUpright = null
            smoothedView = null
            return DetectionLockSnapshot(
                state = DetectionLockState.SEARCHING,
                smoothedViewBox = null,
                smoothedUprightBox = null,
                confidence = 0f,
                hitStreak = 0
            )
        }

        val conf = detection?.confidence ?: 0f

        when (lockState) {
            DetectionLockState.SEARCHING -> {
                if (detection != null && conf >= enterConfThreshold && viewBox != null) {
                    consecutiveHits++
                    updateEma(detection.uprightBox, viewBox)
                    if (consecutiveHits >= requiredConsecutiveHits) {
                        lockState = DetectionLockState.LOCKED
                        lowConfSinceMs = -1L
                    }
                } else {
                    consecutiveHits = 0
                    smoothedUpright = null
                    smoothedView = null
                }
            }

            DetectionLockState.LOCKED -> {
                if (detection != null && conf >= exitConfThreshold && viewBox != null) {
                    // 维持锁定，清除失锁计时，平滑跟手更新吸框坐标
                    lowConfSinceMs = -1L
                    updateEma(detection.uprightBox, viewBox)
                } else {
                    // 低于 0.35 迟滞退出阈值，持续 >= 300ms 才退出锁定态
                    if (lowConfSinceMs < 0L) {
                        lowConfSinceMs = nowMs
                    } else if (nowMs - lowConfSinceMs >= exitHoldMs) {
                        lockState = DetectionLockState.SEARCHING
                        consecutiveHits = 0
                        lowConfSinceMs = -1L
                        smoothedUpright = null
                        smoothedView = null
                    }
                }
            }
        }

        return DetectionLockSnapshot(
            state = lockState,
            smoothedViewBox = if (lockState == DetectionLockState.LOCKED) smoothedView else null,
            smoothedUprightBox = if (lockState == DetectionLockState.LOCKED) smoothedUpright else null,
            confidence = conf,
            hitStreak = consecutiveHits
        )
    }

    private fun updateEma(rawUpright: NormRect, rawView: NormRect) {
        val prevUp = smoothedUpright
        val prevVw = smoothedView
        if (prevUp == null || prevVw == null) {
            smoothedUpright = rawUpright
            smoothedView = rawView
        } else {
            val a = emaAlpha
            smoothedUpright = NormRect(
                left = prevUp.left + a * (rawUpright.left - prevUp.left),
                top = prevUp.top + a * (rawUpright.top - prevUp.top),
                right = prevUp.right + a * (rawUpright.right - prevUp.right),
                bottom = prevUp.bottom + a * (rawUpright.bottom - prevUp.bottom)
            )
            smoothedView = NormRect(
                left = prevVw.left + a * (rawView.left - prevVw.left),
                top = prevVw.top + a * (rawView.top - prevVw.top),
                right = prevVw.right + a * (rawView.right - prevVw.right),
                bottom = prevVw.bottom + a * (rawView.bottom - prevVw.bottom)
            )
        }
    }
}

/**
 * 4 帧滑动窗口众数滤波器（用于识别锁定态 3D 魔方实时涂色，彻底杜绝单格色块闪烁）。
 */
class RollingModeColorFilter(
    private val windowSize: Int = 4
) {
    private var cellCount: Int = 0
    private var history: Array<ArrayDeque<StickerColor>> = emptyArray()

    fun reset() {
        cellCount = 0
        history = emptyArray()
    }

    fun pushFrame(colors: List<StickerColor?>): List<StickerColor?> {
        if (colors.size != cellCount) {
            cellCount = colors.size
            history = Array(cellCount) { ArrayDeque<StickerColor>(windowSize) }
        }
        val out = ArrayList<StickerColor?>(cellCount)
        val counts = IntArray(StickerColor.entries.size)
        for (i in 0 until cellCount) {
            val col = colors[i]
            val q = history[i]
            if (col == null) {
                q.clear()
                out.add(null)
                continue
            }
            if (q.size >= windowSize) q.removeFirst()
            q.addLast(col)

            counts.fill(0)
            var bestColor = col
            var bestCnt = 0
            // 从新到旧统计众数，平票时优先最新帧
            for (k in q.indices.reversed()) {
                val c = q[k]
                val n = ++counts[c.ordinal]
                if (n > bestCnt) {
                    bestCnt = n
                    bestColor = c
                }
            }
            out.add(bestColor)
        }
        return out
    }
}

/**
 * 端侧 TensorFlow Lite 魔方检测器：
 * - 从 assets/cube_detector.tflite 零拷贝 MappedByteBuffer 加载
 * - CPU 4 线程 + XNNPACK 加速（不强绑易崩溃的 GPU Delegate）
 * - 输入：[1, 320, 320, 3] float32 NHWC
 * - 输出：[1, 2100, 5] float32 (1×N×5)
 */
class CubeDetector(context: Context) : AutoCloseable {

    private val lock = Any()
    private var interpreter: Interpreter? = null
    private var closed = false

    // 预分配可复用推理缓冲区，零每帧堆分配
    private val inputBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(CubeDetectorMath.INPUT_SIZE * CubeDetectorMath.INPUT_SIZE * 3 * 4)
            .order(ByteOrder.nativeOrder())

    private val outputBuffer: Array<Array<FloatArray>> =
        Array(1) { Array(CubeDetectorMath.NUM_CANDIDATES) { FloatArray(CubeDetectorMath.STRIDE_VALUES) } }

    init {
        val modelBuffer = loadModelFile(context, MODEL_ASSET_NAME)
        val options = Interpreter.Options().apply {
            numThreads = 4
            setUseXNNPACK(true)
        }
        interpreter = Interpreter(modelBuffer, options)
    }

    /**
     * 对单帧 CameraX RGBA_8888 图像执行摆正、Letterbox 预处理、TFLite 推理与逆映射。
     */
    fun detectFromRgbaBuffer(
        rgbaBuffer: ByteBuffer,
        imageWidth: Int,
        imageHeight: Int,
        rowStride: Int,
        pixelStride: Int,
        rotationDegrees: Int
    ): Pair<LetterboxSpec, CubeDetectionResult?> {
        val spec = LetterboxSpec.create(
            rawWidth = imageWidth,
            rawHeight = imageHeight,
            rotationDegrees = rotationDegrees,
            inputSize = CubeDetectorMath.INPUT_SIZE
        )

        synchronized(lock) {
            val tflite = interpreter
            if (closed || tflite == null) {
                return spec to null
            }

            CubeDetectorMath.fillLetterboxInputBuffer(
                rgbaBuffer = rgbaBuffer,
                rowStride = rowStride,
                pixelStride = pixelStride,
                spec = spec,
                outInputBuffer = inputBuffer
            )

            // 清空输出缓冲并执行前向推理
            tflite.run(inputBuffer, outputBuffer)

            val best = CubeDetectorMath.parseBestDetection(
                candidates = outputBuffer[0],
                spec = spec,
                minConfidence = 0.15f
            )
            return spec to best
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            try {
                interpreter?.close()
            } catch (_: Throwable) {
            } finally {
                interpreter = null
            }
        }
    }

    companion object {
        const val MODEL_ASSET_NAME = "cube_detector.tflite"

        private fun loadModelFile(context: Context, assetName: String): MappedByteBuffer {
            context.assets.openFd(assetName).use { afd ->
                FileInputStream(afd.fileDescriptor).use { fis ->
                    val channel = fis.channel
                    return channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
                }
            }
        }
    }
}
