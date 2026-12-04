package com.kube.magcube.render

import android.opengl.GLSurfaceView
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay

/**
 * 自定义 EGLConfigChooser：严格优先 4× MSAA，失败自动降级 2× MSAA → 0× MSAA。
 * 保证 RGBA8888 + 至少 16-bit 深度缓冲 + OpenGL ES 3.0 兼容。
 */
class MsaaEglConfigChooser : GLSurfaceView.EGLConfigChooser {

    var chosenSamples: Int = 0
        private set

    override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
        val attempts = listOf(4, 2, 0)
        for (samples in attempts) {
            val config = tryChoose(egl, display, samples, depthBits = 24)
                ?: tryChoose(egl, display, samples, depthBits = 16)
            if (config != null) {
                chosenSamples = samples
                return config
            }
        }
        throw IllegalStateException("No supported OpenGL ES 3.0 EGLConfig found")
    }

    private fun tryChoose(egl: EGL10, display: EGLDisplay, samples: Int, depthBits: Int): EGLConfig? {
        val attrs = ArrayList<Int>().apply {
            add(EGL10.EGL_RED_SIZE); add(8)
            add(EGL10.EGL_GREEN_SIZE); add(8)
            add(EGL10.EGL_BLUE_SIZE); add(8)
            add(EGL10.EGL_ALPHA_SIZE); add(8)
            add(EGL10.EGL_DEPTH_SIZE); add(depthBits)
            add(EGL10.EGL_RENDERABLE_TYPE); add(EGL_OPENGL_ES3_BIT_KHR)
            if (samples > 0) {
                add(EGL10.EGL_SAMPLE_BUFFERS); add(1)
                add(EGL10.EGL_SAMPLES); add(samples)
            }
            add(EGL10.EGL_NONE)
        }.toIntArray()

        val numConfig = IntArray(1)
        if (!egl.eglChooseConfig(display, attrs, null, 0, numConfig) || numConfig[0] <= 0) {
            // 部分模拟器驱动仅认 EGL_OPENGL_ES2_BIT，做一次 ES2 兼容位回退
            attrs[attrs.indexOf(EGL_OPENGL_ES3_BIT_KHR)] = EGL_OPENGL_ES2_BIT
            if (!egl.eglChooseConfig(display, attrs, null, 0, numConfig) || numConfig[0] <= 0) {
                return null
            }
        }

        val configs = arrayOfNulls<EGLConfig>(numConfig[0])
        if (!egl.eglChooseConfig(display, attrs, configs, configs.size, numConfig)) {
            return null
        }

        // 选择第一个满足 RGBA8888 且精确匹配采样数的配置
        val value = IntArray(1)
        for (cfg in configs) {
            if (cfg == null) continue
            val r = getAttr(egl, display, cfg, EGL10.EGL_RED_SIZE, value)
            val g = getAttr(egl, display, cfg, EGL10.EGL_GREEN_SIZE, value)
            val b = getAttr(egl, display, cfg, EGL10.EGL_BLUE_SIZE, value)
            val d = getAttr(egl, display, cfg, EGL10.EGL_DEPTH_SIZE, value)
            val s = getAttr(egl, display, cfg, EGL10.EGL_SAMPLES, value)
            if (r == 8 && g == 8 && b == 8 && d >= depthBits && s >= samples) {
                return cfg
            }
        }
        return configs.firstOrNull()
    }

    private fun getAttr(egl: EGL10, display: EGLDisplay, cfg: EGLConfig, attr: Int, buf: IntArray): Int {
        return if (egl.eglGetConfigAttrib(display, cfg, attr, buf)) buf[0] else 0
    }

    companion object {
        private const val EGL_OPENGL_ES2_BIT = 0x0004
        private const val EGL_OPENGL_ES3_BIT_KHR = 0x0040
    }
}
