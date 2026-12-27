package dev.kifranei.ampp.media

/**
 * Bounded re-request policy for Lyricon lyrics that arrived without translation.
 *
 * The first no-translation snapshot is published as-is (original text); the caller
 * then waits [delayMs] and re-requests, at most [maxAttempts] times per track.
 * If translation still has not arrived, the original text stays. Attempts reset
 * when the track changes; a pending retry is cancelled when translation arrives
 * or translation display is turned off.
 */
internal class LyriconTranslationRetry(
    private val maxAttempts: Int = MAX_ATTEMPTS,
    private val delayMs: Long = DELAY_MS,
) {
    private var songId: String? = null
    private var attempts = 0
    private var pending = false

    val attemptsUsed: Int get() = attempts
    val isPending: Boolean get() = pending

    /** Track changed (or cleared): drop any pending retry and reset the budget. */
    fun onSongChanged(id: String?) {
        if (id == songId) return
        songId = id
        attempts = 0
        pending = false
    }

    /**
     * Observe the current track's lyric state. Returns the delay after which the
     * caller should fire one retry, or null when no retry should be scheduled
     * (no lyrics yet, translation already present, translation not selected,
     * a retry is already pending, or the attempt budget is exhausted).
     */
    fun onLyrics(
        id: String?,
        hasLyrics: Boolean,
        hasTranslation: Boolean,
        translationSelected: Boolean,
    ): Long? {
        if (id == null) return null
        if (id != songId) onSongChanged(id)
        if (hasTranslation) {
            pending = false
            return null
        }
        if (!hasLyrics || !translationSelected || pending || attempts >= maxAttempts) return null
        pending = true
        return delayMs
    }

    /**
     * A scheduled retry fired. Returns true when the caller should actually
     * re-request now; consumes one attempt. Re-checks the live state so a
     * translation that arrived in the meantime (or a track change) wins.
     */
    fun onRetryFired(
        id: String?,
        hasLyrics: Boolean,
        hasTranslation: Boolean,
        translationSelected: Boolean,
    ): Boolean {
        if (!pending) return false
        pending = false
        if (id == null || id != songId || !hasLyrics || hasTranslation || !translationSelected) return false
        if (attempts >= maxAttempts) return false
        attempts++
        return true
    }

    /** External lyrics-published notice: fresh budget for the same track. */
    fun resetAttempts(id: String?) {
        if (id == null) return
        songId = id; attempts = 0; pending = false
    }

    /** Cancel a pending retry without resetting the attempt budget. */
    fun cancelPending() {
        pending = false
    }

    companion object {
        internal const val MAX_ATTEMPTS = 3
        internal const val DELAY_MS = 5_000L
    }
}
