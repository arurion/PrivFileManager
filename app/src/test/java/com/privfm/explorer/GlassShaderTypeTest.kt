// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer

import com.privfm.explorer.util.GlassShaderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** シェーダーの種類の経路解決(5.5.11)。非対応端末では最も近い経路へ落とす */
class GlassShaderTypeTest {

    @Test fun autoFollowsApiLevel() {
        assertEquals(GlassShaderType.AGSL, GlassShaderType.AUTO.effective(34))
        assertEquals(GlassShaderType.AGSL, GlassShaderType.AUTO.effective(33))
        assertEquals(GlassShaderType.RENDER_EFFECT, GlassShaderType.AUTO.effective(32))
        assertEquals(GlassShaderType.RENDER_EFFECT, GlassShaderType.AUTO.effective(31))
        assertEquals(GlassShaderType.OPENGL, GlassShaderType.AUTO.effective(30))
        assertEquals(GlassShaderType.OPENGL, GlassShaderType.AUTO.effective(26))
    }

    @Test fun unsupportedFallsToNearest() {
        // AGSL未対応: 31〜32はRenderEffect、それ未満はOpenGL
        assertEquals(GlassShaderType.RENDER_EFFECT, GlassShaderType.AGSL.effective(32))
        assertEquals(GlassShaderType.OPENGL, GlassShaderType.AGSL.effective(28))
        // RenderEffect未対応: OpenGL
        assertEquals(GlassShaderType.OPENGL, GlassShaderType.RENDER_EFFECT.effective(28))
        // 対応端末では選んだ経路そのまま(新しい端末で古い経路も選べる)
        assertEquals(GlassShaderType.AGSL, GlassShaderType.AGSL.effective(34))
        assertEquals(GlassShaderType.RENDER_EFFECT, GlassShaderType.RENDER_EFFECT.effective(34))
        assertEquals(GlassShaderType.OPENGL, GlassShaderType.OPENGL.effective(34))
    }

    @Test fun supportedFlags() {
        assertTrue(GlassShaderType.AUTO.isSupported(26))
        assertTrue(GlassShaderType.OPENGL.isSupported(26))
        assertFalse(GlassShaderType.AGSL.isSupported(32))
        assertTrue(GlassShaderType.AGSL.isSupported(33))
        assertFalse(GlassShaderType.RENDER_EFFECT.isSupported(30))
        assertTrue(GlassShaderType.RENDER_EFFECT.isSupported(31))
    }
}
