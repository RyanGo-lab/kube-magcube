package com.kube.magcube.render

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import com.kube.magcube.core.model.Mat4
import com.kube.magcube.core.model.PatternCatalog
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.PuzzleModel
import com.kube.magcube.core.model.Quat
import com.kube.magcube.core.model.StickerColor
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.tan

data class GalleryThumbBundle(
    val cacheKey: String,
    val puzzles: Map<PuzzleId, Bitmap>,
    val patterns: Map<String, Bitmap>
)

/**
 * 离屏 FBO 同源 3D 展厅烘焙器（EGL14 Pbuffer + OpenGL ES 3.0 + 1024×1024 2× SSAA 超采样下采样）。
 * - 渲染尺寸 1024×1024，经高质量双线性滤波下采样至 512×512（主 C 位 3×3 保留 640×640）
 * - 本地 PNG 缓存带 _hd_v2 版本号并自动清理旧缓存文件
 */
object OffscreenThumbRenderer {

    private const val CACHE_VERSION_SUFFIX = "_hd_v3"

    @Volatile
    private var cachedBundle: GalleryThumbBundle? = null

    private val lock = Any()

    fun getOrBake(
        finishMode: FinishMode,
        customHexColors: Map<StickerColor, String>,
        cacheRootDir: File? = null
    ): GalleryThumbBundle {
        val rawKey = "${finishMode.id}|" + StickerColor.entries.joinToString(",") { customHexColors[it] ?: it.defaultHex }
        val key = "${rawKey}|$CACHE_VERSION_SUFFIX"
        cachedBundle?.let { if (it.cacheKey == key) return it }

        synchronized(lock) {
            cachedBundle?.let { if (it.cacheKey == key) return it }

            val diskDir = cacheRootDir?.let { root ->
                cleanupOldCaches(root)
                val keyHash = Integer.toHexString(rawKey.hashCode())
                File(root, "gallery_thumbs_${keyHash}$CACHE_VERSION_SUFFIX")
            }

            if (diskDir != null) {
                loadFromDisk(diskDir, key)?.let { loaded ->
                    cachedBundle = loaded
                    return loaded
                }
            }

            val baked = bakeAll(key, finishMode, customHexColors)
            if (diskDir != null) {
                saveToDisk(diskDir, baked)
            }
            cachedBundle = baked
            return baked
        }
    }

