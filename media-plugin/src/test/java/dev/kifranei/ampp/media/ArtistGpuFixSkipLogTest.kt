package dev.kifranei.ampp.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistGpuFixSkipLogTest {
    @Test fun `skip log deduper logs on first occurrence, suppresses duplicates, and resets cleanly`() {
        val deduper = ArtistGpuFix.SkipLogDeduper()
        assertFalse(deduper.shouldLog(null))
        assertFalse(deduper.shouldLog(""))
        assertTrue(deduper.shouldLog("player-like:3"))
        assertFalse(deduper.shouldLog("player-like:3"))
        assertTrue(deduper.shouldLog("player-like:6"))
        assertFalse(deduper.shouldLog("player-like:6"))
        deduper.reset()
        assertTrue(deduper.shouldLog("player-like:6"))
    }
}
