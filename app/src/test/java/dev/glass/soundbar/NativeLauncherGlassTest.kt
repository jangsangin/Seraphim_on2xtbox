package dev.glass.soundbar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Test

class NativeLauncherGlassTest {
    @Suppress("unused")
    private class LegacyBlurParam(
        var a: Boolean = true,
        var b: Int = 2,
        var c: Int = 48,
        var d: Float = 1.5f,
        var e: String = "tag",
    ) {
        constructor() : this(false, 0, 0, 0f, "")

        override fun toString(): String = "BlurParam(a=$a, b=$b, c=$c, d=$d, e=$e)"
    }

    @Suppress("unused")
    private class RenamedBlurParam(
        var x1: Boolean = true,
        var x2: Int = 0,
        var x3: Int = 72,
        var x4: Float = 0.8f,
        var x5: String = "cos17",
        var x6: Int = 999,
    ) {
        constructor() : this(false, 0, 0, 0f, "", 0)

        override fun toString(): String = "BlurParam(type=$x2, blurRadius=$x3, alpha=$x4, extra=$x6)"
    }

    @Suppress("unused")
    private class BoxedRadiusBlurParam(
        var p: Int? = 64,
        var q: String = "mode",
    ) {
        constructor() : this(null, "")

        override fun toString(): String = "BlurParam(radius=$p, mode=$q)"
    }

    @Test
    fun resolveAndCloneLegacyBlurParamPreservesAllFields() {
        val original = LegacyBlurParam(a = true, b = 3, c = 48, d = 2.25f, e = "launcher")
        val radiusField = NativeLauncherGlass.resolveBlurParamRadiusField(original)
        assertNotNull(radiusField)
        assertEquals("c", radiusField!!.name)

        val cloned = NativeLauncherGlass.cloneBlurParamWithRadius(original, 120) as LegacyBlurParam
        assertNotSame(original, cloned)
        assertEquals(true, cloned.a)
        assertEquals(3, cloned.b)
        assertEquals(120, cloned.c)
        assertEquals(2.25f, cloned.d, 0.0001f)
        assertEquals("launcher", cloned.e)
        assertEquals(48, original.c)
    }

    @Test
    fun resolveAndCloneRenamedBlurParamUsesToStringAndCopiesAllFields() {
        val original = RenamedBlurParam(x1 = true, x2 = 4, x3 = 72, x4 = 0.65f, x5 = "findx9", x6 = 999)
        val radiusField = NativeLauncherGlass.resolveBlurParamRadiusField(original)
        assertNotNull(radiusField)
        assertEquals("x3", radiusField!!.name)

        val cloned = NativeLauncherGlass.cloneBlurParamWithRadius(original, 36) as RenamedBlurParam
        assertNotSame(original, cloned)
        assertEquals(true, cloned.x1)
        assertEquals(4, cloned.x2)
        assertEquals(36, cloned.x3)
        assertEquals(0.65f, cloned.x4, 0.0001f)
        assertEquals("findx9", cloned.x5)
        assertEquals(999, cloned.x6)
        assertEquals(72, original.x3)
    }

    @Test
    fun resolveAndCloneBoxedIntegerRadiusField() {
        val original = BoxedRadiusBlurParam(p = 64, q = "fast")
        val radiusField = NativeLauncherGlass.resolveBlurParamRadiusField(original)
        assertNotNull(radiusField)
        assertEquals("p", radiusField!!.name)

        val cloned = NativeLauncherGlass.cloneBlurParamWithRadius(original, 28) as BoxedRadiusBlurParam
        assertEquals(28, cloned.p)
        assertEquals("fast", cloned.q)
        assertEquals(64, original.p)
    }
}
