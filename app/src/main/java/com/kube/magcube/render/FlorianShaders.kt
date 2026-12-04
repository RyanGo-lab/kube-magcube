package com.kube.magcube.render

import android.opengl.GLES30

/**
 * 1:1 直译 kiri_real_2.html 解析级 Florian Cut SDF 着色器至 GLSL ES 3.00。
 * 保持：零黑边赛级 6 色纯色注塑本体、非对称 Florian 大圆角、深炭黑机械内腔、
 * 3D 深石墨/冷银磁力球轴、赛级微润雾面 vs 旗舰 UV 高光、零地面阴影、零运动残影。
 */
object FlorianShaders {

    const val VERTEX_SHADER_ES30 = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNorm;
layout(location = 2) in vec2 aUv;
layout(location = 3) in float aFace;

uniform mat4 uMVP;
uniform mat4 uModel;

out vec3 vWPos;
out vec3 vWNorm;
out vec2 vUv;
out float vFace;

void main() {
    vec4 wp = uModel * vec4(aPos, 1.0);
    vWPos = wp.xyz;
    vWNorm = mat3(uModel) * aNorm;
    vUv = aUv;
    vFace = aFace;
    gl_Position = uMVP * vec4(aPos, 1.0);
}
"""

    const val FRAGMENT_SHADER_ES30 = """#version 300 es
precision highp float;

in vec3 vWPos;
in vec3 vWNorm;
in vec2 vUv;
in float vFace;

uniform mat4 uModel;
uniform vec3 uCamPos;
uniform float uAlpha;
uniform float uFinish;
uniform vec3 uC0, uC1, uC2, uC3, uC4, uC5;
uniform vec4 uR0, uR1, uR2, uR3, uR4, uR5;

out vec4 fragColor;

float sdRoundBox4(vec2 p, vec2 b, vec4 r) {
    r.xy = (p.x > 0.0) ? r.xy : r.zw;
    r.x  = (p.y > 0.0) ? r.x  : r.y;
    vec2 q = abs(p) - b + r.x;
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r.x;
}

float softbox(vec3 R, float sharp) {
    float s1 = smoothstep(mix(0.45, 0.78, sharp), mix(0.88, 0.96, sharp), dot(R, normalize(vec3(0.46, 0.85, 0.54)))) * mix(0.20, 0.65, sharp);
    float s2 = smoothstep(mix(0.50, 0.82, sharp), mix(0.92, 0.97, sharp), dot(R, normalize(vec3(-0.62, 0.48, 0.58)))) * mix(0.12, 0.34, sharp);
    return s1 + s2;
}

void main() {
    vec3 N = normalize(vWNorm);
    vec3 V = normalize(uCamPos - vWPos);
    vec3 L1 = normalize(vec3(0.48, 0.88, 0.68));
    vec3 L2 = normalize(vec3(-0.58, -0.25, 0.58));
    int fi = int(vFace + 0.5);

    // 3D 深石墨 / 冷银磁力球轴
    if (fi >= 7) {
        vec3 R = reflect(-V, N);
        float ndl = max(dot(N, L1), 0.0);
        float sb = softbox(R, 0.85);
        if (fi == 7) {
            vec3 gr = mix(vec3(0.08, 0.09, 0.115), vec3(0.22, 0.25, 0.30), ndl) + vec3(0.55) * sb;
            fragColor = vec4(clamp(gr, 0.0, 1.0), uAlpha);
        } else if (fi == 8) {
            vec3 ag = mix(vec3(0.36, 0.40, 0.46), vec3(0.76, 0.80, 0.86), ndl) + vec3(0.95) * sb;
            fragColor = vec4(clamp(ag, 0.0, 1.0), uAlpha);
        } else {
            vec3 ring = mix(vec3(0.11, 0.13, 0.16), vec3(0.26, 0.29, 0.34), ndl) + vec3(0.45) * sb;
            fragColor = vec4(clamp(ring, 0.0, 1.0), uAlpha);
        }
        return;
    }

    vec3 col = vec3(-1.0);
    vec4 cr  = vec4(0.18);
    vec3 lT = vec3(0.0, 0.0, -1.0);
    vec3 lB = vec3(0.0, 1.0, 0.0);
    if (fi == 0)      { col = uC0; cr = uR0; lT = vec3(0.0, 0.0, -1.0); lB = vec3(0.0, 1.0, 0.0); }
    else if (fi == 1) { col = uC1; cr = uR1; lT = vec3(0.0, 0.0, 1.0);  lB = vec3(0.0, 1.0, 0.0); }
    else if (fi == 2) { col = uC2; cr = uR2; lT = vec3(1.0, 0.0, 0.0);  lB = vec3(0.0, 0.0, -1.0); }
    else if (fi == 3) { col = uC3; cr = uR3; lT = vec3(1.0, 0.0, 0.0);  lB = vec3(0.0, 0.0, 1.0); }
    else if (fi == 4) { col = uC4; cr = uR4; lT = vec3(1.0, 0.0, 0.0);  lB = vec3(0.0, 1.0, 0.0); }
    else if (fi == 5) { col = uC5; cr = uR5; lT = vec3(-1.0, 0.0, 0.0); lB = vec3(0.0, 1.0, 0.0); }

    vec2 p = vUv * 2.0 - 1.0;

    // 块体深石墨丝绒内腔面（无棋盘格纹，柔和纵深暗角渐变）
    if (col.r < 0.0) {
        float ndl = max(dot(N, L1), 0.0);
        float vignette = smoothstep(0.25, 1.35, length(p));
        vec3 innerBase = mix(vec3(0.115, 0.125, 0.148), vec3(0.175, 0.190, 0.220), ndl);
        vec3 innerCol = innerBase * mix(1.0, 0.72, vignette);
        fragColor = vec4(innerCol, uAlpha);
        return;
    }

    vec2 bSize = vec2(0.985);
    float d = sdRoundBox4(p, bSize, cr);

    vec2 e = vec2(0.015, 0.0);
    vec2 grad = normalize(vec2(
        sdRoundBox4(p + e.xy, bSize, cr) - sdRoundBox4(p - e.xy, bSize, cr),
        sdRoundBox4(p + e.yx, bSize, cr) - sdRoundBox4(p - e.yx, bSize, cr)
    ) + 1e-5);
    vec3 T = normalize(mat3(uModel) * lT);
    vec3 B = normalize(mat3(uModel) * lB);
    float bevelBand = smoothstep(-0.18, 0.015, d);
    vec3 nPert = normalize(N + (T * grad.x + B * grad.y) * (bevelBand * 0.62));

    float capMask = 1.0 - smoothstep(-0.010, 0.010, d);
    float cavityAO = smoothstep(0.0, 0.12, d);
    vec3 cavityCol = mix(vec3(0.13, 0.145, 0.175), vec3(0.075, 0.085, 0.105), cavityAO);

    float ndl1 = max(dot(nPert, L1), 0.0);
    float ndl2 = max(dot(nPert, L2), 0.0) * 0.24;
    float hemi = mix(0.80, 1.06, nPert.y * 0.5 + 0.5);
    float diff = mix(0.76, 1.04, smoothstep(0.0, 0.78, ndl1)) + ndl2;
    float contactAO = 1.0 - smoothstep(-0.15, 0.01, d) * 0.10;

    vec3 sss = col * col * (1.0 - ndl1) * 0.14;
    vec3 baseLit = col * (diff * 0.82 + hemi * 0.20) * contactAO + sss;

    vec3 R = reflect(-V, nPert);
    vec3 H = normalize(L1 + V);
    float specMatte = pow(max(dot(nPert, H), 0.0), 16.0) * 0.16 * (1.0 - uFinish);
    float specUV    = pow(max(dot(nPert, H), 0.0), 58.0) * 0.58 * uFinish;
    float sbRef     = softbox(R, uFinish) * mix(0.32, 0.62, uFinish);
    float fresnel   = pow(1.0 - max(dot(nPert, V), 0.0), 3.4) * mix(0.12, 0.28, uFinish);

    vec3 capFinal = baseLit + vec3(1.0) * (specMatte + specUV + sbRef) + vec3(0.95, 0.97, 1.0) * fresnel;
    vec3 finalCol = mix(cavityCol, capFinal, capMask);

    fragColor = vec4(clamp(finalCol, 0.0, 1.0), uAlpha);
}
"""

    fun compileProgram(): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER_ES30)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, FRAGMENT_SHADER_ES30)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(prog)
            GLES30.glDeleteProgram(prog)
            throw IllegalStateException("GLSL program link failed: $log")
        }
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw IllegalStateException("GLSL shader compile failed ($type): $log")
        }
        return shader
    }
}
