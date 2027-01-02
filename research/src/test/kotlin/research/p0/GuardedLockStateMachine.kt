package research.p0

import com.kube.magcube.camera.CubeDetectionResult
import com.kube.magcube.camera.DetectionLockState
import com.kube.magcube.camera.NormRect
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** 两个 NormRect 的 IoU。 */
fun iou(a: NormRect?, b: NormRect?): Float {
    if (a == null || b == null) return 0f
    val ix = max(0f, min(a.right, b.right) - max(a.left, b.left))
    val iy = max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
    val inter = ix * iy
    val uni = a.area + b.area - inter
    return if (uni <= 1e-6f) 0f else inter / uni
}

data class GuardedSnapshot(
    val state: DetectionLockState,
    val uprightBox: NormRect?,
    val viewBox: NormRect?,
    val confidence: Float,
    /** true = 本帧坐标来自「新鲜且一致」的检测；false = 滑行(coasting)/陈旧，禁止据此采色与「继续」。 */
    val boxFresh: Boolean,
    /** 是否允许「继续/自动连拍」：新鲜 + 框连续 N 帧基本静止（排除运动模糊与框拖尾）。 */
    val continueAllowed: Boolean,
    val coasting: Boolean
)

/**
 * 研究原型：对正式 CubeDetectionLockStateMachine 的「最小增量」改进候选（可移植，零 Android 依赖）。
 *
 * 相对正式实现的 6 处差异（均对应 P0 根因）：
 * 1. 单调时钟：调用方必须传入 SystemClock.elapsedRealtime()；时间回拨时主动清冷却/清历史，而不是卡住。
 * 2. 锁定态 **按 IoU 门控**：新检测与当前框 IoU<reacquireIou 时，不再用 EMA 慢慢「拖」过去——
 *    高置信(>=enter)则立即重捕获(snap)；低置信则当作丢失，不参与平滑。
 * 3. 速度自适应平滑：位移越大 alpha 越大（α∈[alphaMin, alphaMax]），降低跟手滞后。
 * 4. 丢失进入「滑行」(coasting)：保持框但 boxFresh=false，UI 降级(不采色/不可继续)，coastMs 后直接释放回 SEARCHING。
 * 5. continueAllowed：需 boxFresh 且最近 minStableHits 个连续检测两两 IoU>=stableIou，排除运动中/拖尾框被「继续」。
 * 6. 进入锁定需连续 N 帧检测 **互相一致**(IoU>=consistentIou)，而不只是 conf 连续。
 */
