package com.kube.magcube.render

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 轻量 36 顶点立方体网格 + 3D 深石墨/冷银磁力球轴网格（1:1 复刻 kiri_real_2.html）。
 * 顶点格式：pos(3) + norm(3) + uv(2) + faceId(1) = 9 floats = 36 bytes。
 */
object CubeGeometry {

    const val FLOATS_PER_VERTEX = 9
    const val STRIDE_BYTES = FLOATS_PER_VERTEX * 4

    fun buildLightCubeMesh(): FloatArray {
        data class FaceDef(val id: Float, val n: FloatArray, val p: Array<FloatArray>)
        val defs = arrayOf(
            FaceDef(0f, floatArrayOf(1f, 0f, 0f), arrayOf(floatArrayOf(1f, -1f, 1f), floatArrayOf(1f, -1f, -1f), floatArrayOf(1f, 1f, -1f), floatArrayOf(1f, 1f, 1f))),
            FaceDef(1f, floatArrayOf(-1f, 0f, 0f), arrayOf(floatArrayOf(-1f, -1f, -1f), floatArrayOf(-1f, -1f, 1f), floatArrayOf(-1f, 1f, 1f), floatArrayOf(-1f, 1f, -1f))),
            FaceDef(2f, floatArrayOf(0f, 1f, 0f), arrayOf(floatArrayOf(-1f, 1f, 1f), floatArrayOf(1f, 1f, 1f), floatArrayOf(1f, 1f, -1f), floatArrayOf(-1f, 1f, -1f))),
            FaceDef(3f, floatArrayOf(0f, -1f, 0f), arrayOf(floatArrayOf(-1f, -1f, -1f), floatArrayOf(1f, -1f, -1f), floatArrayOf(1f, -1f, 1f), floatArrayOf(-1f, -1f, 1f))),
            FaceDef(4f, floatArrayOf(0f, 0f, 1f), arrayOf(floatArrayOf(-1f, -1f, 1f), floatArrayOf(1f, -1f, 1f), floatArrayOf(1f, 1f, 1f), floatArrayOf(-1f, 1f, 1f))),
            FaceDef(5f, floatArrayOf(0f, 0f, -1f), arrayOf(floatArrayOf(1f, -1f, -1f), floatArrayOf(-1f, -1f, -1f), floatArrayOf(-1f, 1f, -1f), floatArrayOf(1f, 1f, -1f)))
        )
        val uvs = arrayOf(
            floatArrayOf(0f, 0f), floatArrayOf(1f, 0f), floatArrayOf(1f, 1f), floatArrayOf(0f, 1f)
        )
        val idx = intArrayOf(0, 1, 2, 0, 2, 3)
        val out = FloatArray(defs.size * idx.size * FLOATS_PER_VERTEX)
        var ptr = 0
        for (f in defs) {
            for (k in idx) {
                val v = f.p[k]
                val uv = uvs[k]
                out[ptr++] = v[0] * 0.5f
                out[ptr++] = v[1] * 0.5f
                out[ptr++] = v[2] * 0.5f
                out[ptr++] = f.n[0]
                out[ptr++] = f.n[1]
                out[ptr++] = f.n[2]
                out[ptr++] = uv[0]
                out[ptr++] = uv[1]
                out[ptr++] = f.id
            }
        }
        return out
    }

