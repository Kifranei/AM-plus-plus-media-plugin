package dev.kifranei.ampp.media

import org.junit.Assert.*
import org.junit.Test

class LyriconTranslationRetryTest {
    private fun noTranslation(retry: LyriconTranslationRetry, id: String = "1") =
        retry.onLyrics(id, hasLyrics = true, hasTranslation = false, translationSelected = true)

    private fun fire(retry: LyriconTranslationRetry, id: String = "1") =
        retry.onRetryFired(id, hasLyrics = true, hasTranslation = false, translationSelected = true)

    @Test fun `retries every five seconds at most three times then keeps original`() {
        val retry = LyriconTranslationRetry()
        repeat(3) { attempt ->
            assertEquals(5_000L, noTranslation(retry))
            assertTrue(fire(retry))
            assertEquals(attempt + 1, retry.attemptsUsed)
        }
        assertNull(noTranslation(retry))
        assertFalse(retry.isPending)
        assertEquals(3, retry.attemptsUsed)
    }

    @Test fun `duplicate snapshots do not schedule duplicate retries`() {
        val retry = LyriconTranslationRetry()
        assertEquals(5_000L, noTranslation(retry))
        assertNull(noTranslation(retry))
        assertTrue(retry.isPending)
        assertTrue(fire(retry))
        assertEquals(1, retry.attemptsUsed)
    }

    @Test fun `no retry without lyrics or when translation not selected`() {
        val retry = LyriconTranslationRetry()
        assertNull(retry.onLyrics("1", hasLyrics = false, hasTranslation = false, translationSelected = true))
        assertNull(retry.onLyrics("1", hasLyrics = true, hasTranslation = false, translationSelected = false))
        assertFalse(retry.isPending)
        // Selecting translation afterwards starts the retry chain.
        assertEquals(5_000L, noTranslation(retry))
    }

    @Test fun `translation arriving cancels pending retry without consuming attempt`() {
        val retry = LyriconTranslationRetry()
        assertEquals(5_000L, noTranslation(retry))
        assertNull(retry.onLyrics("1", hasLyrics = true, hasTranslation = true, translationSelected = true))
        assertFalse(retry.isPending)
        assertFalse(fire(retry))
        assertEquals(0, retry.attemptsUsed)
    }

    @Test fun `retry fired after translation arrived or track changed does not re-request`() {
        val retry = LyriconTranslationRetry()
        assertEquals(5_000L, noTranslation(retry))
        assertFalse(retry.onRetryFired("1", hasLyrics = true, hasTranslation = true, translationSelected = true))
        assertEquals(0, retry.attemptsUsed)

        assertEquals(5_000L, noTranslation(retry))
        retry.onSongChanged("2")
        assertFalse(fire(retry, id = "1"))
        assertEquals(0, retry.attemptsUsed)
    }

    @Test fun `track change resets attempt budget`() {
        val retry = LyriconTranslationRetry()
        repeat(3) {
            assertEquals(5_000L, noTranslation(retry))
            assertTrue(fire(retry))
        }
        assertNull(noTranslation(retry))
        retry.onSongChanged("2")
        assertEquals(5_000L, noTranslation(retry, id = "2"))
        assertTrue(fire(retry, id = "2"))
        assertEquals(1, retry.attemptsUsed)
    }

    @Test fun `cancelling pending keeps attempt budget`() {
        val retry = LyriconTranslationRetry()
        assertEquals(5_000L, noTranslation(retry))
        assertTrue(fire(retry))
        assertEquals(5_000L, noTranslation(retry))
        retry.cancelPending()
        assertFalse(fire(retry))
        assertEquals(1, retry.attemptsUsed)
        // Re-selecting translation resumes with the remaining budget.
        assertEquals(5_000L, noTranslation(retry))
        assertTrue(fire(retry))
        assertEquals(2, retry.attemptsUsed)
    }

    @Test fun `published notice resets exhausted budget for same track`() {
        val retry = LyriconTranslationRetry()
        repeat(3) { assertEquals(5_000L, noTranslation(retry)); assertTrue(fire(retry)) }
        assertNull(noTranslation(retry))
        retry.resetAttempts("1")
        assertEquals(0, retry.attemptsUsed)
        assertEquals(5_000L, noTranslation(retry))
    }
}
