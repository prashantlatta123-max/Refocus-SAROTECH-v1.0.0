package com.sarotech.refocus.engine

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import kotlin.math.min

class BokehRenderer {

    private val glExecutor = Executors.newSingleThreadExecutor()
    private val glDispatcher = glExecutor.asCoroutineDispatcher()

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var maxTexSize = 4096
    private var initialized = false

    private val vertexData: FloatBuffer = ByteBuffer.allocateDirect(4 * 4 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer().apply {
            put(
                floatArrayOf(
                    -1f, -1f, 0f, 0f,
                     1f, -1f, 1f, 0f,
                    -1f,  1f, 0f, 1f,
                     1f,  1f, 1f, 1f
                )
            )
            position(0)
        }

    suspend fun render(
        source: Bitmap,
        depthMap: Bitmap,
        params: RefocusParams
    ): Bitmap = withContext(glDispatcher) {
        if (!initialized) initGl()
        if (program == 0) return@withContext source.copy(Bitmap.Config.ARGB_8888, false)

        val safeScale = min(1f, maxTexSize.toFloat() / maxOf(source.width, source.height).coerceAtLeast(1))
        val workingSrc = if (safeScale < 1f) {
            Bitmap.createScaledBitmap(
                source,
                (source.width * safeScale).toInt().coerceAtLeast(1),
                (source.height * safeScale).toInt().coerceAtLeast(1),
                true
            )
        } else source

        val w = workingSrc.width
        val h = workingSrc.height

        val imgTex = uploadTexture(workingSrc)
        val depthTex = uploadTexture(depthMap)

        val fbo = IntArray(1)
        val outTex = IntArray(1)
        GLES30.glGenFramebuffers(1, fbo, 0)
        GLES30.glGenTextures(1, outTex, 0)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, outTex[0])
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, w, h, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, outTex[0], 0
        )
        GLES30.glViewport(0, 0, w, h)
        GLES30.glUseProgram(program)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, imgTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uImage"), 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uDepth"), 1)

        GLES30.glUniform2f(GLES30.glGetUniformLocation(program, "uTexelSize"), 1f / w, 1f / h)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uFocusDepth"), params.focusDepth)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uAperture"), params.currentFStop)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uLensType"), params.lensProfile.id)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uBladeMode"), params.bladeShape.id)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uBloom"), params.highlightBloom)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uCatsEye"), params.catsEye)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uForegroundBlur"), if (params.foregroundBlur) 1 else 0)
        GLES30.glUniform4f(
            GLES30.glGetUniformLocation(program, "uFgGrade"),
            params.fgGrade.exposure, params.fgGrade.contrast, params.fgGrade.warmth, params.fgGrade.saturation
        )
        GLES30.glUniform4f(
            GLES30.glGetUniformLocation(program, "uBgGrade"),
            params.bgGrade.exposure, params.bgGrade.contrast, params.bgGrade.warmth, params.bgGrade.saturation
        )
        GLES30.glUniform4f(
            GLES30.glGetUniformLocation(program, "uFilm"),
            params.filmGrain, params.vignette, params.halation, params.clarity
        )
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uShowDepth"), if (params.showDepthMap) 1 else 0)

        vertexData.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, vertexData)
        vertexData.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, vertexData)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        val pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
        pixels.rewind()

        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        result.copyPixelsFromBuffer(pixels)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glDeleteTextures(3, intArrayOf(imgTex, depthTex, outTex[0]), 0)
        GLES30.glDeleteFramebuffers(1, fbo, 0)
        if (workingSrc !== source) workingSrc.recycle()
        result
    }

    private fun uploadTexture(bitmap: Bitmap): Int {
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        return tex[0]
    }

    private fun initGl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        val es3Attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, 0x0040,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        EGL14.eglChooseConfig(eglDisplay, es3Attribs, 0, configs, 0, 1, numConfigs, 0)
        if (numConfigs[0] == 0 || configs[0] == null) {
            val es2Fallback = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE
            )
            EGL14.eglChooseConfig(eglDisplay, es2Fallback, 0, configs, 0, 1, numConfigs, 0)
        }
        val chosen = configs[0] ?: return

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, chosen, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)

        val surfAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreatePbufferSurface(eglDisplay, chosen, surfAttribs, 0)
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)

        val maxArr = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxArr, 0)
        if (maxArr[0] > 0) maxTexSize = min(maxArr[0], 4096)

        program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        initialized = true
    }

    private fun buildProgram(vs: String, fs: String): Int {
        val vShader = compileShader(GLES30.GL_VERTEX_SHADER, vs)
        val fShader = compileShader(GLES30.GL_FRAGMENT_SHADER, fs)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vShader)
        GLES30.glAttachShader(prog, fShader)
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(vShader)
        GLES30.glDeleteShader(fShader)
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        return shader
    }

    fun release() {
        glExecutor.execute {
            if (initialized) {
                GLES30.glDeleteProgram(program)
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(eglDisplay, eglSurface)
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
                initialized = false
            }
        }
        glExecutor.shutdown()
    }

    companion object {
        private const val VERTEX_SHADER = """#version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUv;
            out vec2 vUv;
            void main() {
                vUv = aUv;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """

        private const val FRAGMENT_SHADER = """#version 300 es
            precision highp float;

            in vec2 vUv;
            out vec4 fragColor;

            uniform sampler2D uImage;
            uniform sampler2D uDepth;
            uniform vec2 uTexelSize;
            uniform float uFocusDepth;
            uniform float uAperture;
            uniform int uLensType;
            uniform int uBladeMode;
            uniform float uBloom;
            uniform float uCatsEye;
            uniform int uForegroundBlur;
            uniform vec4 uFgGrade;
            uniform vec4 uBgGrade;
            uniform vec4 uFilm;
            uniform int uShowDepth;

            vec3 toLinear(vec3 c) { return pow(max(c, vec3(1e-5)), vec3(2.2)); }
            vec3 toSrgb(vec3 c)   { return pow(max(c, vec3(1e-5)), vec3(1.0 / 2.2)); }
            float luma(vec3 c)    { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

            float computeCoC(float d) {
                float diff = d - uFocusDepth;
                if (uForegroundBlur == 0 && diff > 0.0) diff = 0.0;
                float apertureFactor = clamp((16.0 - uAperture) / 14.6, 0.0, 1.0);
                float strength = pow(max(apertureFactor, 1e-4), 1.35);
                if (apertureFactor < 0.005) strength = 0.0;
                float lensBoost = (uLensType == 1) ? 1.35 : (uLensType == 2 ? 1.10 : 1.0);
                float deadzone = 0.045;
                float coc = max(abs(diff) - deadzone, 0.0) / (1.0 - deadzone);
                return clamp(coc * strength * lensBoost, 0.0, 1.0);
            }

            float bladeWeight(vec2 p) {
                if (uBladeMode == 0) return 1.0;
                float n = (uBladeMode == 1) ? 6.0 : 8.0;
                float a = atan(p.y, p.x);
                float r = length(p);
                float sector = 6.2831853 / n;
                float polyR = cos(sector * 0.5) / cos(mod(a + sector * 0.5, sector) - sector * 0.5);
                return smoothstep(polyR * 1.02, polyR * 0.85, r);
            }

            vec3 applyGrade(vec3 c, vec4 g) {
                c *= exp2(g.x * 1.2);
                c = (c - 0.5) * (1.0 + g.y) + 0.5;
                c.r += g.z * 0.14;
                c.b -= g.z * 0.14;
                float l = luma(c);
                c = mix(vec3(l), c, 1.0 + g.w);
                return clamp(c, 0.0, 1.0);
            }

            float hash12(vec2 p) {
                vec3 p3 = fract(vec3(p.xyx) * 0.1031);
                p3 += dot(p3, p3.yzx + 33.33);
                return fract((p3.x + p3.y) * p3.z);
            }

            void main() {
                float centerDepth = texture(uDepth, vUv).r;
                if (uShowDepth == 1) {
                    float focusBand = 1.0 - smoothstep(0.0, 0.04, abs(centerDepth - uFocusDepth));
                    vec3 dCol = mix(vec3(centerDepth), vec3(0.83, 0.69, 0.22), focusBand * 0.75);
                    fragColor = vec4(dCol, 1.0);
                    return;
                }

                float centerCoC = computeCoC(centerDepth);
                float maxRadius = min(1.0 / uTexelSize.x, 1.0 / uTexelSize.y) * 0.032;
                float blurRadius = centerCoC * maxRadius;

                vec3 centerSrgb = texture(uImage, vUv).rgb;
                vec3 accum = toLinear(centerSrgb);
                float totalWeight = 1.0;

                if (blurRadius > 0.65) {
                    const int SAMPLES = 48;
                    const float GOLDEN_ANGLE = 2.39996323;
                    vec2 fromCenter = vUv - 0.5;
                    float edgeDist = length(fromCenter);

                    for (int i = 1; i <= SAMPLES; i++) {
                        float fi = float(i);
                        float rNorm = sqrt(fi / float(SAMPLES));
                        float theta = fi * GOLDEN_ANGLE;

                        vec2 unitOffset = vec2(cos(theta), sin(theta)) * rNorm;

                        if (uLensType == 3 && edgeDist > 0.05) {
                            vec2 tang = normalize(vec2(-fromCenter.y, fromCenter.x));
                            vec2 rad = normalize(fromCenter);
                            float swirl = clamp(edgeDist * 1.4, 0.0, 1.0);
                            unitOffset = tang * (dot(unitOffset, tang) * (1.0 + 0.55 * swirl))
                                       + rad  * (dot(unitOffset, rad)  * (1.0 - 0.45 * swirl));
                        }

                        if (uCatsEye > 0.01 && edgeDist > 0.12) {
                            vec2 radDir = normalize(fromCenter);
                            float align = dot(unitOffset, radDir);
                            if (abs(align) > (1.0 - uCatsEye * edgeDist * 0.9)) continue;
                        }

                        float bW = bladeWeight(unitOffset);
                        if (bW < 0.05) continue;

                        vec2 sampleUv = clamp(vUv + unitOffset * blurRadius * uTexelSize, 0.001, 0.999);
                        float sampleDepth = texture(uDepth, sampleUv).r;
                        float sampleCoC = computeCoC(sampleDepth);

                        float depthLeakGuard = (sampleDepth > centerDepth + 0.06 && sampleCoC < centerCoC * 0.6)
                            ? 0.08 : 1.0;

                        vec3 sLin = toLinear(texture(uImage, sampleUv).rgb);
                        float hi = smoothstep(0.55, 1.0, luma(sLin));
                        float w = bW * depthLeakGuard * (1.0 + hi * uBloom * 4.2);

                        if (uLensType == 2 && rNorm > 0.78) {
                            w *= 1.15;
                        }

                        accum += sLin * w;
                        totalWeight += w;
                    }
                }

                vec3 color = toSrgb(accum / totalWeight);

                if (uFilm.w > 0.01 && centerCoC < 0.25) {
                    vec3 blurLocal = (
                        texture(uImage, vUv + vec2(uTexelSize.x, 0.0)).rgb +
                        texture(uImage, vUv - vec2(uTexelSize.x, 0.0)).rgb +
                        texture(uImage, vUv + vec2(0.0, uTexelSize.y)).rgb +
                        texture(uImage, vUv - vec2(0.0, uTexelSize.y)).rgb
                    ) * 0.25;
                    float focusMask = 1.0 - smoothstep(0.0, 0.25, centerCoC);
                    color = clamp(color + (color - blurLocal) * uFilm.w * 0.85 * focusMask, 0.0, 1.0);
                }

                float bgMask = smoothstep(0.06, 0.35, abs(centerDepth - uFocusDepth));
                vec3 fgGraded = applyGrade(color, uFgGrade);
                vec3 bgGraded = applyGrade(color, uBgGrade);
                color = mix(fgGraded, bgGraded, bgMask);

                if (uFilm.z > 0.01) {
                    float hMask = smoothstep(0.75, 1.0, luma(color));
                    color += vec3(0.18, 0.06, 0.02) * hMask * uFilm.z;
                }

                if (uFilm.y > 0.01) {
                    float d = length(vUv - 0.5);
                    float vig = smoothstep(0.85, 0.25, d);
                    color *= mix(1.0, vig, uFilm.y * 0.75);
                }

                if (uFilm.x > 0.01) {
                    float n = (hash12(gl_FragCoord.xy) - 0.5) * uFilm.x * 0.16;
                    color += vec3(n);
                }

                fragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
            }
        """
    }
}
