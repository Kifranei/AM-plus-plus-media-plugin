package dev.kifranei.ampp.media

import org.junit.Assert.*
import org.junit.Test

class ColorRoleBookTest {
    private val seed = MonetCoverPalette.fromOklch(0.65, 0.15, 150.0)
    private val night = checkNotNull(MonetCoverPalette.scheme(seed, true))
    private val white94 = 0xF0FFFFFF.toInt()
    private val nativeRed = 0xFFFA233B.toInt()

    @Test fun accentKeepsNativeAlphaAndUsesRole() {
        assertEquals(night.accent, MonetColors.accent(AccentRole.ACCENT, night, nativeRed))
        assertEquals(MonetCoverPalette.withAlpha(night.accentPressed, 0x33), MonetColors.accent(AccentRole.PRESSED, night, 0x33E00921))
    }

    @Test fun playerOnlyRecoloursWhiteAndKeepsAlpha() {
        val out = MonetColors.player(night, white94)
        assertEquals(0xF0, out ushr 24)
        assertNotEquals(white94, out)
        assertEquals(0xFF112233.toInt(), MonetColors.player(night, 0xFF112233.toInt()))
    }

    @Test fun unknownColoursAreNeverTouched() {
        val book = ColorRoleBook()
        book.rememberNative(nativeRed, ColorRole.Accent(AccentRole.ACCENT))
        assertNull(book.replacement(0xFF123456.toInt(), night, true, true))
        assertNotNull(book.replacement(nativeRed, night, true, true))
    }

    @Test fun scopeFlagsGateRoles() {
        val book = ColorRoleBook()
        book.rememberNative(nativeRed, ColorRole.Accent(AccentRole.ACCENT))
        book.rememberNative(white94, ColorRole.Player)
        assertNull(book.replacement(nativeRed, night, includePlayer = true, includeAccent = false))
        assertNull(book.replacement(white94, night, includePlayer = false, includeAccent = true))
        assertNotNull(book.replacement(white94, night, includePlayer = true, includeAccent = false))
    }

    @Test fun appliedColoursAreRetintedOnNextCover() {
        val book = ColorRoleBook()
        book.rememberNative(nativeRed, ColorRole.Accent(AccentRole.ACCENT))
        val first = checkNotNull(book.replacement(nativeRed, night, true, true))
        book.rememberApplied(first, ColorRole.Accent(AccentRole.ACCENT))
        val other = checkNotNull(MonetCoverPalette.scheme(MonetCoverPalette.fromOklch(0.65, 0.15, 30.0), true))
        assertEquals(other.accent, book.replacement(first, other, true, true))
        // Same scheme again is a no-op: nothing to animate or republish.
        assertNull(book.replacement(night.accent, night, true, true))
    }

    @Test fun appliedSurfaceWithModulatedAlphaTracksNextCover() {
        val book = ColorRoleBook()
        book.rememberApplied(night.background, ColorRole.Surface(SurfaceRole.BACKGROUND))
        val other = checkNotNull(MonetCoverPalette.scheme(MonetCoverPalette.fromOklch(0.65, 0.15, 250.0), true))
        // Translucent top-bar blur overlay derived from opaque applied background must update while keeping alpha.
        val scrim = MonetCoverPalette.withAlpha(night.background, 0xCC)
        val expected = MonetCoverPalette.withAlpha(other.background, 0xCC)
        assertEquals(expected, book.replacement(scrim, other, includePlayer = false, includeAccent = true))
        // Transparent gradient fade-out stop (alpha == 0) updates when ignoreAlphaForApplied is enabled.
        val fadeStop = MonetCoverPalette.withAlpha(night.background, 0x00)
        assertNull(book.replacement(fadeStop, other, includePlayer = false, includeAccent = true))
        assertEquals(
            MonetCoverPalette.withAlpha(other.background, 0x00),
            book.replacement(fadeStop, other, includePlayer = false, includeAccent = true, ignoreAlphaForApplied = true),
        )
    }

    @Test fun surfaceRoleCanBeExcludedForTextTinting() {
        val book = ColorRoleBook()
        val nativeSurface = 0xFF1C1C1E.toInt()
        book.rememberNative(nativeSurface, ColorRole.Surface(SurfaceRole.SURFACE))
        assertNull(book.replacement(nativeSurface, night, includePlayer = false, includeAccent = true, includeSurface = false))
        assertEquals(night.surface, book.replacement(nativeSurface, night, includePlayer = false, includeAccent = true, includeSurface = true))
    }

    @Test fun appliedMemoryIsBounded() {
        val book = ColorRoleBook(appliedLimit = 4)
        (1..20).forEach { book.rememberApplied(0xFF000000.toInt() or it, ColorRole.Player) }
        assertNull(book.roleOf(0xFF000001.toInt())); assertNotNull(book.roleOf(0xFF000014.toInt()))
    }

    @Test
    fun pureWhiteAndBlackAreNotRegisteredAsNativeSurfaces() {
        val book = ColorRoleBook()
        book.rememberNative(0xFFFFFFFF.toInt(), ColorRole.Surface(SurfaceRole.BACKGROUND))
        book.rememberNative(0xFF000000.toInt(), ColorRole.Surface(SurfaceRole.BACKGROUND))
        val darkScheme = MonetCoverPalette.scheme(0xFF3A6EA5.toInt(), night = true)!!
        val lightScheme = MonetCoverPalette.scheme(0xFF3A6EA5.toInt(), night = false)!!
        assertNull(book.replacement(0xFFFFFFFF.toInt(), darkScheme, includePlayer = false, includeAccent = true, includeSurface = true))
        assertNull(book.replacement(0xFF000000.toInt(), lightScheme, includePlayer = false, includeAccent = true, includeSurface = true))
    }
}
