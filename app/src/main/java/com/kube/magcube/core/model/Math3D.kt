package com.kube.magcube.core.model

import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 轻量 3D 四元数与 OpenGL 列主序矩阵工具（1:1 复刻 kiri_real_2.html 的投影与相机数学）。
 */
data class Quat(val w: Float, val x: Float, val y: Float, val z: Float) {

    operator fun times(b: Quat): Quat = Quat(
        w * b.w - x * b.x - y * b.y - z * b.z,
        w * b.x + x * b.w + y * b.z - z * b.y,
        w * b.y - x * b.z + y * b.w + z * b.x,
        w * b.z + x * b.y - y * b.x + z * b.w
    )

    fun normalized(): Quat {
        val len = sqrt(w * w + x * x + y * y + z * z)
        return if (len < 1e-7f) IDENTITY else Quat(w / len, x / len, y / len, z / len)
    }

    fun toMat4(): FloatArray {
        val xx = x * x; val yy = y * y; val zz = z * z
        val xy = x * y; val xz = x * z; val yz = y * z
        val wx = w * x; val wy = w * y; val wz = w * z
        return floatArrayOf(
            1f - 2f * (yy + zz), 2f * (xy + wz), 2f * (xz - wy), 0f,
            2f * (xy - wz), 1f - 2f * (xx + zz), 2f * (yz + wx), 0f,
            2f * (xz + wy), 2f * (yz - wx), 1f - 2f * (xx + yy), 0f,
            0f, 0f, 0f, 1f
        )
    }

    companion object {
        val IDENTITY = Quat(1f, 0f, 0f, 0f)

        val HOME_Q: Quat = (fromAxisAngle(1f, 0f, 0f, 0.44f) * fromAxisAngle(0f, 1f, 0f, -0.60f)).normalized()

        // 建筑级三面等轴仰角（离屏展厅 1:1 复刻）
        val ISO_CUBE: Quat = (fromAxisAngle(1f, 0f, 0f, 0.50f) * fromAxisAngle(0f, 1f, 0f, -2.356f)).normalized()
        val ISO_CUBOID: Quat = (
            fromAxisAngle(1f, 0f, 0f, 0.52f) *
                (fromAxisAngle(0f, 1f, 0f, -0.785f) * fromAxisAngle(1f, 0f, 0f, PI.toFloat()))
            ).normalized()

        fun fromAxisAngle(ax: Float, ay: Float, az: Float, rad: Float): Quat {
            val half = rad * 0.5f
            val s = sin(half)
            val len = sqrt(ax * ax + ay * ay + az * az).let { if (it < 1e-7f) 1f else it }
            return Quat(cos(half), ax / len * s, ay / len * s, az / len * s)
        }

        fun slerp(a: Quat, b: Quat, t: Float): Quat {
            var bw = b.w; var bx = b.x; var by = b.y; var bz = b.z
            var d = a.w * bw + a.x * bx + a.y * by + a.z * bz
            if (d < 0f) {
                d = -d; bw = -bw; bx = -bx; by = -by; bz = -bz
            }
            if (d > 0.9995f) {
                return Quat(
                    a.w + t * (bw - a.w),
                    a.x + t * (bx - a.x),
                    a.y + t * (by - a.y),
                    a.z + t * (bz - a.z)
                ).normalized()
            }
            val th = acos(min(1f, d))
            val sn = sin(th)
            val s0 = sin((1f - t) * th) / sn
            val s1 = sin(t * th) / sn
            return Quat(
                s0 * a.w + s1 * bw,
                s0 * a.x + s1 * bx,
                s0 * a.y + s1 * by,
                s0 * a.z + s1 * bz
            )
        }

        /**
         * 将 3×3 整数正交旋转矩阵（行主序 m[r*3+c]）精确转为单位四元数。
         */
        fun fromIntRotMat3(m: IntArray): Quat {
            val m00 = m[0].toFloat(); val m01 = m[1].toFloat(); val m02 = m[2].toFloat()
            val m10 = m[3].toFloat(); val m11 = m[4].toFloat(); val m12 = m[5].toFloat()
            val m20 = m[6].toFloat(); val m21 = m[7].toFloat(); val m22 = m[8].toFloat()
            val tr = m00 + m11 + m22
            return when {
                tr > 0f -> {
                    val s = sqrt(tr + 1f) * 2f
                    Quat(0.25f * s, (m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s).normalized()
                }
                m00 > m11 && m00 > m22 -> {
                    val s = sqrt(1f + m00 - m11 - m22) * 2f
                    Quat((m21 - m12) / s, 0.25f * s, (m01 + m10) / s, (m02 + m20) / s).normalized()
                }
                m11 > m22 -> {
                    val s = sqrt(1f + m11 - m00 - m22) * 2f
                    Quat((m02 - m20) / s, (m01 + m10) / s, 0.25f * s, (m12 + m21) / s).normalized()
                }
                else -> {
                    val s = sqrt(1f + m22 - m00 - m11) * 2f
                    Quat((m10 - m01) / s, (m02 + m20) / s, (m12 + m21) / s, 0.25f * s).normalized()
                }
            }
        }
    }
}

object Mat4 {

