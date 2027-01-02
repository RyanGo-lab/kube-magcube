package research.p0

import com.kube.magcube.camera.CubeDetectionLockStateMachine
import com.kube.magcube.camera.CubeDetectionResult
import com.kube.magcube.camera.DetectionLockState
import com.kube.magcube.camera.NormRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import research.ResearchIO
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * P0-S：扫描锁定状态机「逐帧回放」诊断。
 *
 * 世界模型（**假设，需真机录屏校准**，参数全部显式）：
 * - upright 帧 480×640，魔方面真值为边长 face 的正方形（默认 150px）轨迹；
 * - 检测器：框=真值(落后 latencyFrames 帧, 含抖动)与画面的交集(部分出框时 YOLO 框被裁到画面内)，
 *   置信度随「可见面积占比」单调下降；可见<25% 则漏检；
 * - 采样帧率 fps（默认 12，慢机 6）。
 * 对比对象：正式 [CubeDetectionLockStateMachine]（参数同 CameraScanPane）vs 研究原型 [GuardedLockStateMachine]。
 *
 * 指标：
 * - ghostFrames：状态 LOCKED 且用于采色/UI 的框与真值 IoU<0.5（含真值为空）的帧数 —— 录屏 10.2s/10.6s 的「框锁在空墙上」；
 * - badContinue：允许「继续」且 IoU<0.6 的帧数（此时会把墙/手的颜色写进该面）；
 * - meanIouLocked：锁定期间平均 IoU；lockDelay：真值稳定后到 IoU>=0.6 锁定的帧数。
 */
class P0LockReplayTest {

    private val frameW = 480f
    private val frameH = 640f
    private val face = 150f

    private data class Truth(val rect: NormRect?)

    private class Detector(val rng: Random, val latency: Int, val jitterPx: Float) {
        fun detect(hist: List<Truth>, k: Int): CubeDetectionResult? {
            val t = hist.getOrNull(k - latency)?.rect ?: return null
            val vl = max(0f, t.left); val vt = max(0f, t.top)
            val vr = min(480f, t.right); val vb = min(640f, t.bottom)
            if (vr <= vl || vb <= vt) return null
            val vis = ((vr - vl) * (vb - vt)) / (t.width * t.height)
            if (vis < 0.25f) return null
            val conf = (0.22f + 0.72f * vis * vis).coerceIn(0f, 0.95f) + (rng.nextFloat() - 0.5f) * 0.06f
            fun j() = (rng.nextFloat() - 0.5f) * 2f * jitterPx
            val box = NormRect(vl + j(), vt + j(), vr + j(), vb + j())
            return CubeDetectionResult(box, conf.coerceIn(0f, 1f), box.width / max(1f, box.height), box.area / (480f * 640f))
        }
    }

    data class Metrics(
        val name: String, val machine: String, val fps: Int,
        val ghostFrames: Int, val badContinue: Int, val meanIouLocked: Float,
        val lockDelayFrames: Int, val totalFrames: Int
    )

    private fun scenarioExit(): List<Truth> = buildList {
        repeat(20) { add(Truth(NormRect(165f, 245f, 315f, 395f))) } // 稳定在中间
        var x = 165f
        repeat(45) { x -= 38f; add(Truth(NormRect(x, 245f, x + face, 395f))) } // 快速向左移出
    }

    private fun scenarioEnter(): List<Truth> = buildList {
        repeat(15) { add(Truth(null)) }
        var x = -face - 10f
        while (x < 165f) { x += 38f; add(Truth(NormRect(min(x, 165f), 245f, min(x, 165f) + face, 395f))) }
        repeat(25) { add(Truth(NormRect(165f, 245f, 315f, 395f))) }
    }

    private fun scenarioSweep(): List<Truth> = buildList {
        for (i in 0 until 90) { // 手持晃动 ±90px @ 1.2Hz(12fps)
            val dx = (90 * sin(2 * PI * 1.2 * i / 12.0)).toFloat()
            add(Truth(NormRect(165f + dx, 245f, 315f + dx, 395f)))
        }
    }

    private fun scenarioRelock(): List<Truth> = buildList { // 魔方先在 A 位置，换手瞬间出现在 B 位置（IoU=0）
        repeat(25) { add(Truth(NormRect(40f, 100f, 190f, 250f))) }
        repeat(35) { add(Truth(NormRect(290f, 380f, 440f, 530f))) }
    }