    private fun cleanupOldCaches(cacheRootDir: File) {
        try {
            cacheRootDir.listFiles()?.forEach { f ->
                if (f.name.startsWith("gallery_thumbs") && !f.name.endsWith(CACHE_VERSION_SUFFIX)) {
                    f.deleteRecursively()
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun loadFromDisk(dir: File, cacheKey: String): GalleryThumbBundle? {
        if (!dir.exists() || !dir.isDirectory) return null
        return try {
            val puzzles = LinkedHashMap<PuzzleId, Bitmap>()
            for (pid in PuzzleId.entries) {
                val f = File(dir, "puzzle_${pid.id}$CACHE_VERSION_SUFFIX.png")
                if (!f.exists()) return null
                val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: return null
                puzzles[pid] = bmp
            }
            val patterns = LinkedHashMap<String, Bitmap>()
            for (pt in PatternCatalog.ALL) {
                val f = File(dir, "pattern_${pt.id}$CACHE_VERSION_SUFFIX.png")
                if (!f.exists()) return null
                val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: return null
                patterns[pt.id] = bmp
            }
            GalleryThumbBundle(cacheKey, puzzles, patterns)
        } catch (_: Throwable) {
            null
        }
    }

    private fun saveToDisk(dir: File, bundle: GalleryThumbBundle) {
        try {
            dir.mkdirs()
            for ((pid, bmp) in bundle.puzzles) {
                val f = File(dir, "puzzle_${pid.id}$CACHE_VERSION_SUFFIX.png")
                FileOutputStream(f).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
            }
            for ((ptId, bmp) in bundle.patterns) {
                val f = File(dir, "pattern_${ptId}$CACHE_VERSION_SUFFIX.png")
                FileOutputStream(f).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
            }
        } catch (_: Throwable) {
        }
    }

    private fun bakeAll(
        cacheKey: String,
        finishMode: FinishMode,
        customHexColors: Map<StickerColor, String>
    ): GalleryThumbBundle {
        // 内部渲染 1024×1024 再高质量滤波下采样（512×512 / 3×3 主 C 位 640×640），彻底消除斜边锯齿
        val renderSize = 1024

        var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var context: EGLContext = EGL14.EGL_NO_CONTEXT
        var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        var pipe: FlorianGLPipeline? = null
        val fbo = IntArray(1)
        val colorTex = IntArray(1)
        val depthRbo = IntArray(1)

        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            EGL14.eglInitialize(display, version, 0, version, 1)

            val configAttribs = intArrayOf(
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RENDERABLE_TYPE, 0x0040, // EGL_OPENGL_ES3_BIT_KHR
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 16,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] == 0) {
                configAttribs[3] = EGL14.EGL_OPENGL_ES2_BIT
                EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0)
            }
            val cfg = configs[0] ?: throw IllegalStateException("Offscreen EGLConfig unavailable")

            context = EGL14.eglCreateContext(
                display, cfg, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0
            )
            surface = EGL14.eglCreatePbufferSurface(
                display, cfg,
                intArrayOf(EGL14.EGL_WIDTH, 16, EGL14.EGL_HEIGHT, 16, EGL14.EGL_NONE), 0
            )
            EGL14.eglMakeCurrent(display, surface, surface, context)

            // 显式创建离屏 FBO (RGBA8 纹理 + 24-bit 深度缓冲)
            GLES30.glGenFramebuffers(1, fbo, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])

            GLES30.glGenTextures(1, colorTex, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, colorTex[0])
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
                renderSize, renderSize, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
            )
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, colorTex[0], 0
            )

