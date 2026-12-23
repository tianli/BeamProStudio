package com.beampro.studio.gl

import android.opengl.GLES30
import android.util.Log

object BokehShaders {
    private const val TAG = "BokehShaders"

    const val VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aUv;
uniform vec2 uScale;
uniform vec2 uUvOffset;
uniform vec2 uUvScale;
out vec2 vUv;
void main() {
    gl_Position = vec4(aPos * uScale, 0.0, 1.0);
    vUv = uUvOffset + aUv * uUvScale;
}
"""

    const val FRAGMENT_SHADER = """#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uTexOrig;
uniform sampler2D uTexPolished;
uniform sampler2D uTexDisp;

uniform vec2 uTexSize;
uniform int uViewMode;       // 0=Final, 1=Split, 2=Orig, 3=HDR, 4=Depth
uniform int uPhysicalMode;   // 1=Physical 50mm thin-lens, 0=Manual
uniform float uFocalMm;
uniform float uFStop;
uniform float uManualBlurPx;
uniform int uBokehStyle;     // 0=Creamy, 1=Circular, 2=7-Blade
uniform float uFocusLo;
uniform float uFocusHi;
uniform float uDispMin;
uniform float uDispRange;
uniform float uDispP02;
uniform float uDispP98;
uniform float uHighlightPop;
uniform float uSubjectPop;
uniform float uSplitPos;
uniform vec3 uBgColor;

const float GOLDEN_ANGLE = 2.39996323;
const int NUM_TAPS = 36;

float readDisp(vec2 uv) {
    vec2 rg = texture(uTexDisp, uv).rg;
    return (rg.r + rg.g * (1.0 / 255.0)) * uDispRange + uDispMin;
}

float signedCocPx(float d) {
    float bgDist = max(0.0, uFocusLo - d);
    float fgDist = max(0.0, d - uFocusHi);
    float capPx = 48.0 * (uTexSize.x / 1600.0);
    if (uPhysicalMode == 1) {
        // Exact thin-lens optical radius for Beam Pro 50mm stereo baseline:
        // r = (focalMm / (2 * fStop * 50mm)) * |d - dFocus|
        float kOpt = (uFocalMm / max(0.6, uFStop)) * 0.01;
        float cBg = clamp(kOpt * bgDist, 0.0, capPx);
        float cFg = clamp(kOpt * fgDist, 0.0, capPx * 0.85);
        return cBg - cFg;
    } else {
        float dSpan = max(8.0, uDispP98 - uDispP02);
        float cBg = clamp(bgDist / (dSpan * 0.65), 0.0, 1.0) * uManualBlurPx;
        float cFg = clamp(fgDist / (dSpan * 0.65), 0.0, 1.0) * (uManualBlurPx * 0.85);
        return cBg - cFg;
    }
}

vec3 infernoColor(float t) {
    t = clamp(t, 0.0, 1.0);
    vec3 c0 = vec3(0.001, 0.000, 0.014);
    vec3 c1 = vec3(0.341, 0.062, 0.429);
    vec3 c2 = vec3(0.735, 0.215, 0.330);
    vec3 c3 = vec3(0.978, 0.557, 0.035);
    vec3 c4 = vec3(0.988, 0.998, 0.645);
    if (t < 0.25) return mix(c0, c1, t * 4.0);
    if (t < 0.50) return mix(c1, c2, (t - 0.25) * 4.0);
    if (t < 0.75) return mix(c2, c3, (t - 0.50) * 4.0);
    return mix(c3, c4, (t - 0.75) * 4.0);
}

float heptagonScale(float theta) {
    const float sector = 0.8975979; // 2*pi/7
    float phi = mod(theta, sector) - 0.5 * sector;
    return cos(0.5 * sector) / max(0.5, cos(phi));
}

void main() {
    if (vUv.x < 0.0 || vUv.x > 1.0 || vUv.y < 0.0 || vUv.y > 1.0) {
        fragColor = vec4(uBgColor, 1.0);
        return;
    }
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));

    if (uViewMode == 2) {
        fragColor = vec4(texture(uTexOrig, uv).rgb, 1.0);
        return;
    }
    if (uViewMode == 3) {
        fragColor = vec4(texture(uTexPolished, uv).rgb, 1.0);
        return;
    }
    if (uViewMode == 4) {
        float d = readDisp(uv);
        float normD = (d - uDispP02) / max(1.0, uDispP98 - uDispP02);
        fragColor = vec4(infernoColor(normD), 1.0);
        return;
    }
    if (uViewMode == 1 && uv.x < uSplitPos) {
        if (abs(uv.x - uSplitPos) < 1.5 / uTexSize.x) {
            fragColor = vec4(1.0);
        } else {
            fragColor = vec4(texture(uTexOrig, uv).rgb, 1.0);
        }
        return;
    }

    vec3 centerSrgb = texture(uTexPolished, uv).rgb;
    vec3 centerLin = pow(max(centerSrgb, vec3(1e-5)), vec3(2.2));
    float dCenter = readDisp(uv);
    float cocCenter = signedCocPx(dCenter);
    float absCenter = abs(cocCenter);

    // Subtle Depth-Aware Subject Pop in linear light
    float dSpan = max(6.0, uDispP98 - uDispP02);
    float offFocus = max(max(0.0, uFocusLo - dCenter), max(0.0, dCenter - uFocusHi));
    float inFocusSoft = exp(-pow(offFocus / (0.28 * dSpan), 2.0));
    float popGain = 1.0 + uSubjectPop * (inFocusSoft * 1.15 - 0.45);

    // Quick estimate of nearby max foreground blur so FG can softly bleed over BG edges
    vec2 texel = 1.0 / uTexSize;
    float maxNearFg = max(0.0, -cocCenter);
    float probeR = max(3.0, min(14.0, absCenter * 0.75 + 4.0));
    for (int k = 0; k < 6; k++) {
        float a = float(k) * 1.0471975;
        vec2 puv = clamp(uv + vec2(cos(a), sin(a)) * probeR * texel, vec2(0.0), vec2(1.0));
        float pc = signedCocPx(readDisp(puv));
        maxNearFg = max(maxNearFg, max(0.0, -pc));
    }

    float gatherR = max(absCenter, maxNearFg);
    if (gatherR < 0.5) {
        vec3 outSrgb = pow(clamp(centerLin * popGain, 0.0, 1.0), vec3(1.0 / 2.2));
        fragColor = vec4(outSrgb, 1.0);
        return;
    }

    vec3 accumRgb = centerLin;
    float accumW = 1.0;

    float centerSharp = clamp((1.6 - absCenter) / 1.2, 0.0, 1.0);
    float dThresh = max(1.5, dSpan * 0.03);

    for (int i = 1; i <= NUM_TAPS; i++) {
        float rNorm = sqrt((float(i) + 0.5) / float(NUM_TAPS));
        float theta = float(i) * GOLDEN_ANGLE;

        float rEff = rNorm;
        float radialW = 1.0;
        if (uBokehStyle == 2) {
            rEff = rNorm * heptagonScale(theta);
            radialW = 0.85 + 0.35 * (rNorm * rNorm);
        } else if (uBokehStyle == 1) {
            radialW = 0.90 + 0.25 * (rNorm * rNorm);
        } else {
            // Creamy Natural Gaussian-tapered disk
            radialW = exp(-1.15 * (rNorm * rNorm));
        }

        vec2 offsetPx = vec2(cos(theta), sin(theta)) * (gatherR * rEff);
        float tapDist = gatherR * rEff;
        vec2 suv = clamp(uv + offsetPx * texel, vec2(0.0), vec2(1.0));

        vec3 sSrgb = texture(uTexPolished, suv).rgb;
        vec3 sLin = pow(max(sSrgb, vec3(1e-5)), vec3(2.2));
        float sDisp = readDisp(suv);
        float sCoc = signedCocPx(sDisp);
        float sAbs = abs(sCoc);

        // 1) Sample's own CoC must reach this pixel
        float reach = clamp((sAbs - tapDist) * 1.3 + 0.5, 0.0, 1.0);

        // 2) Clean Foreground-Excluded Occlusion Rules:
        //    - Sharp foreground neighbor must NOT bleed into blurred background
        //    - Out-of-focus foreground neighbor CAN bleed softly over background
        //    - Background neighbor must NOT leak onto sharp foreground center
        float isFgBlur = step(0.6, -sCoc);
        float sampleCloser = smoothstep(dThresh * 0.5, dThresh * 1.8, sDisp - dCenter);
        float occOk = clamp((1.0 - sampleCloser) + isFgBlur, 0.0, 1.0);

        float sampleBehind = smoothstep(dThresh * 0.5, dThresh * 1.8, dCenter - sDisp);
        float bgLeakBlock = 1.0 - centerSharp * sampleBehind;

        // 3) Linear-light specular highlight boost for clean optical bokeh balls
        float sLuma = dot(sLin, vec3(0.299, 0.587, 0.114));
        float spec = 1.0 + uHighlightPop * pow(clamp((sLuma - 0.65) / 0.35, 0.0, 1.0), 2.0);

        float wTap = reach * occOk * bgLeakBlock * spec * radialW / (sAbs * 0.12 + 1.0);
        accumRgb += sLin * wTap;
        accumW += wTap;
    }

    vec3 finalLin = (accumRgb / max(accumW, 1e-4)) * popGain;
    vec3 outSrgb = pow(clamp(finalLin, 0.0, 1.0), vec3(1.0 / 2.2));
    fragColor = vec4(outSrgb, 1.0);
}
"""

    fun compileProgram(): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(prog)
            Log.e(TAG, "Shader link failed: $log")
            GLES30.glDeleteProgram(prog)
            throw RuntimeException("Shader link failed: $log")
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
            Log.e(TAG, "Shader compile failed: $log")
            GLES30.glDeleteShader(shader)
            throw RuntimeException("Shader compile failed: $log")
        }
        return shader
    }
}
