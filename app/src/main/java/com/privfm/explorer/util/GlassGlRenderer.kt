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
import java.nio.FloatBuffer
import java.util.Locale
import kotlin.math.roundToInt

/**
 * API 31未満向けの高度ガラス後方互換(5.5.9)。
 *
 * GLSurfaceView/TextureViewを重ねるとタッチ処理とスクロール性能を壊すため、
 * 静的な面(ヘッダー・ドロワー・パネル等)の分だけEGLのオフスクリーン
 * (pbuffer)で1回描いてBitmap化し、通常のDrawableとして貼る。
 * オーバーレイには開く瞬間の背後キャプチャをテクスチャとして渡し、
 * ぼかし(4dp)+saturate(1.35)+面取り屈折(スネルの法則、IOR 1.52、
 * 12dpベベル、3バンド色収差、弱いフレネルとBeer-Lambert吸収)を描く
 * (5.5.15)。屈折の考え方はGemini作HTMLプロトタイプから選別して
 * 取り入れたもので、斜め反射帯・GGX鏡面は採用していない。
 * 背後像が無い枠は純ティント+縦光沢だけにする。斜め反射帯は描かない。
 * 失敗したらnullを返し縮退する。
 *
 * ぼかし(5.5.19)は背後像を直接多タップでサンプルせず、FBOで
 * プリブラーを作ってから合成する。作業解像度はσで決めて適応
 * ダウンサンプリングし(段階縮小でアンチエイリアス)、分離ガウス
 * (横→縦2パス、バイリニア併合タップ)をσとベベル用の0.65σの
 * 2段掛ける。合成シェーダーは2段をブレンドして1〜3回サンプルする
 * だけなので、ぼかしを大きくしてもタップ間隔の疎サンプリングによる
 * ゴースト・円盤状の滲みが出ない。平均はsRGB値のまま行う。
 */
object GlassGlRenderer {

    private class GlTex(val id: Int, val w: Int, val h: Int, val fbo: Int = 0)

    fun render(
        width: Int,
        height: Int,
        tintR: Float, tintG: Float, tintB: Float, alpha: Float,
        radius: Float,
        dark: Boolean,
        density: Float = 1f,
        backdrop: Bitmap? = null,
        backdropOriginX: Float = 0f,
        backdropOriginY: Float = 0f,
        backdropScale: Float = 0.5f,
        params: GlassParams = GlassParams.DEFAULT
    ): Bitmap? {
        if (width <= 0 || height <= 0) return null
        // 上限512pxだと縦1920pxのドロワーは0.27倍で描いて引き伸ばすため、
        // 引き伸ばしのぼかしがカーネルの落ち方を潰し、明るい要素が
        // 円盤状に滲む(5.5.18)。静的な面を1回描くだけなので1024pxまで上げる。
        // これは合成(屈折・縁)の解像度で、ぼかしの作業解像度とは別に決める
        val scale = minOf(1f, 1024f / maxOf(width, height))
        val w = (width * scale).toInt().coerceAtLeast(1)
        val h = (height * scale).toInt().coerceAtLeast(1)
        var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var context: EGLContext = EGL14.EGL_NO_CONTEXT
        var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        var current = false
        val textures = mutableListOf<Int>()
        val fbos = mutableListOf<Int>()
        val programs = mutableListOf<Int>()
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
            current = true

            val verts = floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f)
            val buffer = ByteBuffer.allocateDirect(verts.size * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                    put(verts); position(0)
                }

            // プリブラー2段(σ / 0.65σ)。失敗したら背後像そのままへ落とす
            var blurTex: GlTex? = null
            var sharpTex: GlTex? = null
            if (backdrop != null) {
                val source = uploadTexture(backdrop, textures)
                val preblur = if (params.blurDp > 0f) {
                    makePreblur(
                        source, params.blurDp, density, backdropScale,
                        buffer, textures, fbos, programs
                    )
                } else {
                    null
                }
                blurTex = preblur?.first ?: source
                sharpTex = preblur?.second ?: source
            }