    fun mul(a: FloatArray, b: FloatArray): FloatArray {
        val o = FloatArray(16)
        for (c in 0..3) {
            for (r in 0..3) {
                o[c * 4 + r] =
                    a[r] * b[c * 4] +
                    a[4 + r] * b[c * 4 + 1] +
                    a[8 + r] * b[c * 4 + 2] +
                    a[12 + r] * b[c * 4 + 3]
            }
        }
        return o
    }

    fun translation(x: Float, y: Float, z: Float): FloatArray = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        x, y, z, 1f
    )

    fun scale(s: Float): FloatArray = floatArrayOf(
        s, 0f, 0f, 0f,
        0f, s, 0f, 0f,
        0f, 0f, s, 0f,
        0f, 0f, 0f, 1f
    )

    /**
     * 离轴移轴透视投影矩阵（1:1 复刻 kiri_real_2.html 的 offAxisPersp）。
     */
    fun offAxisPerspective(
        fyScale: Float,
        appW: Float,
        appH: Float,
        near: Float,
        far: Float,
        ndcOffX: Float,
        ndcOffY: Float
    ): FloatArray {
        val nf = 1f / (near - far)
        val px = fyScale * (appH / appW)
        return floatArrayOf(
            px, 0f, 0f, 0f,
            0f, fyScale, 0f, 0f,
            -ndcOffX, -ndcOffY, (far + near) * nf, -1f,
            0f, 0f, 2f * far * near * nf, 0f
        )
    }

    /**
     * 将 3D 世界坐标投影到 2D 像素坐标 (x, y, ndcZ)。
     */
    fun project(mvp: FloatArray, p: FloatArray, width: Float, height: Float): FloatArray {
        val x = mvp[0] * p[0] + mvp[4] * p[1] + mvp[8] * p[2] + mvp[12]
        val y = mvp[1] * p[0] + mvp[5] * p[1] + mvp[9] * p[2] + mvp[13]
        val z = mvp[2] * p[0] + mvp[6] * p[1] + mvp[10] * p[2] + mvp[14]
        val cw = (mvp[3] * p[0] + mvp[7] * p[1] + mvp[11] * p[2] + mvp[15]).let {
            if (kotlin.math.abs(it) < 1e-6f) 1f else it
        }
        return floatArrayOf(
            (x / cw * 0.5f + 0.5f) * width,
            (0.5f - y / cw * 0.5f) * height,
            z / cw
        )
    }

    fun rotVec(v: FloatArray, axis: FloatArray, rad: Float): FloatArray {
        val c = cos(rad)
        val s = sin(rad)
        val len = sqrt(axis[0] * axis[0] + axis[1] * axis[1] + axis[2] * axis[2]).let {
            if (it < 1e-7f) 1f else it
        }
        val ux = axis[0] / len; val uy = axis[1] / len; val uz = axis[2] / len
        val dot = v[0] * ux + v[1] * uy + v[2] * uz
        val cx = uy * v[2] - uz * v[1]
        val cy = uz * v[0] - ux * v[2]
        val cz = ux * v[1] - uy * v[0]
        return floatArrayOf(
            v[0] * c + cx * s + ux * dot * (1f - c),
            v[1] * c + cy * s + uy * dot * (1f - c),
            v[2] * c + cz * s + uz * dot * (1f - c)
        )
    }
}

