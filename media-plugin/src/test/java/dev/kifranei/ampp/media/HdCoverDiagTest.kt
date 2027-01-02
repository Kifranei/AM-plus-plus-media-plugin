package dev.kifranei.ampp.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HdCoverDiagTest {
    @Test fun urlSizeSegmentExtractsOnlySize() {
        assertEquals("1440x1440cc", HdCoverIntegration.urlSizeSegment(
            "https://is1-ssl.mzstatic.com/image/thumb/Music/abc/1440x1440cc.jpg?token=<redacted>"))
        assertEquals("600x600bb", HdCoverIntegration.urlSizeSegment(
            "https://example.com/a/600x600bb.png"))
        assertEquals("600x600bb-60", HdCoverIntegration.urlSizeSegment(
            "https://example.com/a/600x600bb-60.jpg"))
        assertEquals("900x1200-60", HdCoverIntegration.urlSizeSegment(
            "https://example.com/a/900x1200-60.jpg?x=1"))
        assertEquals("{w}x{h}template", HdCoverIntegration.urlSizeSegment(
            "https://example.com/a/{w}x{h}{c}.jpg"))
        assertEquals("none", HdCoverIntegration.urlSizeSegment(null))
        assertEquals("unknown", HdCoverIntegration.urlSizeSegment("https://example.com/a.jpg"))
    }

    @Test fun hdArtworkUrlPreservesAspectAndSuffix() {
        // Square stays square, suffix kept.
        assertEquals("https://example.com/a/1440x1440bb.jpg",
            HdCoverIntegration.hdArtworkUrl("https://example.com/a/600x600bb.jpg"))
        // Portrait/landscape covers are scaled by long side, never squared.
        assertEquals("https://example.com/a/1080x1440bb.jpg",
            HdCoverIntegration.hdArtworkUrl("https://example.com/a/900x1200bb.jpg"))
        assertEquals("https://example.com/a/1440x810bb.jpg?x=1",
            HdCoverIntegration.hdArtworkUrl("https://example.com/a/800x450bb.jpg?x=1"))
        // Square center-crop suffix on a non-square source becomes bounded-box.
        assertEquals("https://example.com/a/1080x1440bb.jpg",
            HdCoverIntegration.hdArtworkUrl("https://example.com/a/900x1200cc.jpg"))
    }

    @Test fun hdArtworkUrlRefillNeverKeepsSquareCropUnconfirmed() {
        // Blank/irregular refill: explicit square cc URL must not crop an
        // irregular cover whose real shape is not yet known.
        assertEquals("https://example.com/a/1440x1440bb.jpg",
            HdCoverIntegration.hdArtworkUrl("https://example.com/a/600x600cc.jpg", false))
        assertEquals("https://example.com/a/1440x1440bb-60.jpg",
            HdCoverIntegration.hdArtworkUrl("https://example.com/a/600x600cc-60.jpg", false))
        // Confirmed square refill keeps cc.
        assertEquals("https://example.com/a/1440x1440cc.jpg",
            HdCoverIntegration.hdArtworkUrl("https://example.com/a/600x600cc.jpg", true))
        // Request-path upscale (one-arg) is unchanged: original request was cc.
        assertEquals("https://example.com/a/1440x1440cc.jpg",
            HdCoverIntegration.hdArtworkUrl("https://example.com/a/600x600cc.jpg"))
    }

    @Test fun hdArtworkUrlTemplateNeedsSquareConfirmation() {
        assertNull(HdCoverIntegration.hdArtworkUrl("https://example.com/a/{w}x{h}{c}.jpg"))
        // Template rewrites to bounded-box, never square center-crop.
        assertEquals("https://example.com/a/1440x1440bb.jpg",
            HdCoverIntegration.hdArtworkUrl("https://example.com/a/{w}x{h}{c}.jpg", true))
        assertEquals("https://example.com/a/1440x1440bb.jpg",
            HdCoverIntegration.hdArtworkUrl("https://example.com/a/{w}x{h}.jpg", true))
        assertNull(HdCoverIntegration.hdArtworkUrl(null))
        assertNull(HdCoverIntegration.hdArtworkUrl("https://example.com/a.jpg"))
    }

    @Test fun scaledSizePreservesAspect() {
        assertEquals(listOf(1440, 1440), HdCoverIntegration.scaledSize(600, 600).toList())
        assertEquals(listOf(1080, 1440), HdCoverIntegration.scaledSize(900, 1200).toList())
        assertEquals(listOf(1440, 1440), HdCoverIntegration.scaledSize(0, 0).toList())
    }

    @Test fun squareAspectAndMismatch() {
        assertTrue(HdCoverIntegration.isSquareAspect(1272, 1272))
        assertTrue(HdCoverIntegration.isSquareAspect(1200, 1272))
        assertFalse(HdCoverIntegration.isSquareAspect(900, 1200))
        assertFalse(HdCoverIntegration.isSquareAspect(0, 1200))
        assertTrue(HdCoverIntegration.aspectMismatch(1440, 1440, 900, 1200))
        assertFalse(HdCoverIntegration.aspectMismatch(1272, 1272, 1440, 1440))
    }

    @org.junit.Test fun `player and home HD switches are independent`() {
        // player only
        org.junit.Assert.assertTrue(HdCoverIntegration.shouldUpscale(true, false, 1272))
        org.junit.Assert.assertFalse(HdCoverIntegration.shouldUpscale(true, false, 600))
        // home only (new AM++ standalone player already has player HD)
        org.junit.Assert.assertTrue(HdCoverIntegration.shouldUpscale(false, true, 600))
        org.junit.Assert.assertFalse(HdCoverIntegration.shouldUpscale(false, true, 1272))
        // both / neither / thumbnails
        org.junit.Assert.assertTrue(HdCoverIntegration.shouldUpscale(true, true, 600))
        org.junit.Assert.assertTrue(HdCoverIntegration.shouldUpscale(true, true, 1272))
        org.junit.Assert.assertFalse(HdCoverIntegration.shouldUpscale(false, false, 1272))
        org.junit.Assert.assertFalse(HdCoverIntegration.shouldUpscale(true, true, 300))
    }

    @Test fun hdArtworkUrlQualitySuffixAndNoSizeSegment() {
        // -60 quality suffix after crop letters / bare size is preserved.
        assertEquals("https://example.com/a/1440x1440bb-60.jpg",
            HdCoverIntegration.hdArtworkUrl("https://example.com/a/600x600bb-60.jpg"))
        assertEquals("https://example.com/a/1080x1440-60.jpg?x=1",
            HdCoverIntegration.hdArtworkUrl("https://example.com/a/900x1200-60.jpg?x=1"))
        // No explicit NxN: confirmed-square refills from the original URL,
        // unconfirmed shape fails open.
        assertEquals("https://example.com/a/cover.jpg",
            HdCoverIntegration.hdArtworkUrl("https://example.com/a/cover.jpg", true))
        assertNull(HdCoverIntegration.hdArtworkUrl("https://example.com/a/cover.jpg"))
    }
}