    private interface Machine {
        fun step(det: CubeDetectionResult?, viewBox: NormRect?, nowMs: Long): Triple<Boolean, NormRect?, Boolean> // locked, box, continueAllowed
    }

    private fun baseline() = object : Machine {
        val m = CubeDetectionLockStateMachine(0.50f, 0.25f, 3, 650L, 0.35f)
        override fun step(det: CubeDetectionResult?, viewBox: NormRect?, nowMs: Long): Triple<Boolean, NormRect?, Boolean> {
            val s = m.update(det, viewBox, nowMs)
            val locked = s.state == DetectionLockState.LOCKED
            return Triple(locked, s.smoothedUprightBox, locked) // 正式 UI: canContinue = isLocked
        }
    }

    private fun guarded() = object : Machine {
        val m = GuardedLockStateMachine()
        override fun step(det: CubeDetectionResult?, viewBox: NormRect?, nowMs: Long): Triple<Boolean, NormRect?, Boolean> {
            val s = m.update(det, viewBox, nowMs)
            val sampled = s.state == DetectionLockState.LOCKED && s.boxFresh // 滑行态不采色 => 视为「无有效框」
            return Triple(sampled, if (sampled) s.uprightBox else null, s.continueAllowed)
        }
    }

    private fun replay(name: String, truth: List<Truth>, fps: Int, latency: Int, machineName: String, machine: Machine, seed: Int = 5): Metrics {
        val rng = Random(seed)
        val det = Detector(rng, latency, 3f)
        val dtMs = 1000L / fps
        var ghost = 0; var bad = 0; var iouSum = 0f; var iouN = 0
        var firstStable = -1; var lockAt = -1
        for (k in truth.indices) {
            val now = 1_000_000L + k * dtMs
            val d = det.detect(truth, k)
            val (locked, box, cont) = machine.step(d, d?.uprightBox, now)
            val tr = truth[k].rect
            val o = if (locked) iou(box, tr) else 0f
            if (locked) { iouSum += o; iouN++ }
            if (locked && o < 0.5f) ghost++
            if (cont && o < 0.6f) bad++
            if (firstStable < 0 && tr != null && tr.left >= 0 && tr.right <= 480f && k >= 1 && truth[k - 1].rect == tr) firstStable = k
            if (lockAt < 0 && firstStable >= 0 && locked && o >= 0.6f) lockAt = k
        }
        return Metrics(name, machineName, fps, ghost, bad, if (iouN > 0) iouSum / iouN else 0f,
            if (firstStable >= 0 && lockAt >= 0) lockAt - firstStable else -1, truth.size)
    }

    @Test
    fun replayAllScenariosBaselineVsGuarded() {
        val scenarios = listOf(
            "exit(快速移出画面)" to scenarioExit(),
            "enter(快速移入画面)" to scenarioEnter(),
            "sweep(手持晃动)" to scenarioSweep(),
            "relock(换位置 IoU=0)" to scenarioRelock()
        )
        val all = ArrayList<Metrics>()
        for (fps in listOf(12, 6)) for ((n, t) in scenarios) {
            all += replay(n, t, fps, latency = 2, machineName = "baseline(v1.5.1)", machine = baseline())
            all += replay(n, t, fps, latency = 2, machineName = "guarded(proto)", machine = guarded())
        }
        val sb = StringBuilder("scenario,machine,fps,ghostFrames,badContinueFrames,meanIouWhileLocked,lockDelayFrames,totalFrames\n")
        for (m in all) sb.append("${m.name},${m.machine},${m.fps},${m.ghostFrames},${m.badContinue},${"%.3f".format(m.meanIouLocked)},${m.lockDelayFrames},${m.totalFrames}\n")
        ResearchIO.write("P0_lock_replay_R1.csv", sb.toString())
        ResearchIO.log("P0 lock replay\n$sb")

        // —— 断言 1：复现「幽灵锁」：基线在 exit 场景中存在 LOCKED 且框与真值脱节的帧（录屏 10.2~10.6s 现象）
        val bExit = all.first { it.name.startsWith("exit") && it.machine.startsWith("baseline") && it.fps == 12 }
        assertTrue("baseline should reproduce ghost-lock frames, got ${bExit.ghostFrames}", bExit.ghostFrames >= 3)
        // —— 断言 2：原型显著减少幽灵帧与误「继续」帧（总和）
        val gExit = all.first { it.name.startsWith("exit") && it.machine.startsWith("guarded") && it.fps == 12 }
        assertTrue("guarded ghost ${gExit.ghostFrames} should be < baseline ${bExit.ghostFrames}", gExit.ghostFrames < bExit.ghostFrames)
        val sumBadB = all.filter { it.machine.startsWith("baseline") }.sumOf { it.badContinue }
        val sumBadG = all.filter { it.machine.startsWith("guarded") }.sumOf { it.badContinue }
        assertTrue("guarded badContinue $sumBadG should be < baseline $sumBadB", sumBadG < sumBadB)
    }

