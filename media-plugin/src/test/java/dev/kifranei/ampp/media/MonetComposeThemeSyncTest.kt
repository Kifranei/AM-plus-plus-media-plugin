package dev.kifranei.ampp.media

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MonetComposeThemeSyncTest {
    companion object {
        private fun packColor(argb: Int): Long = (argb.toLong() and 0xFFFFFFFFL) shl 32
        private fun unpackColor(packed: Long): Int = (packed ushr 32).toInt()
    }

    @Suppress("unused")
    class FakeAppleColors(
        @JvmField val p: Long, // systemBackground
        @JvmField val q: Long, // secondarySystemBackground (Settings card)
        @JvmField val G: Long, // separator (translucent)
        @JvmField val J: Long, // keyColor
        @JvmField val Q: Long, // playerSubtitleBackground (MUST remain untouched)
        @JvmField val z: Long, // label text (MUST remain untouched)
        @JvmField val c: Long, // systemBlack (MUST remain untouched)
    ) {
        override fun toString(): String = "AppleColors(systemGray=...)"
    }

    object FakeAppleLightHolder {
        @JvmField
        val a = FakeAppleColors(
            p = packColor(0xFFFFFFFF.toInt()),
            q = packColor(0xFFF2F2F7.toInt()),
            G = packColor(0x4A3C3C43),
            J = packColor(0xFFFA233B.toInt()),
            Q = packColor(0x88000000.toInt()),
            z = packColor(0xFF000000.toInt()),
            c = packColor(0xFF000000.toInt()),
        )
    }

    object FakeAppleDarkHolder {
        @JvmField
        val a = FakeAppleColors(
            p = packColor(0xFF000000.toInt()),
            q = packColor(0xFF1C1C1E.toInt()),
            G = packColor(0x52545458),
            J = packColor(0xFFFA2D48.toInt()),
            Q = packColor(0x88000000.toInt()),
            z = packColor(0xFFFFFFFF.toInt()),
            c = packColor(0xFF000000.toInt()),
        )
    }

    @Suppress("unused")
    class FakeMaterialColorScheme(
        @JvmField val a: Long, // primary
        @JvmField val n: Long, // background
        @JvmField val p: Long, // surface
        @JvmField val F: Long, // surfaceContainer
        @JvmField val o: Long, // onBackground (MUST remain untouched)
        @JvmField var W: Any? = Any(), // cached component colors (MUST be cleared)
    ) {
        override fun toString(): String = "ColorScheme(primary=...)"
    }

    object FakeMaterialDarkHolder {
        @JvmField
        val a = FakeMaterialColorScheme(
            a = packColor(0xFFFA2D48.toInt()),
            n = packColor(0xFF000000.toInt()),
            p = packColor(0xFF1C1C1E.toInt()),
            F = packColor(0xFF1C1C1E.toInt()),
            o = packColor(0xFFFFFFFF.toInt()),
        )
    }

    object UnrelatedHolder {
        @JvmField
        val a = Any()
    }

    @Test
    fun syncsAppleColorsAndMaterialSchemeAndPreservesExcludedFields() {
        val blueSeed = 0xFF3366FF.toInt()
        val state = MonetState(blueSeed)
        val lightScheme = state.scheme(night = false)!!
        val darkScheme = state.scheme(night = true)!!

        val holders = ComposeThemeHolders(
            appleColorsLight = listOf(FakeAppleLightHolder::class.java.name),
            appleColorsDark = listOf(FakeAppleDarkHolder::class.java.name, UnrelatedHolder::class.java.name),
            appleColorsField = "a",
            materialSchemeDark = listOf(FakeMaterialDarkHolder::class.java.name),
            materialSchemeField = "a",
        )
        val sync = ComposeThemeSync(javaClass.classLoader!!, holders, state)
        sync.start()

        // Dark AppleColors updated: background, card surface, translucent divider, keyColor
        assertEquals(darkScheme.background, unpackColor(FakeAppleDarkHolder.a.p))
        assertEquals(darkScheme.surface, unpackColor(FakeAppleDarkHolder.a.q))
        assertEquals(MonetCoverPalette.withAlpha(darkScheme.surfaceVariant, 0x52), unpackColor(FakeAppleDarkHolder.a.G))
        assertEquals(darkScheme.accent, unpackColor(FakeAppleDarkHolder.a.J))
        // Excluded fields untouched
        assertEquals(0x88000000.toInt(), unpackColor(FakeAppleDarkHolder.a.Q))
        assertEquals(0xFFFFFFFF.toInt(), unpackColor(FakeAppleDarkHolder.a.z))
        assertEquals(0xFF000000.toInt(), unpackColor(FakeAppleDarkHolder.a.c))

        // Light AppleColors updated simultaneously
        assertEquals(lightScheme.background, unpackColor(FakeAppleLightHolder.a.p))
        assertEquals(lightScheme.surface, unpackColor(FakeAppleLightHolder.a.q))
        assertEquals(MonetCoverPalette.withAlpha(lightScheme.surfaceVariant, 0x4A), unpackColor(FakeAppleLightHolder.a.G))
        assertEquals(lightScheme.accent, unpackColor(FakeAppleLightHolder.a.J))

        // Material ColorScheme updated and cached component colors cleared
        assertEquals(darkScheme.accent, unpackColor(FakeMaterialDarkHolder.a.a))
        assertEquals(darkScheme.background, unpackColor(FakeMaterialDarkHolder.a.n))
        assertEquals(darkScheme.surface, unpackColor(FakeMaterialDarkHolder.a.p))
        assertEquals(darkScheme.surface, unpackColor(FakeMaterialDarkHolder.a.F))
        assertEquals(0xFFFFFFFF.toInt(), unpackColor(FakeMaterialDarkHolder.a.o))
        assertNull(FakeMaterialDarkHolder.a.W)

        // Track change updates again while keeping original separator alpha 0x52
        val greenSeed = 0xFF22BB55.toInt()
        FakeMaterialDarkHolder.a.W = Any()
        state.publish(greenSeed)
        val nextDark = state.scheme(night = true)!!
        assertNotEquals(darkScheme.surface, nextDark.surface)
        assertEquals(nextDark.surface, unpackColor(FakeAppleDarkHolder.a.q))
        assertEquals(MonetCoverPalette.withAlpha(nextDark.surfaceVariant, 0x52), unpackColor(FakeAppleDarkHolder.a.G))
        assertNull(FakeMaterialDarkHolder.a.W)

        sync.close()
    }

    @Test
    fun parsesComposeThemesFrom1631Profile() {
        val file = File("src/main/assets/applemusic-1631.json")
        assertTrue("applemusic-1631.json should exist", file.exists())
        val profile = MonetProfile.parse(JSONObject(file.readText()))!!
        assertEquals(listOf("vsb", "xsb"), profile.composeThemes.appleColorsLight)
        assertEquals(listOf("zc5", "ad5"), profile.composeThemes.appleColorsDark)
        assertEquals(listOf("ysb"), profile.composeThemes.materialSchemeLight)
        assertEquals(listOf("bd5"), profile.composeThemes.materialSchemeDark)
    }
}
