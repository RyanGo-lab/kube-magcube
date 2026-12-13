package com.kube.magcube.render

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.util.LruCache
import com.kube.magcube.core.model.Mat4
import com.kube.magcube.core.model.PatternCatalog
import com.kube.magcube.core.model.PatternEntry
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.PuzzleModel
import com.kube.magcube.core.model.Quat
import com.kube.magcube.core.model.StickerColor
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.tan

data class GalleryThumbBundle(
    val cacheKey: String,
    val puzzles: Map<PuzzleId, Bitmap>,
    val patterns: Map<String, Bitmap>
)

/**
 * 永久自动缓存 + 专用单线程离屏 EGL 3D 展厅烘焙器：
 * - 永久落盘目录：context.filesDir/pattern_thumbs/v1/pattern_{id}.png（严禁存入 cacheDir）
 * - 100% 复用原版 OpenGL ES 3.0 1024×1024 2× SSAA Florian Cut 离屏 FBO 渲染质感
 * - 严格在专用单线程（KubeThumbEGL）中顺序创建/渲染/释放离屏 EGL 上下文，杜绝多线程裸调 GL 导致黑图或闪退
 * - 优先秒读内存 LRU 与本地磁盘 PNG，缺失项按「可见项优先 -> 后台单队列静默全量补齐」逐张刷新并异步原子落盘
 */
object OffscreenThumbRenderer {

    private const val THUMB_RELATIVE_DIR = "pattern_thumbs/v1"
    private const val STYLE_META_FILE = "style_signature.txt"
    private const val FORMAT_VERSION = "v1"