            val program = buildProgram(FRAG)?.also { programs += it } ?: return null
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, w, h)
            GLES20.glClearColor(0f, 0f, 0f, 0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)
            fun uniform(name: String) = GLES20.glGetUniformLocation(program, name)
            GLES20.glUniform2f(uniform("size"), w.toFloat(), h.toFloat())
            GLES20.glUniform4f(uniform("tint"), tintR, tintG, tintB, alpha)
            GLES20.glUniform1f(uniform("radius"), radius * scale)
            GLES20.glUniform1f(uniform("dark"), if (dark) 1f else 0f)
            GLES20.glUniform1f(uniform("density"), density * scale)
            GLES20.glUniform1f(
                uniform("hasBackdrop"), if (backdrop != null) 1f else 0f
            )
            GLES20.glUniform2f(
                uniform("backdropOrigin"), backdropOriginX, backdropOriginY
            )
            GLES20.glUniform1f(uniform("backdropScale"), backdropScale)
            GLES20.glUniform1f(uniform("saturation"), params.saturation)
            GLES20.glUniform1f(uniform("refractScale"), params.refractionScale)
            GLES20.glUniform1f(uniform("bevelDp"), params.bevelDp)
            GLES20.glUniform1f(uniform("chromaSpread"), params.chromaticSpread)
            GLES20.glUniform1f(uniform("fresnelScale"), params.fresnelScale)
            GLES20.glUniform1f(uniform("absorbScale"), params.absorptionScale)
            GLES20.glUniform1f(uniform("sheenScale"), params.sheenScale)
            GLES20.glUniform2f(
                uniform("backdropSize"),
                (backdrop?.width ?: 1).toFloat(), (backdrop?.height ?: 1).toFloat()
            )
            GLES20.glUniform2f(
                uniform("surfaceSize"), width.toFloat(), height.toFloat()
            )
            if (blurTex != null && sharpTex != null) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, blurTex.id)
                GLES20.glUniform1i(uniform("backdropBlur"), 0)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sharpTex.id)
                GLES20.glUniform1i(uniform("backdropSharp"), 1)
            }
            drawQuad(program, buffer)
            GLES20.glFinish()

            val pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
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
            if (current) {
                if (textures.isNotEmpty()) {
                    GLES20.glDeleteTextures(textures.size, textures.toIntArray(), 0)
                }
                if (fbos.isNotEmpty()) {
                    GLES20.glDeleteFramebuffers(fbos.size, fbos.toIntArray(), 0)
                }
                programs.forEach { GLES20.glDeleteProgram(it) }
            }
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

    /**
     * プリブラー2段を作る。作業解像度はσで決め、段階縮小(各段で
     * 対角4タップ+中心のカーネル)でアンチエイリアスしてから
     * 分離ガウスを横→縦に掛ける。失敗したらnull。
     */
    private fun makePreblur(
        source: GlTex,
        blurDp: Float,
        density: Float,
        backdropScale: Float,
        buffer: FloatBuffer,
        textures: MutableList<Int>,
        fbos: MutableList<Int>,
        programs: MutableList<Int>
    ): Pair<GlTex, GlTex>? {
        val workScale = GlassBlur.workScale(blurDp, density, backdropScale)
        val ratio = workScale / backdropScale
        val workW = (source.w * ratio).roundToInt().coerceAtLeast(1)
        val workH = (source.h * ratio).roundToInt().coerceAtLeast(1)
        val downsampled = workW < source.w || workH < source.h

        var base = source
        if (downsampled) {
            val downProgram = buildProgram(DOWN_FRAG)?.also { programs += it } ?: return null
            var cur = source
            // 1段で2倍以上縮小すると折り返すので、半分ずつ段階的に落とす
            while (cur.w > workW * 2 && cur.h > workH * 2) {
                val next = renderPass(
                    cur, maxOf(workW, cur.w / 2), maxOf(workH, cur.h / 2),
                    downProgram, buffer, textures, fbos
                ) { program, src, dst ->
                    setDownUniforms(program, src, dst)
                } ?: return null
                cur = next
            }
            if (cur.w != workW || cur.h != workH) {
                cur = renderPass(
                    cur, workW, workH, downProgram, buffer, textures, fbos
                ) { program, src, dst ->
                    setDownUniforms(program, src, dst)
                } ?: return null
            }
            base = cur
        }

        val sigmaWork = GlassBlur.sigmaScreen(blurDp, density) * workScale
        val already = GlassBlur.downsampleSigmaWork(downsampled)
        val blur = separableBlur(
            base, GlassBlur.gaussianSigma(sigmaWork, already),
            buffer, textures, fbos, programs
        ) ?: return null
        val sharp = separableBlur(
            base,
            GlassBlur.gaussianSigma(sigmaWork * GlassBlur.BEVEL_BLUR_FACTOR, already),
            buffer, textures, fbos, programs
        ) ?: return null
        return blur to sharp
    }

    /** 分離ガウス1回分(横→縦)。σがごく小さい場合は入力をそのまま返す */
    private fun separableBlur(
        base: GlTex,
        sigma: Float,
        buffer: FloatBuffer,
        textures: MutableList<Int>,
        fbos: MutableList<Int>,
        programs: MutableList<Int>
    ): GlTex? {
        if (sigma < 0.05f) return base
        val program = buildProgram(blurFrag(sigma))?.also { programs += it } ?: return null
        val tmp = renderPass(base, base.w, base.h, program, buffer, textures, fbos) { p, src, dst ->
            GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "outSize"), dst.w.toFloat(), dst.h.toFloat())
            GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "step"), 1f / src.w, 0f)
        } ?: return null
        return renderPass(tmp, base.w, base.h, program, buffer, textures, fbos) { p, src, dst ->
            GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "outSize"), dst.w.toFloat(), dst.h.toFloat())
            GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "step"), 0f, 1f / src.h)
        }
    }

    private fun setDownUniforms(program: Int, src: GlTex, dst: GlTex) {
        GLES20.glUniform2f(
            GLES20.glGetUniformLocation(program, "outSize"), dst.w.toFloat(), dst.h.toFloat()
        )
        GLES20.glUniform2f(
            GLES20.glGetUniformLocation(program, "texel"), 1f / src.w, 1f / src.h
        )
        // 出力1画素が覆う入力範囲の半分だけ対角へずらして平均する
        GLES20.glUniform1f(
            GLES20.glGetUniformLocation(program, "spread"),
            0.5f * maxOf(src.w.toFloat() / dst.w, src.h.toFloat() / dst.h)
        )
    }

    /** FBOへ1パス描いてテクスチャを返す。失敗したらnull */
    private fun renderPass(
        src: GlTex,
        dstW: Int,
        dstH: Int,
        program: Int,
        buffer: FloatBuffer,
        textures: MutableList<Int>,
        fbos: MutableList<Int>,
        setup: (program: Int, src: GlTex, dst: GlTex) -> Unit
    ): GlTex? {
        val dst = createFboTexture(dstW, dstH, textures, fbos) ?: return null
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, dst.fbo)
        GLES20.glViewport(0, 0, dstW, dstH)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, src.id)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "tex"), 0)
        setup(program, src, dst)
        drawQuad(program, buffer)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        return dst
    }

    private fun drawQuad(program: Int, buffer: FloatBuffer) {
        val posLoc = GLES20.glGetAttribLocation(program, "pos")
        GLES20.glEnableVertexAttribArray(posLoc)
        buffer.position(0)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, buffer)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3)
        GLES20.glDisableVertexAttribArray(posLoc)
    }

    private fun uploadTexture(bitmap: Bitmap, textures: MutableList<Int>): GlTex {
        val tex = createTexture(bitmap.width, bitmap.height, textures)
        // GLUtils.texImage2DはBitmapの先頭行(上端)をt=0へ置く。
        // 合成側の座標は上原点なので、ここで上下反転してはいけない(5.5.17)。
        // プリブラーの各パスもt空間で恒等に保つ
        android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        return tex
    }

    private fun createTexture(w: Int, h: Int, textures: MutableList<Int>): GlTex {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        textures += ids[0]
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(
            GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE
        )
        GLES20.glTexParameteri(
            GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE
        )
        return GlTex(ids[0], w, h)
    }

    private fun createFboTexture(
        w: Int, h: Int, textures: MutableList<Int>, fbos: MutableList<Int>
    ): GlTex? {
        val tex = createTexture(w, h, textures)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
        )
        val fboIds = IntArray(1)
        GLES20.glGenFramebuffers(1, fboIds, 0)
        fbos += fboIds[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboIds[0])
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D, tex.id, 0
        )
        val complete = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) ==
            GLES20.GL_FRAMEBUFFER_COMPLETE
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        return if (complete) GlTex(tex.id, w, h, fboIds[0]) else null
    }

    private fun buildProgram(frag: String): Int? {
        fun shader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val status = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, status, 0)
            return if (status[0] == GLES20.GL_TRUE) s else 0
        }
        val vs = shader(GLES20.GL_VERTEX_SHADER, VERT)
        val fs = shader(GLES20.GL_FRAGMENT_SHADER, frag)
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

    /** 段階縮小用。中心0.5+対角4点各0.125のカーネルで平均する */
    private const val DOWN_FRAG = """
        precision mediump float;
        uniform sampler2D tex;
        uniform vec2 outSize;
        uniform vec2 texel;
        uniform float spread;
        void main() {
            vec2 uv = gl_FragCoord.xy / outSize;
            vec2 o = texel * spread;
            vec3 c = texture2D(tex, uv).rgb * 0.5;
            c += texture2D(tex, uv + vec2(o.x, o.y)).rgb * 0.125;
            c += texture2D(tex, uv + vec2(-o.x, o.y)).rgb * 0.125;
            c += texture2D(tex, uv + vec2(o.x, -o.y)).rgb * 0.125;
            c += texture2D(tex, uv + vec2(-o.x, -o.y)).rgb * 0.125;
            gl_FragColor = vec4(c, 1.0);
        }
    """

    /** 分離ガウスの1パス。タップはバイリニア併合済みの定数として埋め込む */
    private fun blurFrag(sigma: Float): String {
        val taps = GlassBlur.mergedTaps(sigma)
        fun f(v: Float) = String.format(Locale.US, "%.6f", v)
        val body = StringBuilder()
        body.append("vec3 c = texture2D(tex, uv).rgb * ${f(taps[0].second)};\n")
        for (i in 1 until taps.size) {
            val (offset, weight) = taps[i]
            body.append(
                "c += (texture2D(tex, uv + step * ${f(offset)}).rgb" +
                    " + texture2D(tex, uv - step * ${f(offset)}).rgb) * ${f(weight)};\n"
            )
        }
        return """
            precision mediump float;
            uniform sampler2D tex;
            uniform vec2 outSize;
            uniform vec2 step;
            void main() {
                vec2 uv = gl_FragCoord.xy / outSize;
                $body
                gl_FragColor = vec4(c, 1.0);
            }
        """
    }

    // AGSL版と同じ意図のGLSL ES 1.00版。背後像はプリブラー2段を
    // ベベルゾーンでブレンドし、彩度+縁屈折を合成する
    private const val FRAG = """
        precision mediump float;
        uniform vec2 size;
        uniform vec4 tint;
        uniform float radius;
        uniform float dark;
        uniform float density;
        uniform float hasBackdrop;
        uniform vec2 backdropOrigin;
        uniform float backdropScale;
        uniform vec2 backdropSize;
        uniform vec2 surfaceSize;
        uniform float saturation;
        uniform float refractScale;
        uniform float bevelDp;
        uniform float chromaSpread;
        uniform float fresnelScale;
        uniform float absorbScale;
        uniform float sheenScale;
        uniform sampler2D backdropBlur;
        uniform sampler2D backdropSharp;

        float ign(vec2 p) {
            return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715))));
        }
        float roundedBox(vec2 p, vec2 b, float r) {
            vec2 q = abs(p) - b + r;
            return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
        }
        float bevelSlope(float distInside, float bevelW) {
            if (distInside >= bevelW) return 0.0;
            float t = clamp(distInside / bevelW, 0.0, 1.0);
            float u = 1.0 - t;
            float circ = u / sqrt(max(1.0 - u * u, 0.045));
            float smoothSlope = 2.0 * u * u * t * 3.2;
            return clamp(circ * 0.72 + smoothSlope * 0.28, 0.0, 3.6);
        }
        // プリブラー2段のブレンド。中央部はσ、ベベル部は0.65σで
        // 屈折した縁の像を少しシャープに残す。プリブラーのテクスチャは
        // 背後キャプチャと同じ範囲を覆うので、UVはキャプチャ寸法で割る
        vec3 samplePreblurred(vec2 surfaceCoord, float bevelZone) {
            vec2 bmp = (backdropOrigin + surfaceCoord) * backdropScale;
            vec2 uv = vec2(bmp.x / backdropSize.x, bmp.y / backdropSize.y);
            return mix(
                texture2D(backdropBlur, uv).rgb,
                texture2D(backdropSharp, uv).rgb,
                bevelZone
            );
        }
        void main() {
            vec2 coord = vec2(gl_FragCoord.x, size.y - gl_FragCoord.y);
            // 面の実寸座標へ戻す(オフスクリーンは最大1024pxへ縮小済み)
            vec2 surfaceCoord = coord / size * surfaceSize;
            vec2 uv = coord / size;
            float d = roundedBox(coord - size * 0.5, size * 0.5, radius);
            float mask = 1.0 - smoothstep(-0.75, 0.75, d);
            if (mask <= 0.0) { gl_FragColor = vec4(0.0); return; }

            float sheen = pow(max(0.0, 1.0 - uv.y / 0.48), 1.6)
                * mix(0.22, 0.12, dark) * sheenScale;
            float grain = (ign(coord) - 0.5) * 0.006;

            if (hasBackdrop < 0.5) {
                float a = sheen + tint.a * (1.0 - sheen);
                vec3 col = (vec3(1.0) * sheen
                    + tint.rgb * tint.a * (1.0 - sheen)) / max(a, 0.001);
                col = clamp(col + grain, 0.0, 1.0);
                gl_FragColor = vec4(col * a * mask, a * mask);
                return;
            }

            // 面取り屈折: 縁から12dp以内だけスネルの法則(IOR 1.52)で
            // 背後像をずらす。densityは描画縮小率込みなので、実寸座標へ
            // 戻す係数で割る
            float toSurface = 1.0 / max(size.x / surfaceSize.x, 0.001);
            float distInside = max(-d, 0.0);
            float bevelW = max(bevelDp, 0.01) * density;
            float bevelZone = 1.0 - smoothstep(0.0, bevelW * 1.15, distInside);
            float slope = bevelSlope(distInside, bevelW);
            vec2 nearest = clamp(coord, vec2(radius), size - vec2(radius));
            vec2 outward = coord - nearest;
            vec2 dir = length(outward) > 0.001
                ? normalize(outward)
                : normalize(coord - size * 0.5 + vec2(0.0001));
            vec3 n = normalize(vec3(-dir * slope * 0.85, 1.0));
            vec3 r = refract(vec3(0.0, 0.0, -1.0), n, 1.0 / 1.52);
            vec2 refractOffset = r.xy * 14.0 * density * toSurface * refractScale;

            // 色収差(3バンド)。ベベル外では屈折ずれが0で3回とも
            // 同じ結果になるため、中央部は1回だけにする
            vec3 bg = samplePreblurred(surfaceCoord + refractOffset, bevelZone);
            if (bevelZone > 0.001 && chromaSpread > 0.0001) {
                bg.r = samplePreblurred(
                    surfaceCoord + refractOffset * (1.0 - chromaSpread), bevelZone).r;
                bg.b = samplePreblurred(
                    surfaceCoord + refractOffset * (1.0 + chromaSpread), bevelZone).b;
            }

            float lum = dot(bg, vec3(0.299, 0.587, 0.114));
            bg = clamp(lum + (bg - lum) * saturation, 0.0, 1.0);
            float opticalLen = 1.0 + bevelZone * 0.5;
            bg *= exp(-((vec3(1.0) - tint.rgb) * 0.18 * absorbScale * opticalLen));

            vec3 col = mix(bg, tint.rgb, tint.a);
            col = mix(col, vec3(1.0), sheen);
            float ndv = max(n.z, 0.0);
            float fresnel = 0.04 + 0.96 * pow(max(1.0 - ndv, 0.0001), 5.0);
            col = mix(col, vec3(1.0), clamp(fresnel * 0.30 * fresnelScale, 0.0, 1.0) * bevelZone);
            col = clamp(col + grain, 0.0, 1.0);
            gl_FragColor = vec4(col * mask, mask);
        }
    """
}
