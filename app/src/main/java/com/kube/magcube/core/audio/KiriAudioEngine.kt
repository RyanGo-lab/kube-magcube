package com.kube.magcube.core.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.random.Random

enum class AudioMode(val id: String, val label: String) {
    TOY("toy", "潮玩咔哒"),
    MAGNET("magnet", "磁吸微动"),
    MUTE("mute", "静音");

    companion object {
        fun fromId(id: String?): AudioMode = entries.firstOrNull { it.id == id } ?: TOY
    }
}

/**
 * 100% 离线 PCM 波形声学合成器（1:1 复刻 kiri_real_2.html 的 Web Audio 声学配方）。
 * - 零外部音频资源文件，纯数学离线预合成 16-bit PCM 缓冲
 * - 支持：UI 点击咔哒、潮玩咔哒、磁吸微动、还原双音、静音
 * - 切后台调用 release() 彻底停止并释放 AudioTrack 资源，零驻留
 */
class KiriAudioEngine {

    @Volatile
    var mode: AudioMode = AudioMode.TOY

    private val sampleRate = 44100
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "KiriAudioThread").apply { isDaemon = true }
    }

    private val clickPcm: ShortArray by lazy { synthClick() }
    private val toyNormalPcm: ShortArray by lazy { synthTurn(isToy = true, isDouble = false, isPrime = false) }
    private val toyPrimePcm: ShortArray by lazy { synthTurn(isToy = true, isDouble = false, isPrime = true) }
    private val toyDoublePcm: ShortArray by lazy { synthTurn(isToy = true, isDouble = true, isPrime = false) }
    private val magNormalPcm: ShortArray by lazy { synthTurn(isToy = false, isDouble = false, isPrime = false) }
    private val magPrimePcm: ShortArray by lazy { synthTurn(isToy = false, isDouble = false, isPrime = true) }
    private val magDoublePcm: ShortArray by lazy { synthTurn(isToy = false, isDouble = true, isPrime = false) }
    private val solvedDualPcm: ShortArray by lazy { synthSolvedDual() }

    private val activeTracksLock = Any()
    private val activeTracks = ArrayList<AudioTrack>()

    fun playClick() {
        if (mode == AudioMode.MUTE) return
        playBufferAsync(clickPcm)
    }

    fun playTurn(isDouble: Boolean, isPrime: Boolean) {
        when (mode) {
            AudioMode.MUTE -> return
            AudioMode.TOY -> {
                val buf = when {
                    isDouble -> toyDoublePcm
                    isPrime -> toyPrimePcm
                    else -> toyNormalPcm
                }
                playBufferAsync(buf)
            }
            AudioMode.MAGNET -> {
                val buf = when {
                    isDouble -> magDoublePcm
                    isPrime -> magPrimePcm
                    else -> magNormalPcm
                }
                playBufferAsync(buf)
            }
        }
    }

    fun playSolvedDual() {
        if (mode == AudioMode.MUTE) return
        playBufferAsync(solvedDualPcm)
    }

    /**
     * 切后台或销毁时立刻停止所有正在播放的音轨并释放底层音频句柄。
     */
    fun releaseActive() {
        synchronized(activeTracksLock) {
            for (t in activeTracks) {
                try {
                    if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.stop()
                    t.release()
                } catch (_: Throwable) {
                }
            }
            activeTracks.clear()
        }
    }

    private fun playBufferAsync(pcm: ShortArray) {
        try {
            executor.execute {
                playStaticPcm(pcm)
            }
        } catch (_: Throwable) {
        }
    }

    private fun playStaticPcm(pcm: ShortArray) {
        try {
            cleanupFinishedTracks()
            val byteLen = pcm.size * 2
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(byteLen)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            track.write(pcm, 0, pcm.size)
            synchronized(activeTracksLock) {
                activeTracks.add(track)
                // 限制同时驻留音轨数防资源耗尽
                while (activeTracks.size > 6) {
                    val old = activeTracks.removeAt(0)
                    try {
                        if (old.playState == AudioTrack.PLAYSTATE_PLAYING) old.stop()
                        old.release()
                    } catch (_: Throwable) {
                    }
                }
            }
            track.play()
        } catch (_: Throwable) {
        }
    }

    private fun cleanupFinishedTracks() {
        synchronized(activeTracksLock) {
            val it = activeTracks.iterator()
            while (it.hasNext()) {
                val t = it.next()
                try {
                    if (t.playState != AudioTrack.PLAYSTATE_PLAYING || t.playbackHeadPosition >= t.bufferSizeInFrames) {
                        t.release()
                        it.remove()
                    }
                } catch (_: Throwable) {
                    it.remove()
                }
            }
        }
    }

    private fun synthClick(): ShortArray {
        val dur = 0.028
        val n = (sampleRate * dur).toInt()
        val out = FloatArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i.toDouble() / sampleRate
            val freq = expRamp(1400.0, 420.0, t / 0.018)
            phase += 2.0 * PI * freq / sampleRate
            val sq = if (sin(phase) >= 0.0) 1.0 else -1.0
            val env = adEnv(t, 0.002, 0.022, 0.14)
            out[i] = (sq * env).toFloat()
        }
        return floatToPcm16(out)
    }

    private fun synthTurn(isToy: Boolean, isDouble: Boolean, isPrime: Boolean): ShortArray {
        val dur = if (isDouble) 0.145 else 0.070
        val n = (sampleRate * dur).toInt()
        val mix = FloatArray(n)
        val mul = if (isPrime) 0.92 else 1.06

        fun addHit(offsetSec: Double) {
            val startIdx = (offsetSec * sampleRate).toInt()
            if (isToy) {
                var p1 = 0.0
                var p2 = 0.0
                val hitN = (sampleRate * 0.062).toInt()
                for (i in 0 until hitN) {
                    val idx = startIdx + i
                    if (idx >= n) break
                    val t = i.toDouble() / sampleRate
                    val f1 = expRamp(1280.0 * mul, 520.0 * mul, t / 0.026)
                    p1 += 2.0 * PI * f1 / sampleRate
                    val tri = triangleWave(p1) * adEnv(t, 0.002, 0.055, 0.38)

                    val f2 = expRamp(175.0, 62.0, t / 0.045)
                    p2 += 2.0 * PI * f2 / sampleRate
                    val body = sin(p2) * adEnv(t, 0.003, 0.055, 0.34)
                    mix[idx] += (tri + body).toFloat()
                }
            } else {
                // 磁吸微动：1650Hz 带通滤波噪声 + 16ms 延迟高频三角磁吸声
                val rng = Random(1337)
                val noiseN = (sampleRate * 0.042).toInt()
                // 简单二阶带通滤波器 (fc=1650Hz, Q=3.0)
                val w0 = 2.0 * PI * 1650.0 / sampleRate
                val alpha = sin(w0) / (2.0 * 3.0)
                val b0 = alpha; val b2 = -alpha
                val a0 = 1.0 + alpha; val a1 = -2.0 * cos(w0); val a2 = 1.0 - alpha
                var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
                for (i in 0 until noiseN) {
                    val idx = startIdx + i
                    if (idx >= n) break
                    val t = i.toDouble() / sampleRate
                    val x0 = rng.nextDouble() * 2.0 - 1.0
                    val y0 = (b0 * x0 + b2 * x2 - a1 * y1 - a2 * y2) / a0
                    x2 = x1; x1 = x0; y2 = y1; y1 = y0
                    val env = adEnv(t, 0.004, 0.036, 0.32)
                    mix[idx] += (y0 * env).toFloat()
                }

                var p = 0.0
                val snapOff = (0.016 * sampleRate).toInt()
                val snapN = (sampleRate * 0.034).toInt()
                for (i in 0 until snapN) {
                    val idx = startIdx + snapOff + i
                    if (idx >= n) break
                    val t = i.toDouble() / sampleRate
                    val f = expRamp(2200.0 * mul, 780.0 * mul, t / 0.018)
                    p += 2.0 * PI * f / sampleRate
                    val env = adEnv(t, 0.003, 0.028, 0.32)
                    mix[idx] += (triangleWave(p) * env).toFloat()
                }
            }
        }

        addHit(0.0)
        if (isDouble) addHit(0.068)
        return floatToPcm16(mix)
    }

    private fun synthSolvedDual(): ShortArray {
        val dur = 0.54
        val n = (sampleRate * dur).toInt()
        val mix = FloatArray(n)
        val notes = arrayOf(587.33 to 0.0, 880.00 to 0.065)
        for ((freq, off) in notes) {
            val startIdx = (off * sampleRate).toInt()
            val noteN = (sampleRate * 0.45).toInt()
            var phase = 0.0
            for (i in 0 until noteN) {
                val idx = startIdx + i
                if (idx >= n) break
                val t = i.toDouble() / sampleRate
                phase += 2.0 * PI * freq / sampleRate
                val env = adEnv(t, 0.008, 0.42, 0.30)
                mix[idx] += (triangleWave(phase) * env).toFloat()
            }
        }
        return floatToPcm16(mix)
    }

    private fun triangleWave(phase: Double): Double {
        val norm = ((phase / (2.0 * PI)) % 1.0 + 1.0) % 1.0
        return 4.0 * abs(norm - 0.5) - 1.0
    }

    private fun expRamp(startVal: Double, endVal: Double, ratio: Double): Double {
        val r = ratio.coerceIn(0.0, 1.0)
        return startVal * exp(ln(endVal / startVal) * r)
    }

    private fun adEnv(t: Double, attack: Double, releaseEnd: Double, peak: Double): Double {
        if (t < 0.0 || t > releaseEnd) return 0.0
        return if (t < attack) {
            peak * (t / attack)
        } else {
            val u = (t - attack) / (releaseEnd - attack).coerceAtLeast(1e-5)
            peak * exp(-6.8 * u)
        }
    }

    private fun floatToPcm16(samples: FloatArray): ShortArray {
        val out = ShortArray(samples.size)
        for (i in samples.indices) {
            val clamped = samples[i].coerceIn(-0.98f, 0.98f)
            out[i] = (clamped * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }
}
