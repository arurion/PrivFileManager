// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.util

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * API 31未満向けの高度ガラス後方互換(5.5.9)。
 *
 * GLSurfaceView/TextureViewを重ねるとタッチ処理とスクロール性能を壊すため、
 * 静的な面(ヘッダー・ドロワー・パネル等)の分だけEGLのオフスクリーン
 * (pbuffer)で1回描いてBitmap化し、通常のDrawableとして貼る。
 * 背後のぼかしはRenderEffectなしではできないので、そこは寄せられない。
 * 代わりに屈折っぽい帯の歪み・反射・粒状感・縁のフレネル光を
 * フラグメントシェーダーで描く。失敗したらnullを返し軽量ガラスへ縮退する。
 */
object GlassGlRenderer {

    fun render(
        width: Int,
        height: Int,
        tintR: Float, tintG: Float, tintB: Float, alpha: Float,
        radius: Float,
        dark: Boolean
    ): Bitmap? {
        if (width <= 0 || height <= 0) return null
        val scale = minOf(1f, 1024f / maxOf(width, height))
        val w = (width * scale).toInt().coerceAtLeast(1)
        val h = (height * scale).toInt().coerceAtLeast(1)
        var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var context: EGLContext = EGL14.EGL_NO_CONTEXT
        var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        return try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) return null
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null
            val configAttribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(
                    display, configAttribs, 0, configs, 0, 1, numConfigs, 0
                ) || numConfigs[0] == 0
            ) return null
            val config = configs[0] ?: return null
            context = EGL14.eglCreateContext(
                display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
            )
            if (context == EGL14.EGL_NO_CONTEXT) return null
            surface = EGL14.eglCreatePbufferSurface(
                display, config,
                intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE), 0
            )
            if (surface == EGL14.EGL_NO_SURFACE) return null
            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return null

            val program = buildProgram() ?: return null
            GLES20.glViewport(0, 0, w, h)
            GLES20.glClearColor(0f, 0f, 0f, 0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)
            GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "size"), w.toFloat(), h.toFloat())
            GLES20.glUniform4f(
                GLES20.glGetUniformLocation(program, "tint"), tintR, tintG, tintB, alpha
            )
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "radius"), radius * scale)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "dark"), if (dark) 1f else 0f)
            val verts = floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f)
            val buffer = ByteBuffer.allocateDirect(verts.size * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                    put(verts); position(0)
                }
            val posLoc = GLES20.glGetAttribLocation(program, "pos")
            GLES20.glEnableVertexAttribArray(posLoc)
            GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, buffer)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3)
            GLES20.glFinish()

            val pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
            GLES20.glDeleteProgram(program)
            // GLは下原点なので上下反転してBitmap化する
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val row = ByteArray(w * 4)
            val flipped = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            for (y in 0 until h) {
                pixels.position((h - 1 - y) * w * 4)
                pixels.get(row)
                flipped.put(row)
            }
            flipped.position(0)
            bmp.copyPixelsFromBuffer(flipped)
            bmp
        } catch (e: Throwable) {
            null
        } finally {
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(
                    display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT
                )
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
            }
        }
    }

    private fun buildProgram(): Int? {
        fun shader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val status = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, status, 0)
            return if (status[0] == GLES20.GL_TRUE) s else 0
        }
        val vs = shader(GLES20.GL_VERTEX_SHADER, VERT)
        val fs = shader(GLES20.GL_FRAGMENT_SHADER, FRAG)
        if (vs == 0 || fs == 0) return null
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return if (status[0] == GLES20.GL_TRUE) program else null
    }

    private const val VERT = """
        attribute vec2 pos;
        void main() { gl_Position = vec4(pos, 0.0, 1.0); }
    """

    // AGSL版と同じ意図のGLSL ES 1.00版。背後のぼかしだけは無い。
    private const val FRAG = """
        precision mediump float;
        uniform vec2 size;
        uniform vec4 tint;
        uniform float radius;
        uniform float dark;

        float hash(vec2 p) {
            return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453);
        }
        float roundedBox(vec2 p, vec2 b, float r) {
            vec2 q = abs(p) - b + r;
            return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
        }
        void main() {
            vec2 coord = vec2(gl_FragCoord.x, size.y - gl_FragCoord.y);
            vec2 uv = coord / size;
            float d = roundedBox(coord - size * 0.5, size * 0.5, radius);
            float mask = 1.0 - smoothstep(-0.75, 0.75, d);
            if (mask <= 0.0) { gl_FragColor = vec4(0.0); return; }

            float lum = dot(tint.rgb, vec3(0.299, 0.587, 0.114));
            vec3 col = clamp(lum + (tint.rgb - lum) * 1.45, 0.0, 1.0);
            col = mix(col, vec3(1.0), (1.0 - uv.y) * mix(0.20, 0.10, dark));
            col = mix(col, col * vec3(0.72, 0.86, 1.08), uv.y * 0.55);
            col *= mix(1.16, 0.80, uv.y);
            col *= mix(1.03, 1.0, dark);

            float glow = exp(-2.6 * length((uv - vec2(0.18, -0.25)) * vec2(1.0, 1.6)));
            col += glow * mix(0.22, 0.11, dark);

            // 屈折っぽく帯を歪ませる
            float warp = sin(uv.y * 9.0 + uv.x * 3.0) * 0.012
                       + sin(uv.x * 14.0) * 0.006;
            float bandPos = uv.x * 0.72 + uv.y * 0.28 + warp;
            // Aero風の斜め反射帯ペア: 広い帯+寄り添う細い筋
            float band = exp(-42.0 * pow(bandPos - 0.34, 2.0));
            col += band * mix(0.17, 0.09, dark);
            float stripe = exp(-420.0 * pow(bandPos - 0.455, 2.0));
            col += stripe * mix(0.20, 0.11, dark);
            float band2 = exp(-90.0 * pow(bandPos - 0.80, 2.0));
            col += band2 * mix(0.08, 0.045, dark);

            // コースティクス風の淡い光の溜まり
            float caustic = pow(abs(sin(uv.x * 12.0 + sin(uv.y * 8.0) * 1.6)
                                  * sin(uv.y * 10.0 + sin(uv.x * 6.0) * 1.4)), 3.0);
            col += caustic * mix(0.05, 0.025, dark);

            // 縁のフレネル光と色収差
            float edge = smoothstep(14.0, 0.0, -d);
            col += edge * mix(0.10, 0.06, dark);
            col.r += edge * 0.03;
            col.b += edge * 0.05;

            float grain = hash(floor(coord)) - 0.5;
            col += grain * 0.04;

            // 内側の影と面取り
            float innerBottom = smoothstep(18.0, 0.0, size.y - coord.y);
            float innerRight = smoothstep(14.0, 0.0, size.x - coord.x);
            col *= 1.0 - innerBottom * mix(0.20, 0.26, dark);
            col *= 1.0 - innerRight * mix(0.12, 0.16, dark);
            float innerLeft = smoothstep(10.0, 0.0, coord.x);
            col += innerLeft * mix(0.06, 0.03, dark);

            float a = tint.a * mask;
            a = max(a, (band * 0.30 + stripe * 0.38) * mask);
            float topEdge = 1.0 - smoothstep(0.0, 2.0, coord.y);
            col = mix(col, vec3(1.0), topEdge * mix(0.38, 0.20, dark));
            a = max(a, topEdge * 0.55 * mask);
            gl_FragColor = vec4(col * a, a);
        }
    """
}