    /** 解析验证：EMA 稳态滞后 = v(1-α)/α（帧·像素），α=0.35 时约 1.86 帧位移，叠加检测延迟。 */
    @Test
    fun emaSteadyStateLagMatchesTheory() {
        val alpha = 0.35f
        val v = 20f // px/frame
        var est = 0f; var truth = 0f
        repeat(300) { truth += v; est += alpha * (truth - est) }
        val lagPx = truth - est
        val theory = v * (1 - alpha) / alpha
        ResearchIO.log("EMA lag measured=${"%.2f".format(lagPx)}px theory=${"%.2f".format(theory)}px (=${"%.2f".format(theory / v)} frames)")
        assertEquals(theory.toDouble(), lagPx.toDouble(), 0.5)
    }

    /** 基线「拖拽漂移」：锁定后面对 IoU=0 的高置信新检测，需要多少帧才能让框与新位置 IoU>=0.6。 */
    @Test
    fun baselineDragTimeToReacquireFarDetection() {
        val m = CubeDetectionLockStateMachine(0.50f, 0.25f, 3, 650L, 0.35f)
        val a = NormRect(40f, 100f, 190f, 250f)
        val b = NormRect(290f, 380f, 440f, 530f)
        fun det(r: NormRect) = CubeDetectionResult(r, 0.9f, 1f, 0.1f)
        var t = 0L
        repeat(5) { m.update(det(a), a, t); t += 83 }
        var frames = 0
        var ghost = 0
        while (frames < 100) {
            val s = m.update(det(b), b, t); t += 83; frames++
            if (iou(s.smoothedUprightBox, b) >= 0.6f) break
            ghost++
        }
        ResearchIO.log("baseline frames to re-acquire far box (alpha=.35) = $frames (~${frames * 83} ms @12fps); intermediate frames = $ghost")
        assertTrue("baseline drags for many frames (>=5)", frames >= 5)
    }

    /**
     * 候选卡死机制复现（墙钟回拨）：正式 CameraScanPane 使用 System.currentTimeMillis() 驱动 cooldownUntilMs
     * 与节流阀 lastAnalyzeMs；若 NTP/时区微调导致系统墙钟回拨（例如回拨 60 秒），基线在冷却期内会长期卡死在 SEARCHING，
     * 而 GuardedLockStateMachine 检测时间回拨后立刻恢复。
     */
    @Test
    fun wallClockBackwardJumpStallsBaselineCooldownButGuardedRecovers() {
        val box = NormRect(165f, 245f, 315f, 395f)
        val det = CubeDetectionResult(box, 0.92f, 1f, 0.08f)

        val base = CubeDetectionLockStateMachine(0.50f, 0.25f, 3, 650L, 0.35f)
        val guard = GuardedLockStateMachine()

        val t0 = 1_700_000_000_000L
        base.resetToSearching(t0, cooldownMs = 500L)
        guard.resetToSearching(t0, cooldownMs = 500L)

        // 模拟墙钟回拨 60 秒（NTP 校时）
        val jumped = t0 - 60_000L
        var baseLockedAfterJump = false
        var guardLockedAfterJump = false
        for (i in 0 until 10) {
            val t = jumped + i * 83L
            if (base.update(det, box, t).state == DetectionLockState.LOCKED) baseLockedAfterJump = true
            if (guard.update(det, box, t).state == DetectionLockState.LOCKED) guardLockedAfterJump = true
        }
        ResearchIO.log("wall-clock -60s jump: baseline locked=$baseLockedAfterJump, guarded locked=$guardLockedAfterJump")
        assertEquals("baseline remains stuck in cooldown after -60s clock jump", false, baseLockedAfterJump)
        assertEquals("guarded recovers lock within 10 frames after clock jump", true, guardLockedAfterJump)
    }
}
