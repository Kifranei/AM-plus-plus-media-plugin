package dev.kifranei.ampp.media

import io.github.proify.lyricon.lyric.model.Song

internal enum class LyriconLyricSource(val tag: String) {
    REQUEST_MODEL("req"),
    UI_BUILD("ui"),
    INSTALLED("inst"),
}

/** Prevent late lyric completions from replacing a newer track; cache pre-metadata completions. */
internal class LyriconSongState(
    private val clock: () -> Long,
    private val publish: (Song?) -> Unit,
) {
    constructor(publish: (Song?) -> Unit) : this(System::currentTimeMillis, publish)

    private data class CachedLyrics(
        val song: Song,
        val source: LyriconLyricSource,
        val updatedAtMs: Long,
        val hasTranslation: Boolean,
        val hasTranslationText: Boolean,
        val translationRatio: Float,
        val subtitleRatio: Float,
        val hasWordTiming: Boolean,
    )

    private val songs = object : LinkedHashMap<String, CachedLyrics>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedLyrics>?): Boolean = size > 16
    }
    private var metadata: Song? = null
    private var sent: Song? = null
    private var auxiliary = LyriconAuxiliarySelection()
    val currentId: String? get() = metadata?.id
    val hasLyrics: Boolean get() = !metadata?.id?.let(songs::get)?.song?.lyrics.isNullOrEmpty()
    val currentSource: LyriconLyricSource? get() = metadata?.id?.let(songs::get)?.source
    /** True when the current track's cached lyrics carry actual translation text (roma does not count). */
    val currentHasTranslation: Boolean get() = metadata?.id?.let(songs::get)?.hasTranslationText == true
    val translationSelected: Boolean get() = auxiliary.translation
    val pronunciationSelected: Boolean get() = auxiliary.pronunciation
    /** Published subtitle slot already filled (translation, or roma when both
     *  translation and pronunciation are selected): no retry needed. */
    val subtitleComplete: Boolean get() =
        (metadata?.id?.let(songs::get)?.subtitleRatio ?: 0f) >= 0.5f
    /** Partial translation (e.g. 14/56 lines) still needs retry; toggling translation in Tcrrry used to be required to complete it (2026-12-29). */
    val translationComplete: Boolean get() = (metadata?.id?.let(songs::get)?.translationRatio ?: 0f) >= 0.5f

    fun auxiliary(selection: LyriconAuxiliarySelection) {
        if (selection == auxiliary) return
        auxiliary = selection
        sendCurrent()
    }

    fun metadata(song: Song?): Boolean {
        val changed = song?.id != metadata?.id
        metadata = song
        sendCurrent()
        return changed
    }

    fun lyrics(song: Song, installed: Boolean = false) =
        lyrics(song, if (installed) LyriconLyricSource.INSTALLED else LyriconLyricSource.REQUEST_MODEL)

    fun lyrics(song: Song, source: LyriconLyricSource) {
        val id = song.id ?: return
        val now = clock()
        val incoming = toCached(song.deepCopy(), source, now)
        val existing = songs[id]
        if (!shouldAccept(existing, incoming, now)) return
        songs[id] = incoming
        if (id == currentId) sendCurrent()
    }

    /** Merge Tcrrry's full translation track (index -> text) into cached lyrics. */
    fun mergeTranslations(id: String, translations: Map<Int, String>) {
        val existing = songs[id] ?: return
        val lines = existing.song.lyrics.orEmpty()
        if (lines.isEmpty() || translations.isEmpty()) return
        val merged = lines.mapIndexed { index, line ->
            val text = translations[index]
            if (text.isNullOrBlank() || !line.translation.isNullOrBlank()) line
            else line.copy(translation = text)
        }
        if (merged == lines) return
        songs[id] = toCached(existing.song.copy(lyrics = merged), existing.source, clock())
        if (id == currentId) sendCurrent()
    }

    private fun shouldAccept(existing: CachedLyrics?, incoming: CachedLyrics, now: Long): Boolean {
        if (existing == null) return true
        val existingNonEmpty = !existing.song.lyrics.isNullOrEmpty()
        val incomingEmpty = incoming.song.lyrics.isNullOrEmpty()
        if (existingNonEmpty && incomingEmpty) return false

        val withinRaceWindow = (now - existing.updatedAtMs) in 0..RACE_WINDOW_MS
        val losesTranslation = existing.hasTranslation && !incoming.hasTranslation
        val losesWordTiming = existing.hasWordTiming && !incoming.hasWordTiming
        val isDowngrade = losesTranslation || losesWordTiming
        val sameContent = sameLyricText(existing.song, incoming.song)
        // Same text with a lower translation ratio is always a downgrade,
        // whichever source it arrives from (partial -> fuller is the
        // upgrade path above; fuller -> partial must not churn back).
        if (sameContent && incoming.translationRatio < existing.translationRatio) return false

        return when (incoming.source) {
            LyriconLyricSource.REQUEST_MODEL -> {
                if (existing.source != LyriconLyricSource.REQUEST_MODEL) {
                    // A bounded translation retry re-requests through the request model
                    // after an installed/UI snapshot already landed without translation.
                    // Let that retry upgrade the same text with translation, but
                    // never replace different lyrics or lose existing word timing.
                    // Ratio, not mere presence: a partial translation
                    // (e.g. 14/56) must still accept the fuller retry.
                    return sameContent &&
                        incoming.translationRatio > existing.translationRatio &&
                        !losesWordTiming
                }
                if (sameContent && isDowngrade) return false
                !(withinRaceWindow && isDowngrade)
            }
            LyriconLyricSource.UI_BUILD -> {
                // buildTimeRangeToLyricsMap on Apple Music's UI ViewModel runs before
                // PlayerLyricsViewFragment selects the translation language, so src=ui
                // routinely arrives with translated=0 seconds after src=inst. Never let
                // UI_BUILD downgrade or churn an already-installed snapshot.
                if (existing.source == LyriconLyricSource.INSTALLED) {
                    if (isDowngrade) return false
                    if (sameContent &&
                        incoming.translationRatio <= existing.translationRatio) return false
                    return true
                }
                if (sameContent && isDowngrade) return false
                !(withinRaceWindow && isDowngrade)
            }
            LyriconLyricSource.INSTALLED -> {
                if (existing.source == LyriconLyricSource.INSTALLED) {
                    if (sameContent && isDowngrade) return false
                    // A translated replacement install can be followed within
                    // milliseconds by the host installing its own untranslated
                    // native lyrics (different line count, so sameContent is
                    // false). That stale install must not wipe translation or
                    // word timing; genuine replacements after the race window
                    // still update.
                    if (withinRaceWindow && isDowngrade) return false
                    return true
                }
                if (sameContent && isDowngrade) return false
                !(withinRaceWindow && isDowngrade)
            }
        }
    }

    private fun sameLyricText(a: Song, b: Song): Boolean {
        val la = a.lyrics.orEmpty()
        val lb = b.lyrics.orEmpty()
        if (la.size != lb.size) return false
        for (i in la.indices) {
            if (la[i].text != lb[i].text) return false
        }
        return true
    }

    private fun toCached(song: Song, source: LyriconLyricSource, now: Long): CachedLyrics {
        val lines = song.lyrics.orEmpty()
        return CachedLyrics(
            song = song,
            source = source,
            updatedAtMs = now,
            hasTranslation = lines.any { !it.translation.isNullOrBlank() || !it.roma.isNullOrBlank() },
            hasTranslationText = lines.any { !it.translation.isNullOrBlank() },
            translationRatio = if (lines.isEmpty()) 0f else lines.count { !it.translation.isNullOrBlank() }.toFloat() / lines.size,
            subtitleRatio = if (lines.isEmpty()) 0f else lines.count {
                !it.translation.isNullOrBlank() || !it.roma.isNullOrBlank()
            }.toFloat() / lines.size,
            hasWordTiming = lines.any { !it.words.isNullOrEmpty() },
        )
    }

    private fun sendCurrent() {
        val base = metadata
        val lyrics = base?.id?.let(songs::get)?.song
        val next = base?.copy(duration = base.duration.takeIf { it > 0 } ?: lyrics?.duration ?: 0L,
            lyrics = lyrics?.lyrics)?.let(auxiliary::apply)
        if (next != sent) { sent = next; publish(next) }
    }

    companion object {
        internal const val RACE_WINDOW_MS = 2_000L
    }
}