class GuardedLockStateMachine(
    private val enterConf: Float = 0.50f,
    private val exitConf: Float = 0.25f,
    private val requiredHits: Int = 3,
    private val coastMs: Long = 280L,
    private val alphaMin: Float = 0.35f,
    private val alphaMax: Float = 0.85f,
    private val reacquireIou: Float = 0.30f,
    private val consistentIou: Float = 0.50f,
    private val stableIou: Float = 0.65f,
    private val minStableHits: Int = 2,
    private val continueMaxAgeMs: Long = 220L
) {
    private var state = DetectionLockState.SEARCHING
    private var hits = 0
    private var stableStreak = 0
    private var lastRaw: NormRect? = null
    private var smoothedUp: NormRect? = null
    private var smoothedView: NormRect? = null
    private var lastValidMs = -1L
    private var cooldownUntilMs = 0L
    private var lastNowMs = Long.MIN_VALUE

    fun resetToSearching(nowMs: Long, cooldownMs: Long = 0L) {
        state = DetectionLockState.SEARCHING
        hits = 0; stableStreak = 0; lastRaw = null
        smoothedUp = null; smoothedView = null; lastValidMs = -1L
        cooldownUntilMs = if (cooldownMs > 0) nowMs + cooldownMs else 0L
        if (lastNowMs == Long.MIN_VALUE || nowMs > lastNowMs) lastNowMs = nowMs
    }

    fun update(det: CubeDetectionResult?, viewBox: NormRect?, nowMs: Long): GuardedSnapshot {
        // 1. 时钟回拨保护
        if (lastNowMs != Long.MIN_VALUE && nowMs < lastNowMs) {
            val keepState = state
            resetToSearching(nowMs, 0L)
            if (keepState == DetectionLockState.LOCKED) hits = 0
        }
        lastNowMs = nowMs

        if (nowMs < cooldownUntilMs) {
            return GuardedSnapshot(DetectionLockState.SEARCHING, null, null, 0f, false, false, false)
        }

        val valid = det != null && viewBox != null && det.confidence >= exitConf
        var coasting = false

        when (state) {
            DetectionLockState.SEARCHING -> {
                if (det != null && viewBox != null && det.confidence >= enterConf) {
                    val prev = lastRaw
                    hits = if (prev == null || iou(prev, det.uprightBox) >= consistentIou) hits + 1 else 1
                    lastRaw = det.uprightBox
                    smoothedUp = det.uprightBox; smoothedView = viewBox
                    if (hits >= requiredHits) {
                        state = DetectionLockState.LOCKED
                        lastValidMs = nowMs; stableStreak = 0
                    }
                } else {
                    hits = 0; lastRaw = null; smoothedUp = null; smoothedView = null
                }
            }

            DetectionLockState.LOCKED -> {
                if (valid) {
                    val d = det!!
                    val cur = smoothedUp!!
                    val ov = iou(d.uprightBox, cur)
                    if (ov >= reacquireIou) {
                        val disp = hypot(
                            (d.uprightBox.centerX - cur.centerX).toDouble(),
                            (d.uprightBox.centerY - cur.centerY).toDouble()
                        ).toFloat() / max(1f, hypot(cur.width.toDouble(), cur.height.toDouble()).toFloat())
                        val alpha = (alphaMin + (alphaMax - alphaMin) * min(1f, disp * 4f)).coerceIn(alphaMin, alphaMax)
                        smoothedUp = lerp(cur, d.uprightBox, alpha)
                        smoothedView = lerp(smoothedView!!, viewBox!!, alpha)
                        lastValidMs = nowMs
                    } else if (d.confidence >= enterConf) {
                        // 立即重捕获：不再慢慢拖
                        smoothedUp = d.uprightBox; smoothedView = viewBox
                        lastValidMs = nowMs
                        stableStreak = 0
                    } else {
                        coasting = true // 低置信且远离当前框：当作丢失，不参与平滑
                    }
                    val lr = lastRaw
                    stableStreak = if (!coasting && lr != null && iou(lr, d.uprightBox) >= stableIou) stableStreak + 1
                    else if (!coasting) 0 else stableStreak
                    if (!coasting) lastRaw = d.uprightBox
                } else {
                    coasting = true
                }
                if (coasting) {
                    stableStreak = 0
                    if (lastValidMs >= 0 && nowMs - lastValidMs >= coastMs) {
                        resetToSearching(nowMs, 0L)
                    }
                }
            }
        }

        val locked = state == DetectionLockState.LOCKED
        val age = if (lastValidMs >= 0) nowMs - lastValidMs else Long.MAX_VALUE
        val fresh = locked && !coasting && age <= continueMaxAgeMs
        return GuardedSnapshot(
            state = state,
            uprightBox = if (locked) smoothedUp else null,
            viewBox = if (locked) smoothedView else null,
            confidence = det?.confidence ?: 0f,
            boxFresh = fresh,
            continueAllowed = fresh && stableStreak >= minStableHits,
            coasting = locked && coasting
        )
    }

    private fun lerp(a: NormRect, b: NormRect, t: Float) = NormRect(
        a.left + t * (b.left - a.left), a.top + t * (b.top - a.top),
        a.right + t * (b.right - a.right), a.bottom + t * (b.bottom - a.bottom)
    )
}