    fun buildDarkGraphiteCoreMesh(): FloatArray {
        val arr = ArrayList<Float>(16000)

        fun pushTri(
            a: FloatArray, b: FloatArray, c: FloatArray,
            na: FloatArray, nb: FloatArray, nc: FloatArray,
            fid: Float
        ) {
            arr.add(a[0]); arr.add(a[1]); arr.add(a[2]); arr.add(na[0]); arr.add(na[1]); arr.add(na[2]); arr.add(0.5f); arr.add(0.5f); arr.add(fid)
            arr.add(b[0]); arr.add(b[1]); arr.add(b[2]); arr.add(nb[0]); arr.add(nb[1]); arr.add(nb[2]); arr.add(0.5f); arr.add(0.5f); arr.add(fid)
            arr.add(c[0]); arr.add(c[1]); arr.add(c[2]); arr.add(nc[0]); arr.add(nc[1]); arr.add(nc[2]); arr.add(0.5f); arr.add(0.5f); arr.add(fid)
        }

        val lat = 8
        val lon = 12
        val r = 0.62f
        fun spherePt(t: Double, p: Double): FloatArray = floatArrayOf(
            (sin(t) * cos(p)).toFloat(),
            cos(t).toFloat(),
            (sin(t) * sin(p)).toFloat()
        )
        for (i in 0 until lat) {
            val t0 = (i.toDouble() / lat) * PI
            val t1 = ((i + 1).toDouble() / lat) * PI
            for (j in 0 until lon) {
                val p0 = (j.toDouble() / lon) * PI * 2.0
                val p1 = ((j + 1).toDouble() / lon) * PI * 2.0
                val a = spherePt(t0, p0); val b = spherePt(t1, p0)
                val c = spherePt(t1, p1); val d = spherePt(t0, p1)
                val sa = floatArrayOf(a[0] * r, a[1] * r, a[2] * r)
                val sb = floatArrayOf(b[0] * r, b[1] * r, b[2] * r)
                val sc = floatArrayOf(c[0] * r, c[1] * r, c[2] * r)
                val sd = floatArrayOf(d[0] * r, d[1] * r, d[2] * r)
                pushTri(sa, sb, sc, a, b, c, 7f)
                pushTri(sa, sc, sd, a, c, d, 7f)
            }
        }

        val dirs = arrayOf(
            floatArrayOf(1f, 0f, 0f), floatArrayOf(-1f, 0f, 0f),
            floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, -1f, 0f),
            floatArrayOf(0f, 0f, 1f), floatArrayOf(0f, 0f, -1f)
        )
        for (d in dirs) {
            val u = if (abs(d[1]) < 0.8f) floatArrayOf(0f, 1f, 0f) else floatArrayOf(1f, 0f, 0f)
            val v = floatArrayOf(
                d[1] * u[2] - d[2] * u[1],
                d[2] * u[0] - d[0] * u[2],
                d[0] * u[1] - d[1] * u[0]
            )
            val u2 = floatArrayOf(
                v[1] * d[2] - v[2] * d[1],
                v[2] * d[0] - v[0] * d[2],
                v[0] * d[1] - v[1] * d[0]
            )
            val segs = 10
            fun addCyl(h0: Float, h1: Float, r0: Float, r1: Float, fid: Float) {
                for (k in 0 until segs) {
                    val a0 = (k.toDouble() / segs) * PI * 2.0
                    val a1 = ((k + 1).toDouble() / segs) * PI * 2.0
                    fun ring(h: Float, ang: Double, rad: Float): FloatArray {
                        val ca = cos(ang).toFloat(); val sa = sin(ang).toFloat()
                        return floatArrayOf(
                            d[0] * h + (u2[0] * ca + v[0] * sa) * rad,
                            d[1] * h + (u2[1] * ca + v[1] * sa) * rad,
                            d[2] * h + (u2[2] * ca + v[2] * sa) * rad
                        )
                    }
                    val n0 = ring(0f, a0, 1f); val n1 = ring(0f, a1, 1f)
                    val p00 = ring(h0, a0, r0); val p01 = ring(h0, a1, r0)
                    val p10 = ring(h1, a0, r1); val p11 = ring(h1, a1, r1)
                    pushTri(p00, p10, p11, n0, n0, n1, fid)
                    pushTri(p00, p11, p01, n0, n1, n1, fid)
                }
            }
            addCyl(0.42f, 0.88f, 0.17f, 0.17f, 7f)
            addCyl(0.68f, 0.84f, 0.25f, 0.25f, 8f)
            addCyl(0.86f, 0.96f, 0.42f, 0.38f, 9f)
        }

        val out = FloatArray(arr.size)
        for (i in arr.indices) out[i] = arr[i]
        return out
    }

    fun toDirectFloatBuffer(data: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(data)
                position(0)
            }
}

/**
 * 共享 OpenGL ES 3.0 管线资源句柄（主舞台与离屏 FBO 烘焙器 100% 同源复用）。
 */
class FlorianGLPipeline {
    val program: Int = FlorianShaders.compileProgram()
    val boxVbo: Int
    val boxVertexCount: Int
    val coreVbo: Int
    val coreVertexCount: Int

    val uMvp: Int = GLES30.glGetUniformLocation(program, "uMVP")
    val uModel: Int = GLES30.glGetUniformLocation(program, "uModel")
    val uCamPos: Int = GLES30.glGetUniformLocation(program, "uCamPos")
    val uAlpha: Int = GLES30.glGetUniformLocation(program, "uAlpha")
    val uFinish: Int = GLES30.glGetUniformLocation(program, "uFinish")
    val uColors: IntArray = IntArray(6) { GLES30.glGetUniformLocation(program, "uC$it") }
    val uRadii: IntArray = IntArray(6) { GLES30.glGetUniformLocation(program, "uR$it") }

    init {
        val vbos = IntArray(2)
        GLES30.glGenBuffers(2, vbos, 0)
        boxVbo = vbos[0]
        coreVbo = vbos[1]

        val boxData = CubeGeometry.buildLightCubeMesh()
        boxVertexCount = boxData.size / CubeGeometry.FLOATS_PER_VERTEX
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, boxVbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            boxData.size * 4,
            CubeGeometry.toDirectFloatBuffer(boxData),
            GLES30.GL_STATIC_DRAW
        )

        val coreData = CubeGeometry.buildDarkGraphiteCoreMesh()
        coreVertexCount = coreData.size / CubeGeometry.FLOATS_PER_VERTEX
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, coreVbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            coreData.size * 4,
            CubeGeometry.toDirectFloatBuffer(coreData),
            GLES30.GL_STATIC_DRAW
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    fun bindMesh(vbo: Int) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, CubeGeometry.STRIDE_BYTES, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, CubeGeometry.STRIDE_BYTES, 12)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, CubeGeometry.STRIDE_BYTES, 24)
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, CubeGeometry.STRIDE_BYTES, 32)
    }

    fun release() {
        GLES30.glDeleteBuffers(2, intArrayOf(boxVbo, coreVbo), 0)
        GLES30.glDeleteProgram(program)
    }
}
