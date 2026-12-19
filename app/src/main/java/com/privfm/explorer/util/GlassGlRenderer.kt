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
 * オーバーレイには開く瞬間の背後キャプチャをテクスチャとして渡し、
 * ぼかし(4dp)+saturate(1.35)+面取り屈折(スネルの法則、IOR 1.52、
 * 12dpベベル、3バンド色収差、弱いフレネルとBeer-Lambert吸収)を描く
 * (5.5.15)。屈折の考え方はGemini作HTMLプロトタイプから選別して
 * 取り入れたもので、斜め反射帯・GGX鏡面は採用していない。
 * 背後像が無い枠は純ティント+縦光沢だけにする。斜め反射帯は描かない。
 * 失敗したらnullを返し縮退する。
 */
object GlassGlRenderer {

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
        // 円盤状に滲む(5.5.18)。静的な面を1回描くだけなので1024pxまで上げる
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
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "density"), density * scale)
            GLES20.glUniform1f(
                GLES20.glGetUniformLocation(program, "hasBackdrop"),
                if (backdrop != null) 1f else 0f
            )
            GLES20.glUniform2f(
                GLES20.glGetUniformLocation(program, "backdropOrigin"),
                backdropOriginX, backdropOriginY
            )
            GLES20.glUniform1f(
                GLES20.glGetUniformLocation(program, "backdropScale"), backdropScale
            )
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "blurDp"), params.blurDp)
            GLES20.glUniform1f(
                GLES20.glGetUniformLocation(program, "saturation"), params.saturation
            )
            GLES20.glUniform1f(
                GLES20.glGetUniformLocation(program, "refractScale"), params.refractionScale
            )
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "bevelDp"), params.bevelDp)
            GLES20.glUniform1f(
                GLES20.glGetUniformLocation(program, "chromaSpread"), params.chromaticSpread
            )
            GLES20.glUniform1f(
                GLES20.glGetUniformLocation(program, "fresnelScale"), params.fresnelScale
            )
            GLES20.glUniform1f(
                GLES20.glGetUniformLocation(program, "absorbScale"), params.absorptionScale
            )
            GLES20.glUniform1f(
                GLES20.glGetUniformLocation(program, "sheenScale"), params.sheenScale
            )
            GLES20.glUniform2f(
                GLES20.glGetUniformLocation(program, "backdropSize"),
                (backdrop?.width ?: 1).toFloat(), (backdrop?.height ?: 1).toFloat()
            )
            GLES20.glUniform2f(
                GLES20.glGetUniformLocation(program, "surfaceSize"),
                width.toFloat(), height.toFloat()
            )
            var textureId = 0
            if (backdrop != null) {
                val textures = IntArray(1)
                GLES20.glGenTextures(1, textures, 0)
                textureId = textures[0]
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
                GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR
                )
                GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR
                )
                GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE
                )
                GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE
                )
                android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, backdrop, 0)
                GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "backdrop"), 0)
            }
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
            if (textureId != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            }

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

    // AGSL版と同じ意図のGLSL ES 1.00版。背後像のぼかし+彩度+縁屈折。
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
        uniform float blurDp;
        uniform float saturation;
        uniform float refractScale;
        uniform float bevelDp;
        uniform float chromaSpread;
        uniform float fresnelScale;
        uniform float absorbScale;
        uniform float sheenScale;
        uniform sampler2D backdrop;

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
        vec3 sampleBackdrop(vec2 surfaceCoord) {
            vec2 bmp = (backdropOrigin + surfaceCoord) * backdropScale;
            // GLUtils.texImage2DはBitmapの先頭行(上端)をt=0へ置く。
            // surfaceCoordは上原点なので、ここで上下反転すると背後像が
            // 鏡像になり、映り得ない位置のUIが映る(5.5.17で修正)
            vec2 uv = vec2(bmp.x / backdropSize.x, bmp.y / backdropSize.y);
            return texture2D(backdrop, uv).rgb;
        }
        // ぼかしカーネル(5.5.18): AGSL版と同じ21タップ二項ガウス近似。
        // 旧9タップ(中心0.20+円周8点各0.10)は輪状で、明るい要素の
        // 輪郭が8方向へ複製されて二重輪郭・円盤状の滲みになっていた。
        // 刻みd=0.62*blurで旧カーネルとRMS半径をほぼ揃える。
        // 平均はsRGB値のまま行い、リニア化で明点の滲みを強めない
        vec3 sampleBlurred(vec2 c, float blur) {
            if (blur < 0.01) return sampleBackdrop(c);
            float d = blur * 0.62;
            vec3 bg = sampleBackdrop(c) * 0.142857;
            bg += sampleBackdrop(c + vec2(d, 0.0)) * 0.095238;
            bg += sampleBackdrop(c - vec2(d, 0.0)) * 0.095238;
            bg += sampleBackdrop(c + vec2(0.0, d)) * 0.095238;
            bg += sampleBackdrop(c - vec2(0.0, d)) * 0.095238;
            bg += sampleBackdrop(c + vec2(d, d)) * 0.063492;
            bg += sampleBackdrop(c + vec2(-d, d)) * 0.063492;
            bg += sampleBackdrop(c + vec2(d, -d)) * 0.063492;
            bg += sampleBackdrop(c - vec2(d, d)) * 0.063492;
            float e = d * 2.0;
            bg += sampleBackdrop(c + vec2(e, 0.0)) * 0.023810;
            bg += sampleBackdrop(c - vec2(e, 0.0)) * 0.023810;
            bg += sampleBackdrop(c + vec2(0.0, e)) * 0.023810;
            bg += sampleBackdrop(c - vec2(0.0, e)) * 0.023810;
            bg += sampleBackdrop(c + vec2(e, d)) * 0.015873;
            bg += sampleBackdrop(c + vec2(e, -d)) * 0.015873;
            bg += sampleBackdrop(c - vec2(e, d)) * 0.015873;
            bg += sampleBackdrop(c - vec2(e, -d)) * 0.015873;
            bg += sampleBackdrop(c + vec2(d, e)) * 0.015873;
            bg += sampleBackdrop(c + vec2(-d, e)) * 0.015873;
            bg += sampleBackdrop(c - vec2(d, e)) * 0.015873;
            bg += sampleBackdrop(c - vec2(-d, e)) * 0.015873;
            return bg;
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
            float blur = blurDp * density * toSurface * (1.0 - 0.35 * bevelZone);

            // 色収差(3バンド)。ベベル外では屈折ずれが0で3回とも
            // 同じ結果になるため、中央部は1回だけにする(5.5.18)
            vec3 bg = sampleBlurred(surfaceCoord + refractOffset, blur);
            if (bevelZone > 0.001 && chromaSpread > 0.0001) {
                bg.r = sampleBlurred(
                    surfaceCoord + refractOffset * (1.0 - chromaSpread), blur).r;
                bg.b = sampleBlurred(
                    surfaceCoord + refractOffset * (1.0 + chromaSpread), blur).b;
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
