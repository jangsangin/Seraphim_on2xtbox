package dev.glass.soundbar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MochiGlassOpticsTest {
    private fun input(width: Float, height: Float, radius: Float, dark: Boolean = true, press: Float = 0f) = MochiGlassInput(
        width, height, radius, 3f, dark, 0f, 0.7f, listOf(1f, 1f, 1f, 0.1f), 1f, -30f, -30f, 256, 256, 240f, 230f, 5, 1f,
        pressX = 20f, pressY = 20f, press = press,
    )

    /** An unknown name or a wrong length throws on the device, so check both against the shader source. */
    @Test fun everyShaderUniformGetsAValueOfTheRightLength() {
        val declared = Regex("uniform (float[234]?) (\\w+)(?:\\[(\\d+)])?;").findAll(MochiGlassShader).associate {
            val (type, name, count) = it.destructured
            name to (type.removePrefix("float").toIntOrNull() ?: 1) * (count.toIntOrNull() ?: 1)
        }
        assertTrue(declared.size > 50)
        for (dark in listOf(true, false)) for (press in listOf(0f, 1f)) {
            val values = MochiGlassOptics.uniforms(input(170f, 80f, 28f, dark, press))
            assertEquals(declared, values.mapValues { it.value.size })
            values.forEach { (name, v) -> assertTrue(name, v.all { it.isFinite() }) }
        }
    }

    @Test fun engineIsAlwaysOnAndItsStrengthRoundTrips() {
        assertTrue(PanelSettings().effectiveOpticalParams().mochiEngine)
        val off = PanelSettingsJson.encode(PanelSettings(mochiGlassEngine = false))
        assertTrue(PanelSettingsJson.decode(off).getOrThrow().mochiGlassEngine)
        val on = PanelSettings(mochiGlassEngine = true, mochiGlassStrength = 0.4f)
        assertEquals(on, PanelSettingsJson.decode(PanelSettingsJson.encode(on)).getOrThrow())
        assertTrue(on.forFeature(LiquidGlassFeature.CONTROL_CENTER).effectiveOpticalParams().mochiEngine)
        assertEquals(0.4f, on.effectiveOpticalParams().mochiStrength, 0f)
    }

    @Test fun directShaderKeepsEveryUniformAndNeedsNoLevels() {
        val uniforms = Regex("uniform [^;]+;")
        assertEquals(
            uniforms.findAll(MochiGlassShader).map { it.value }.toList(),
            uniforms.findAll(MochiGlassDirectShader).map { it.value }.toList(),
        )
        assertEquals(
            uniforms.findAll(MochiGlassShader).map { it.value }.toSet() - "uniform shader content;" +
                setOf("uniform shader $PlatformBackdropInput;", "uniform float3x3 uMatrix;", "uniform float4 uMatrixParams;"),
            uniforms.findAll(MochiGlassBackdropShader).map { it.value }.toSet(),
        )
        assertFalse(MochiGlassBackdropShader.contains("content.eval"))
        assertFalse(MochiGlassDirectShader.contains("uLane0.y"))
        assertFalse(MochiGlassDirectShader.contains("lodInfo.x"))
    }

    @Test fun experimentsAreOffByDefaultAndRoundTrip() {
        val plain = PanelSettings(mochiGlassEngine = true).effectiveOpticalParams()
        assertFalse(plain.mochiAdaptive || plain.mochiTiltLight || plain.mochiMaterialize)
        val on = PanelSettings(mochiGlassEngine = true, mochiAdaptive = true, mochiTiltLight = true, mochiMaterialize = true)
        assertEquals(on, PanelSettingsJson.decode(PanelSettingsJson.encode(on)).getOrThrow())
        assertTrue(on.effectiveOpticalParams().run { mochiAdaptive && mochiTiltLight && mochiMaterialize })
        assertFalse(on.copy(mochiGlassEngine = false).effectiveOpticalParams().mochiAdaptive)
        assertEquals(0f, MochiGlassOptics.uniforms(input(62f, 62f, 31f)).getValue("uAdapt")[0], 0f)
    }

    @Test fun tiltLightIsTheSameInEveryOrientation() {
        val upright = GlassTilt.angle(1f, 7f, 0)
        assertEquals(upright, GlassTilt.angle(7f, -1f, 1), 0.001f)
        assertEquals(upright, GlassTilt.angle(-1f, -7f, 2), 0.001f)
        assertEquals(upright, GlassTilt.angle(-7f, 1f, 3), 0.001f)
    }

    @Test fun clearGlassLooksTheSameInLightAndDarkMode() {
        for ((w, h) in listOf(170f to 80f, 80f to 170f)) {
            fun look(dark: Boolean) = MochiGlassOptics.uniforms(input(w, h, 28f, dark).copy(look = MochiLook(clarity = 1f)))
            for (name in listOf("uFace0", "uBand", "uRim", "uLumaComp", "uBleedOpacity", "uInnerAmt", "uBlurRadius")) {
                assertEquals(name, look(true).getValue(name).toList(), look(false).getValue(name).toList())
            }
        }
    }

    @Test fun shadePagesAdaptInTheSameWay() {
        assertEquals(LiquidGlassScope.CONTROL_CENTER.hasLightLabels, LiquidGlassScope.NOTIFICATION.hasLightLabels)
        assertTrue(LiquidGlassScope.NOTIFICATION.hasLightLabels && LiquidGlassScope.LOCKSCREEN.hasLightLabels)
    }

    @Test fun whiteLabelsStayProtectedInLightMode() {
        fun mode(dark: Boolean, labels: Boolean) =
            MochiGlassOptics.uniforms(input(62f, 62f, 31f, dark).copy(adaptive = true, lightLabels = labels)).getValue("uAdapt")[0]
        assertEquals(1f, mode(dark = false, labels = true), 0f)
        assertEquals(2f, mode(dark = false, labels = false), 0f)
        assertEquals(1f, mode(dark = true, labels = false), 0f)
        val off = PanelSettings(mochiGlassEngine = true, mochiDarkTint = 0.3f)
        assertEquals(off, PanelSettingsJson.decode(PanelSettingsJson.encode(off)).getOrThrow())
    }

    @Test fun darkTintReachesTheGlassAsFilm() {
        val clear = input(62f, 62f, 31f, true)
        assertEquals(0f, MochiGlassOptics.uniforms(clear).getValue("uFilm")[0], 0f)
        assertEquals(0.4f, MochiGlassOptics.uniforms(clear.copy(look = clear.look.copy(film = 0.5f))).getValue("uFilm")[0], 1e-6f)
        val settings = PanelSettings(mochiGlassEngine = true, mochiDarkTint = 0.3f)
        assertEquals(0.3f, settings.effectiveOpticalParams().mochiDarkTint, 0f)
        assertEquals(0f, settings.copy(mochiGlassEngine = false).effectiveOpticalParams().mochiDarkTint, 0f)
    }

    @Test fun recentsButtonIsCoveredLikeItsSurroundings() {
        val scrim = 0x4D404040
        val clear = input(150f, 44f, 22f, true)
        val face = MochiGlassOptics.uniforms(clear.copy(look = MochiLook(clarity = 1f).coveredBy(scrim))).getValue("uFace0")
        val alpha = 0x4D / 255f
        assertEquals(1f - alpha, face[0] + face[1] + face[2], 0.001f)
        assertEquals(alpha * 0x40 / 255f, face[3], 0.001f)
    }

    @Test fun tiltLightRestsAtTheUsualPlaceAndStaysInRange() {
        val rest = GlassTilt.angle(0f, 6.5f) * Math.PI / 180
        assertEquals(MochiGlassInput.LIGHT_X.toDouble(), Math.cos(rest), 0.001)
        assertEquals(MochiGlassInput.LIGHT_Y.toDouble(), Math.sin(rest), 0.001)
        assertTrue(GlassTilt.angle(9.8f, 9.8f) - GlassTilt.BASE_DEGREES <= 90f)
    }

    @Test fun weightedCornersMatchTheStockCard() {
        fun visible(r: Float, w: Float, capsule: Float) = LiquidGlassParams.visibleCornerRadius(r, w, capsule)
        // Measured on the torch card: 52 dp with the stock weight looks like about 38 dp.
        assertEquals(37f, visible(52f, 3f, 157f), 1.5f)
        assertEquals(52f, visible(52f, 2f, 157f), 0f)
        assertEquals(31f, visible(31f, 3f, 31f), 0.001f)
        assertEquals(31f, visible(90f, 3f, 31f), 0.001f)
        var last = 0f
        for (r in 1..31) visible(r.toFloat(), 3f, 31f).let { assertTrue(it > last); last = it }
    }

    @Test fun onlyWhiteFillsBecomeMilkGlass() {
        fun milk(r: Float, g: Float, b: Float, a: Float, milky: Boolean = true) = MochiGlassOptics.uniforms(
            input(62f, 62f, 31f).copy(tint = listOf(r, g, b, a), milky = milky),
        ).getValue("uMilk")[0]
        assertEquals(1f, milk(1f, 1f, 1f, 0.96f), 0f)
        assertEquals(0f, milk(1f, 1f, 1f, 0.96f, milky = false), 0f)
        assertEquals(0f, milk(1f, 1f, 1f, 0.1f), 0f)
        assertEquals(0f, milk(1f, 0.3f, 0.3f, 0.96f), 0f)
    }

    @Test fun clearSliderRemovesTheVeil() {
        val p = GlassOpticalParams.DEFAULT
        assertEquals(1f, MochiLook.of(p, MochiLook.veilLevel(p, 0f, 0.2f)).clarity, 0f)
        assertEquals(0f, MochiLook.of(p, MochiLook.veilLevel(p, 1f, 0.2f)).clarity, 0f)
        assertEquals(2f, MochiLook.veilLevel(p, 2f, 0.2f), 0f)
        val custom = p.copy(customTint = true, tintAlphaScale = 0f)
        assertEquals(1f, MochiLook.of(custom, MochiLook.veilLevel(custom, 2f, 0.2f)).clarity, 0f)
        for (dark in listOf(true, false)) {
            val clear = MochiGlassOptics.uniforms(input(170f, 80f, 28f, dark).copy(look = MochiLook(clarity = 1f)))
            val face = clear.getValue("uFace0")
            assertEquals(listOf(1f, 0f, 0f, 0f), face.toList())
            assertEquals(0f, clear.getValue("uLumaComp")[0], 0f)
        }
    }

    @Test fun launcherToneBelongsToTheVeil() {
        assertEquals(MochiLook(clarity = 1f), MochiLook(clarity = 1f).toned(1.35f, 0.78f))
        assertEquals(0.78f, MochiLook().toned(1.35f, 0.78f).brightness, 0.0001f)
    }

    @Test fun drawerEdgeMatchesTheDimmedWallpaper() {
        val look = MochiLook(clarity = 1f).dimmedLikeDrawer(night = true)
        val face = MochiGlassOptics.uniforms(input(140f, 140f, 30f).copy(look = look)).getValue("uFace0")
        assertEquals(0.57f, face[0], 0.001f)
        assertEquals(0.05f, face[3], 0.001f)
    }

    @Test fun lensLooksInwardsWithoutAnOutsideBackdrop() {
        val own = MochiGlassOptics.uniforms(input(62f, 62f, 31f).copy(seesOutside = false))
        assertTrue(own.getValue("uBand")[1] < 0f)
        assertEquals(0f, own.getValue("uOuterAmt")[0], 0f)
        assertTrue(MochiGlassOptics.uniforms(input(62f, 62f, 31f)).getValue("uBand")[1] > 0f)
    }

    @Test fun untouchedParametersKeepTheEngineDefaults() {
        assertEquals(MochiLook(), MochiLook.of(GlassOpticalParams.DEFAULT, 1f))
    }

    @Test fun levelsStayBoundedAndFitTheAtlas() {
        for (short in listOf(40f, 64f, 170f, 400f)) {
            val lod = MochiGlassOptics.maxLod(short, 1f, 1f)
            assertTrue(lod in 1..6)
            val used = (1..lod).sumOf { 256 shr it } + 2 * (lod - 1)
            assertTrue(MochiGlassOptics.atlasWidth(256, lod) >= used)
        }
        assertEquals(386, MochiGlassOptics.atlasHeight(256))
    }

    @Test fun capsuleUsesCircularCorners() {
        val corner = MochiGlassOptics.uniforms(input(60f, 60f, 30f)).getValue("uElR")
        assertEquals(1f, corner[1], 0f)
        assertEquals(1f, corner[2], 0f)
    }

    @Test fun aGrowingWindowKeepsItsTexture() {
        assertEquals(301, MochiGlassOptics.textureSize(301, 0))
        assertEquals(301, MochiGlassOptics.textureSize(301, 301))
        fun changes(sizes: IntProgression): Int {
            var kept = 0
            return sizes.count { needed ->
                val next = MochiGlassOptics.textureSize(needed, kept)
                assertTrue("$needed in $next", next >= needed && next < needed * 2 + 256)
                (next != kept).also { kept = next }
            }
        }
        assertTrue(changes(300..1500 step 20) <= 6)
        assertTrue(changes(1500 downTo 300 step 20) <= 4)
    }

    @Test fun slowFrameLineNamesEachStep() {
        assertEquals(
            "Slow frame: 115 ms (wait 1, views 4, sync 2, commands 100, swap 3, gpu 5); glass recorded 41, " +
                "new textures 2 (last 1024x1536); 3 more slow frames not listed",
            GlassFrameLog.line(115f, 1f, 4f, 2f, 100f, 3f, 5f, 41, 2, "1024x1536", 3),
        )
    }
}