            GLES30.glGenRenderbuffers(1, depthRbo, 0)
            GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, depthRbo[0])
            GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT24, renderSize, renderSize)
            GLES30.glFramebufferRenderbuffer(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
                GLES30.GL_RENDERBUFFER, depthRbo[0]
            )

            GLES30.glViewport(0, 0, renderSize, renderSize)
            GLES30.glEnable(GLES30.GL_DEPTH_TEST)
            GLES30.glEnable(GLES30.GL_CULL_FACE)
            GLES30.glClearColor(0f, 0f, 0f, 0f)

            pipe = FlorianGLPipeline()
            GLES30.glUseProgram(pipe.program)

            val rgbLut = Array(6) { idx ->
                val sc = StickerColor.entries[idx]
                sc.toRgb01(customHexColors[sc])
            }
            val pixelBuf = ByteBuffer.allocateDirect(renderSize * renderSize * 4).order(ByteOrder.nativeOrder())

            fun renderSingle(model: PuzzleModel, quat: Quat, camDist: Float, targetOutSize: Int): Bitmap {
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
                val fov = (30.0 * PI / 180.0).toFloat()
                val fyScale = 1f / tan(fov * 0.5f)
                val projM = Mat4.offAxisPerspective(fyScale, renderSize.toFloat(), renderSize.toFloat(), 0.5f, 50f, 0f, 0f)
                val vp = Mat4.mul(projM, Mat4.translation(0f, 0f, -camDist))
                val rotCam = quat.toMat4()

                GLES30.glUniform3f(pipe.uCamPos, 0f, 0f, camDist)
                GLES30.glUniform1f(pipe.uFinish, if (finishMode == FinishMode.UV) 1f else 0f)
                GLES30.glUniform1f(pipe.uAlpha, 1f)

                if (model.puzzleId.hasCoreSphere) {
                    pipe.bindMesh(pipe.coreVbo)
                    val coreScale = if (model.puzzleId.isVoid) 1.15f else 1.30f
                    val coreM = Mat4.mul(rotCam, Mat4.scale(coreScale))
                    GLES30.glUniformMatrix4fv(pipe.uModel, 1, false, coreM, 0)
                    GLES30.glUniformMatrix4fv(pipe.uMvp, 1, false, Mat4.mul(vp, coreM), 0)
                    GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, pipe.coreVertexCount)
                }

                pipe.bindMesh(pipe.boxVbo)
                for (pc in model.pieces) {
                    val localM = Mat4.mul(
                        Mat4.translation(pc.pos[0], pc.pos[1], pc.pos[2]),
                        Mat4.mul(pc.quat.toMat4(), Mat4.scale(pc.scale))
                    )
                    val modelM = Mat4.mul(rotCam, localM)
                    GLES30.glUniformMatrix4fv(pipe.uModel, 1, false, modelM, 0)
                    GLES30.glUniformMatrix4fv(pipe.uMvp, 1, false, Mat4.mul(vp, modelM), 0)
                    for (i in 0 until 6) {
                        val ck = pc.localColors[i]
                        if (ck != null) {
                            val rgb = rgbLut[ck.ordinal]
                            GLES30.glUniform3f(pipe.uColors[i], rgb[0], rgb[1], rgb[2])
                        } else {
                            GLES30.glUniform3f(pipe.uColors[i], -1f, -1f, -1f)
                        }
                        val fr = pc.florian[i]
                        GLES30.glUniform4f(pipe.uRadii[i], fr[0], fr[1], fr[2], fr[3])
                    }
                    GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, pipe.boxVertexCount)
                }

                GLES30.glFinish()
                pixelBuf.position(0)
                GLES30.glReadPixels(0, 0, renderSize, renderSize, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixelBuf)
                pixelBuf.position(0)

                val full = Bitmap.createBitmap(renderSize, renderSize, Bitmap.Config.ARGB_8888)
                full.copyPixelsFromBuffer(pixelBuf)
                // OpenGL 帧缓冲原点在左下，垂直翻转回 Android 左上坐标并超采样缩小
                val matrix = android.graphics.Matrix().apply {
                    preScale(1f, -1f)
                }
                val flipped = Bitmap.createBitmap(full, 0, 0, renderSize, renderSize, matrix, false)
                full.recycle()
                val scaled = Bitmap.createScaledBitmap(flipped, targetOutSize, targetOutSize, true)
                flipped.recycle()
                return scaled
            }

            // 1. 烘焙 6 款魔方实拍 3D 图（3×3 主 C 位保留 640×640，其余 512×512）
            val distMap = mapOf(
                PuzzleId.CUBE_3X3 to 9.8f,
                PuzzleId.VOID_3X3 to 9.8f,
                PuzzleId.CUBE_2X2 to 9.8f,
                PuzzleId.CUBOID_2X2X3 to 9.2f,
                PuzzleId.CUBOID_3X2X1 to 8.2f,
                PuzzleId.CUBOID_3X3X2 to 9.2f
            )
            val puzzleThumbs = LinkedHashMap<PuzzleId, Bitmap>()
            for (pid in PuzzleId.entries) {
                val m = PuzzleModel(pid)
                val q = if (pid.isCuboid) Quat.ISO_CUBOID else Quat.ISO_CUBE
                val targetSize = if (pid == PuzzleId.CUBE_3X3) 640 else 512
                puzzleThumbs[pid] = renderSingle(m, q, distMap[pid] ?: 9.8f, targetSize)
            }

            // 2. 烘焙全量花式图鉴（3×3 / 2×2 / Void）同源高清透明底 Florian Cut 3D 魔方图
            val patternThumbs = LinkedHashMap<String, Bitmap>()
            for (pt in PatternCatalog.ALL) {
                val m = PuzzleModel(pt.puzzleId)
                m.applyMoves(pt.moves)
                patternThumbs[pt.id] = renderSingle(m, Quat.ISO_CUBE, 9.9f, 448)
            }

            return GalleryThumbBundle(cacheKey, puzzleThumbs, patternThumbs)
        } finally {
            pipe?.release()
            if (depthRbo[0] != 0) GLES30.glDeleteRenderbuffers(1, depthRbo, 0)
            if (colorTex[0] != 0) GLES30.glDeleteTextures(1, colorTex, 0)
            if (fbo[0] != 0) GLES30.glDeleteFramebuffers(1, fbo, 0)
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
            }
        }
    }
}