/**
 * 90° 精确整数旋转群操作（零浮点漂移）。
 * 3×3 旋转矩阵按行主序 IntArray(9) 存储。
 */
object IntOrtho {
    fun identity(): IntArray = intArrayOf(
        1, 0, 0,
        0, 1, 0,
        0, 0, 1
    )

    /**
     * 计算绕标准面外法线顺时针转 turns*90° 的 3×3 整数旋转矩阵。
     * 公式：R(u, θ) v = v*cosθ + (u × v)*sinθ + u*(u·v)*(1-cosθ)
     * 顺时针 90° 对应 θ = -π/2 (cos=0, sin=-1)
     * 180° 对应 θ = -π (cos=-1, sin=0)
     * 逆时针 90° 对应 θ = +π/2 (cos=0, sin=+1)
     */
    fun faceRotationMat(face: Face, turns: Int): IntArray {
        val t = ((turns % 4) + 4) % 4
        if (t == 0) return identity()
        val cosT = when (t) {
            1, 3 -> 0
            2 -> -1
            else -> 1
        }
        val sinT = when (t) {
            1 -> -1
            3 -> 1
            else -> 0
        }
        val ux = face.ax; val uy = face.ay; val uz = face.az
        val oneMinusC = 1 - cosT
        // R[r][c] = cosT * delta + sinT * [u]_x + (1-cosT) * u_r * u_c
        return intArrayOf(
            cosT + oneMinusC * ux * ux,       oneMinusC * ux * uy - sinT * uz, oneMinusC * ux * uz + sinT * uy,
            oneMinusC * uy * ux + sinT * uz,  cosT + oneMinusC * uy * uy,      oneMinusC * uy * uz - sinT * ux,
            oneMinusC * uz * ux - sinT * uy,  oneMinusC * uz * uy + sinT * ux, cosT + oneMinusC * uz * uz
        )
    }

    fun mulMat(a: IntArray, b: IntArray): IntArray {
        val o = IntArray(9)
        for (r in 0..2) {
            for (c in 0..2) {
                o[r * 3 + c] =
                    a[r * 3] * b[c] +
                    a[r * 3 + 1] * b[3 + c] +
                    a[r * 3 + 2] * b[6 + c]
            }
        }
        return o
    }

    fun mulVec(m: IntArray, vx: Int, vy: Int, vz: Int): IntArray = intArrayOf(
        m[0] * vx + m[1] * vy + m[2] * vz,
        m[3] * vx + m[4] * vy + m[5] * vz,
        m[6] * vx + m[7] * vy + m[8] * vz
    )

    /**
     * 转置矩阵（即正交矩阵的逆）乘以向量，用于将世界法线映回块体局部法线。
     */
    fun mulTransposeVec(m: IntArray, vx: Int, vy: Int, vz: Int): IntArray = intArrayOf(
        m[0] * vx + m[3] * vy + m[6] * vz,
        m[1] * vx + m[4] * vy + m[7] * vz,
        m[2] * vx + m[5] * vy + m[8] * vz
    )

    /**
     * 全部 24 个右手正交旋转矩阵（用于重建 3D 块体姿态与 Void 24 向旋转枚举）。
     */
    val ALL_24_ROTATIONS: List<IntArray> by lazy {
        val list = ArrayList<IntArray>(24)
        val basis = arrayOf(
            intArrayOf(1, 0, 0), intArrayOf(-1, 0, 0),
            intArrayOf(0, 1, 0), intArrayOf(0, -1, 0),
            intArrayOf(0, 0, 1), intArrayOf(0, 0, -1)
        )
        for (xCol in basis) {
            for (yCol in basis) {
                if (xCol[0] * yCol[0] + xCol[1] * yCol[1] + xCol[2] * yCol[2] != 0) continue
                val zCol = intArrayOf(
                    xCol[1] * yCol[2] - xCol[2] * yCol[1],
                    xCol[2] * yCol[0] - xCol[0] * yCol[2],
                    xCol[0] * yCol[1] - xCol[1] * yCol[0]
                )
                // 行主序存储，列分别为 xCol, yCol, zCol
                list.add(
                    intArrayOf(
                        xCol[0], yCol[0], zCol[0],
                        xCol[1], yCol[1], zCol[1],
                        xCol[2], yCol[2], zCol[2]
                    )
                )
            }
        }
        list
    }
}