    // 32 MB 内存 LRU 缓存（按实际像素字节计费），不手动 recycle 避免 Compose 绘制竞态
    private val memoryLru = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.allocationByteCount.coerceAtLeast(1)
        }
    }

    // 专用单线程 EGL 渲染执行器（所有离屏 GL 调用均严格串行在此线程）
    private val glExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "KubeThumbEGL").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    // 独立 IO 执行器：负责本地 PNG 解码与原子落盘，不阻塞 EGL 渲染线程也不阻塞主线程
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "KubeThumbIO").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    private val generationCounter = AtomicLong(0L)
    private val inFlight = AtomicBoolean(false)
    @Volatile
    private var inFlightStyleKey: String? = null
    private val latestUpdateCallback = AtomicReference<((GalleryThumbBundle) -> Unit)?>(null)
    private val visiblePriorityIds = ConcurrentHashMap.newKeySet<String>()
    private val snapshotLock = Any()

    @Volatile
    private var activeStyleKey: String? = null

    private val activePuzzles = LinkedHashMap<PuzzleId, Bitmap>()
    private val activePatterns = LinkedHashMap<String, Bitmap>()

    fun buildStyleKey(
        finishMode: FinishMode,
        customHexColors: Map<StickerColor, String>
    ): String {
        val colorSig = StickerColor.entries.joinToString(",") { customHexColors[it] ?: it.defaultHex }
        return "$FORMAT_VERSION|${finishMode.id}|$colorSig"
    }

    fun resolvePermanentDir(filesDir: File): File = File(filesDir, THUMB_RELATIVE_DIR)

    fun patternFile(thumbDir: File, patternId: String): File = File(thumbDir, "pattern_${patternId}.png")

    fun puzzleFile(thumbDir: File, puzzleId: PuzzleId): File = File(thumbDir, "puzzle_${puzzleId.id}.png")

    private fun memKey(styleKey: String, itemKey: String): String = "$styleKey#$itemKey"

    /**
     * 更新当前屏幕可见的花式 ID 列表，供正在进行的静默补齐队列优先插队渲染。
     */
    fun updateVisiblePatternIds(patternIds: Collection<String>) {
        visiblePriorityIds.clear()
        visiblePriorityIds.addAll(patternIds)
    }

    /**
     * 同步读取内存 LRU 快照：第二次打开展厅时 0ms 直接返回完整图集，零白块、零 3D 计算。
     */
    fun peekMemoryBundle(
        finishMode: FinishMode,
        customHexColors: Map<StickerColor, String>
    ): GalleryThumbBundle? {
        val styleKey = buildStyleKey(finishMode, customHexColors)
        val puzzles = LinkedHashMap<PuzzleId, Bitmap>()
        for (pid in PuzzleId.entries) {
            memoryLru.get(memKey(styleKey, "puzzle_${pid.id}"))?.let { puzzles[pid] = it }
        }
        val patterns = LinkedHashMap<String, Bitmap>()
        for (pt in PatternCatalog.ALL) {
            memoryLru.get(memKey(styleKey, "pattern_${pt.id}"))?.let { patterns[pt.id] = it }
        }
        if (puzzles.isEmpty() && patterns.isEmpty()) return null
        return GalleryThumbBundle(styleKey, puzzles, patterns)
    }

    /**
     * 异步加载与静默补齐入口：
     * 1. 优先从 filesDir/pattern_thumbs/v1/ 秒读全部已有 PNG 到内存 LRU 并即时回调 UI；
     * 2. 若全部命中，绝不启动 EGL/OpenGL 上下文（零 GPU/CPU 开销）；
     * 3. 若存在缺失项，切到专用单线程 KubeThumbEGL 顺序渲染（可见项优先，随后后台静默全量补齐），每张出图立即回调刷新并切 IO 线程原子落盘，完成后立即释放 EGL/GL 资源。
     */
    fun loadAndWarmupAsync(
        finishMode: FinishMode,
        customHexColors: Map<StickerColor, String>,
        filesDir: File,
        legacyCacheDir: File? = null,
        priorityPuzzleId: PuzzleId = PuzzleId.CUBE_3X3,
        onUpdate: (GalleryThumbBundle) -> Unit
    ) {
        val styleKey = buildStyleKey(finishMode, customHexColors)
        latestUpdateCallback.set(onUpdate)

        // 若同一套涂装/配色已在后台静默补齐中，直接推一次当前快照并复用正在运行的单队列，绝不打断重启 EGL
        if (inFlight.get() && inFlightStyleKey == styleKey) {
            emitSnapshot(styleKey)
            return
        }

        val gen = generationCounter.incrementAndGet()
        inFlightStyleKey = styleKey
        inFlight.set(true)
        val thumbDir = resolvePermanentDir(filesDir)

        ioExecutor.execute {
            if (gen != generationCounter.get()) return@execute
            var handoffToGl = false
            try {
                // 顺手清理旧版遗留在 cacheDir 的临时缩略图目录
                legacyCacheDir?.let(::cleanupLegacyCacheDir)

                thumbDir.mkdirs()
                val metaFile = File(thumbDir, STYLE_META_FILE)
                val savedSig = try {
                    if (metaFile.exists()) metaFile.readText().trim() else null
                } catch (_: Throwable) {
                    null
                }

                // 仅当用户修改了涂装/配色且已有旧签名不匹配时，清理旧涂装图并重烘
                if (savedSig != null && savedSig != styleKey) {
                    clearThumbDirPngs(thumbDir)
                }
                if (savedSig != styleKey) {
                    try {
                        metaFile.writeText(styleKey)
                    } catch (_: Throwable) {
                    }
                }

                synchronized(snapshotLock) {
                    if (activeStyleKey != styleKey) {
                        activeStyleKey = styleKey
                        activePuzzles.clear()
                        activePatterns.clear()
                    }
                }

                val missingPuzzles = ArrayList<PuzzleId>()
                val missingPatterns = ArrayList<PatternEntry>()

                // 1. 优先读内存 LRU 或磁盘 PNG（6 款魔方主图）
                var loadedAnyFromDisk = false
                for (pid in PuzzleId.entries) {
                    if (gen != generationCounter.get()) return@execute
                    val mKey = memKey(styleKey, "puzzle_${pid.id}")
                    var bmp = memoryLru.get(mKey)
                    if (bmp == null) {
                        bmp = decodeValidPng(puzzleFile(thumbDir, pid))
                        if (bmp != null) {
                            memoryLru.put(mKey, bmp)
                            loadedAnyFromDisk = true
                        }
                    }
                    if (bmp != null) {
                        putActivePuzzle(styleKey, pid, bmp)
                    } else {
                        missingPuzzles.add(pid)
                    }
                }

                // 2. 优先读内存 LRU 或磁盘 PNG（全量花式图鉴，按当前型号优先解码以便首屏最快显现）
                val orderedPatterns = buildOrderedPatternList(priorityPuzzleId)
                var decodedBatchCount = 0
                for (pt in orderedPatterns) {
                    if (gen != generationCounter.get()) return@execute
                    val mKey = memKey(styleKey, "pattern_${pt.id}")
                    var bmp = memoryLru.get(mKey)
                    if (bmp == null) {
                        bmp = decodeValidPng(patternFile(thumbDir, pt.id))
                        if (bmp != null) {
                            memoryLru.put(mKey, bmp)
                            loadedAnyFromDisk = true
                            decodedBatchCount++
                        }
                    }
                    if (bmp != null) {
                        putActivePattern(styleKey, pt.id, bmp)
                        // 磁盘冷读取时每解完 9 张先刷一次屏，首屏可见项瞬间到位
                        if (decodedBatchCount > 0 && decodedBatchCount % 9 == 0) {
                            emitSnapshot(styleKey)
                        }
                    } else {
                        missingPatterns.add(pt)
                    }
                }

                if (loadedAnyFromDisk || (missingPuzzles.isEmpty() && missingPatterns.isEmpty())) {
                    emitSnapshot(styleKey)
                }

                // 全部磁盘命中 -> 直接结束，绝不初始化 EGL 上下文！
                if (missingPuzzles.isEmpty() && missingPatterns.isEmpty()) {
                    return@execute
                }

                // 3. 切入专用单线程 EGL 上下文，按「6款魔方 -> 当前可见花式 -> 剩余全量花式」顺序离屏烘焙并立刻释放 GL 资源
                handoffToGl = true
                glExecutor.execute {
                    try {
                        if (gen != generationCounter.get()) return@execute
                        bakeMissingOnDedicatedGlThread(
                            gen = gen,
                            styleKey = styleKey,
                            finishMode = finishMode,
                            customHexColors = customHexColors,
                            thumbDir = thumbDir,
                            missingPuzzles = missingPuzzles,
                            missingPatterns = missingPatterns
                        )
                    } finally {
                        if (gen == generationCounter.get()) {
                            inFlight.set(false)
                        }
                    }
                }
            } finally {
                if (!handoffToGl && gen == generationCounter.get()) {
                    inFlight.set(false)
                }
            }
        }
    }

    private fun buildOrderedPatternList(priorityPuzzleId: PuzzleId): List<PatternEntry> {
        val targetPuzzle = if (priorityPuzzleId.isCuboid) PuzzleId.CUBE_3X3 else priorityPuzzleId
        val primary = PatternCatalog.forPuzzle(targetPuzzle)
        val rest = PatternCatalog.ALL.filter { it.puzzleId != targetPuzzle }
        return primary + rest
    }

    private fun putActivePuzzle(styleKey: String, pid: PuzzleId, bmp: Bitmap) {
        synchronized(snapshotLock) {
            if (activeStyleKey == styleKey) {
                activePuzzles[pid] = bmp
            }
        }
    }

    private fun putActivePattern(styleKey: String, patternId: String, bmp: Bitmap) {
        synchronized(snapshotLock) {
            if (activeStyleKey == styleKey) {
                activePatterns[patternId] = bmp
            }
        }
    }

    private fun emitSnapshot(styleKey: String) {
        val cb = latestUpdateCallback.get() ?: return
        val snap = synchronized(snapshotLock) {
            if (activeStyleKey != styleKey) return
            GalleryThumbBundle(
                cacheKey = styleKey,
                puzzles = LinkedHashMap(activePuzzles),
                patterns = LinkedHashMap(activePatterns)
            )
        }
        cb(snap)
    }

    private fun decodeValidPng(file: File): Bitmap? {
        if (!file.exists() || !file.isFile || file.length() < 128L) return null
        return try {
            val bmp = BitmapFactory.decodeFile(file.absolutePath)
            if (bmp == null || bmp.width <= 0 || bmp.height <= 0) {
                file.delete()
                null
            } else {
                bmp
            }
        } catch (_: Throwable) {
            try {
                file.delete()
            } catch (_: Throwable) {
            }
            null
        }
    }

    private fun savePngAtomicAsync(file: File, bmp: Bitmap) {
        // 复制轻量副本交由 IO 线程压缩，确保与 UI 渲染线程完全解耦
        val copy = try {
            bmp.copy(Bitmap.Config.ARGB_8888, false)
        } catch (_: Throwable) {
            bmp
        }
        ioExecutor.execute {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            try {
                file.parentFile?.mkdirs()
                FileOutputStream(tmp).use { out ->
                    copy.compress(Bitmap.CompressFormat.PNG, 100, out)
                    out.flush()
                }
                if (tmp.exists() && tmp.length() > 128L) {
                    if (file.exists()) file.delete()
                    if (!tmp.renameTo(file)) {
                        tmp.copyTo(file, overwrite = true)
                        tmp.delete()
                    }
                } else {
                    tmp.delete()
                }
            } catch (_: Throwable) {
                try {
                    tmp.delete()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun cleanupLegacyCacheDir(cacheRootDir: File) {
        try {
            cacheRootDir.listFiles()?.forEach { f ->
                if (f.name.startsWith("gallery_thumbs")) {
                    f.deleteRecursively()
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun clearThumbDirPngs(thumbDir: File) {
        try {
            thumbDir.listFiles()?.forEach { f ->
                if (f.name.endsWith(".png") || f.name.endsWith(".tmp")) {
                    f.delete()
                }
            }
        } catch (_: Throwable) {
        }
    }

    /**
     * 校验离屏渲染结果非全黑/全透明（防驱动异常把黑图写入永久磁盘缓存）。
     */
    private fun hasVisibleCubePixels(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w < 16 || h < 16) return false
        val stepX = (w / 8).coerceAtLeast(1)
        val stepY = (h / 8).coerceAtLeast(1)
        var nonEmpty = 0
        var y = h / 4
        while (y < (h * 3) / 4) {
            var x = w / 4
            while (x < (w * 3) / 4) {
                val px = bmp.getPixel(x, y)
                val alpha = (px ushr 24) and 0xFF
                if (alpha > 16) {
                    nonEmpty++
                    if (nonEmpty >= 4) return true
                }
                x += stepX
            }
            y += stepY
        }
        return false
    }

    private fun bakeMissingOnDedicatedGlThread(
        gen: Long,
        styleKey: String,
        finishMode: FinishMode,
        customHexColors: Map<StickerColor, String>,
        thumbDir: File,
        missingPuzzles: List<PuzzleId>,
        missingPatterns: List<PatternEntry>
    ) {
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
            if (display == EGL14.EGL_NO_DISPLAY) return
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return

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
            val cfg = configs[0] ?: return

            context = EGL14.eglCreateContext(
                display, cfg, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0
            )
            if (context == EGL14.EGL_NO_CONTEXT) return

            surface = EGL14.eglCreatePbufferSurface(
                display, cfg,
                intArrayOf(EGL14.EGL_WIDTH, 16, EGL14.EGL_HEIGHT, 16, EGL14.EGL_NONE), 0
            )
            if (surface == EGL14.EGL_NO_SURFACE) return
            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return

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

            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                return
            }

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

            fun renderSingle(model: PuzzleModel, quat: Quat, camDist: Float, targetOutSize: Int): Bitmap? {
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
                val matrix = android.graphics.Matrix().apply { preScale(1f, -1f) }
                val flipped = Bitmap.createBitmap(full, 0, 0, renderSize, renderSize, matrix, false)
                full.recycle()
                val scaled = Bitmap.createScaledBitmap(flipped, targetOutSize, targetOutSize, true)
                flipped.recycle()
                if (!hasVisibleCubePixels(scaled)) {
                    scaled.recycle()
                    return null
                }
                return scaled
            }

            // 1. 先烘焙缺失的 6 款魔方主图
            val distMap = mapOf(
                PuzzleId.CUBE_3X3 to 9.8f,
                PuzzleId.VOID_3X3 to 9.8f,
                PuzzleId.CUBE_2X2 to 9.8f,
                PuzzleId.CUBOID_2X2X3 to 9.2f,
                PuzzleId.CUBOID_3X2X1 to 8.2f,
                PuzzleId.CUBOID_3X3X2 to 9.2f
            )
            for (pid in missingPuzzles) {
                if (gen != generationCounter.get()) return
                val m = PuzzleModel(pid)
                val q = if (pid.isCuboid) Quat.ISO_CUBOID else Quat.ISO_CUBE
                val targetSize = if (pid == PuzzleId.CUBE_3X3) 640 else 512
                val bmp = renderSingle(m, q, distMap[pid] ?: 9.8f, targetSize) ?: continue
                memoryLru.put(memKey(styleKey, "puzzle_${pid.id}"), bmp)
                putActivePuzzle(styleKey, pid, bmp)
                savePngAtomicAsync(puzzleFile(thumbDir, pid), bmp)
                emitSnapshot(styleKey)
            }

            // 2. 逐张烘焙缺失的花式图：每次动态优先挑选当前屏幕可见项，随后静默补齐全部剩余项
            val remaining = ArrayList(missingPatterns)
            while (remaining.isNotEmpty()) {
                if (gen != generationCounter.get()) return
                val visIdx = remaining.indexOfFirst { it.id in visiblePriorityIds }
                val nextPattern = if (visIdx >= 0) remaining.removeAt(visIdx) else remaining.removeAt(0)

                val m = PuzzleModel(nextPattern.puzzleId)
                m.applyMoves(nextPattern.moves)
                val bmp = renderSingle(m, Quat.ISO_CUBE, 9.9f, 448) ?: continue
                memoryLru.put(memKey(styleKey, "pattern_${nextPattern.id}"), bmp)
                putActivePattern(styleKey, nextPattern.id, bmp)
                savePngAtomicAsync(patternFile(thumbDir, nextPattern.id), bmp)
                emitSnapshot(styleKey)
            }
        } catch (_: Throwable) {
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
