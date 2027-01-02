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
    private val onDecision: ((String) -> Unit)? = null,
) {
    constructor(publish: (Song?) -> Unit) : this(System::currentTimeMillis, publish, null)
    constructor(publish: (Song?) -> Unit, onDecision: (String) -> Unit) : this(System::currentTimeMillis, publish, onDecision)

    private data class CachedLyrics(
        val song: Song,
        val source: LyriconLyricSource,
        val updatedAtMs: Long,
        val hasTranslation: Boolean,
        val hasRoma: Boolean,
        val hasRightAligned: Boolean,
        val agentSummary: String?,
        val translationTargetLanguage: String?,
        val translationLanguage: String?,
        val translatedCount: Int,
        val lineCount: Int,
        val translationRatio: Float,
        val romaRatio: Float,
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
    val currentAgentSummary: String? get() = metadata?.id?.let(songs::get)?.agentSummary
    val currentTranslationLanguage: String? get() = metadata?.id?.let(songs::get)?.translationLanguage
    /** True when the current track's cached lyrics carry actual translation text (roma does not count). */
    val currentHasTranslation: Boolean get() = metadata?.id?.let(songs::get)?.hasTranslation == true
    /** True when the current track's cached lyrics carry pronunciation/roma text. */
    val currentHasRoma: Boolean get() = metadata?.id?.let(songs::get)?.hasRoma == true
    val translationSelected: Boolean get() = auxiliary.translation
    val pronunciationSelected: Boolean get() = auxiliary.pronunciation
    /** True when at least half of lines carry any auxiliary text (translation or roma). */
    val subtitleComplete: Boolean get() =
        (metadata?.id?.let(songs::get)?.subtitleRatio ?: 0f) >= 0.5f
    /** Partial translation (e.g. 14/56 lines) still needs retry; roma never satisfies this. */
    val translationComplete: Boolean get() = (metadata?.id?.let(songs::get)?.translationRatio ?: 0f) >= 0.5f

    fun auxiliary(selection: LyriconAuxiliarySelection) {
        if (selection == auxiliary) return
        auxiliary = selection
        // 辅助开关切换时强制重推当前歌曲（含仅同步 display flags 的场景）。
        sendCurrent(force = metadata != null)
    }

    fun metadata(song: Song?): Boolean {
        val changed = song?.id != metadata?.id
        metadata = song
        if (changed) {
            val cached = song?.id?.let(songs::get)
            if (cached != null) {
                onDecision?.invoke(
                    "lyricon: cache_hit song=${song.id} src=${cached.source.tag} " +
                        "translated=${cached.translatedCount}/${cached.lineCount} " +
                        "transLang=${cached.translationLanguage ?: "none"}"
                )
            }
        }
        sendCurrent()
        return changed
    }

    fun lyrics(
        song: Song,
        installed: Boolean = false,
        agentSummary: String? = null,
        translationTargetLanguage: String? = null,
        translationLanguage: String? = null,
    ) = lyrics(
        song = song,
        source = if (installed) LyriconLyricSource.INSTALLED else LyriconLyricSource.REQUEST_MODEL,
        agentSummary = agentSummary,
        translationTargetLanguage = translationTargetLanguage,
        translationLanguage = translationLanguage,
    )

    fun lyrics(
        song: Song,
        source: LyriconLyricSource,
        agentSummary: String? = null,
        translationTargetLanguage: String? = null,
        translationLanguage: String? = null,
    ) {
        val id = song.id ?: return
        val now = clock()
        val incoming = toCached(
            song = song.deepCopy(),
            source = source,
            now = now,
            agentSummary = agentSummary,
            translationTargetLanguage = normalizeLangKey(translationTargetLanguage),
            translationLanguage = translationLanguage?.trim()?.takeIf { it.isNotEmpty() },
        )
        val existing = songs[id]
        val rejectReason = evaluateAcceptance(existing, incoming, now)
        if (existing != null && sameLyricText(existing.song, incoming.song)) {
            if (rejectReason != null) {
                var patched = existing.song
                var nextSummary = existing.agentSummary
                var changed = false
                // 同文本被拒收时（例如现有翻译更全），若来包补充了缺失的 roma，仅填补空白 roma 通道。
                if (incoming.romaRatio > existing.romaRatio) {
                    mergeMissingRoma(patched, incoming.song)?.let {
                        patched = it
                        changed = true
                    }
                }
                // 若来包补充了缺失的对唱右对齐标记，按行合并并保留更高优先级的声部摘要。
                if (!existing.hasRightAligned && incoming.hasRightAligned) {
                    mergeMissingAlignment(patched, incoming.song)?.let {
                        patched = it
                        nextSummary = pickAgentSummary(incoming.agentSummary, existing.agentSummary)
                        changed = true
                    }
                }
                if (changed) {
                    songs[id] = toCached(
                        song = patched,
                        source = existing.source,
                        now = existing.updatedAtMs,
                        agentSummary = nextSummary,
                        translationTargetLanguage = existing.translationTargetLanguage,
                        translationLanguage = existing.translationLanguage,
                    )
                    if (id == currentId) {
                        onDecision?.invoke(
                            "lyricon: merge_on_drop song=$id incoming=[${snapshotSummary(incoming)}] " +
                                "kept=[${snapshotSummary(existing)}] reason=$rejectReason"
                        )
                        sendCurrent()
                    }
                } else if (id == currentId) {
                    onDecision?.invoke(
                        "lyricon: drop song=$id incoming=[${snapshotSummary(incoming)}] " +
                            "kept=[${snapshotSummary(existing)}] reason=$rejectReason"
                    )
                }
                return
            }
            // 同文本接受更新时保留已有 roma 与右对齐（绝不跨歌曲或跨不同文本借用）。
            var enriched = if (existing.hasRoma) mergeMissingRoma(incoming.song, existing.song) ?: incoming.song else incoming.song
            val nextSummary = if (!incoming.hasRightAligned && existing.hasRightAligned) {
                enriched = mergeMissingAlignment(enriched, existing.song) ?: enriched
                pickAgentSummary(existing.agentSummary, incoming.agentSummary)
            } else {
                pickAgentSummary(incoming.agentSummary, existing.agentSummary)
            }
            val nextTargetLang = incoming.translationTargetLanguage ?: existing.translationTargetLanguage
            val nextTransLang = if (incoming.hasTranslation || !sameTranslationTarget(existing, incoming)) {
                incoming.translationLanguage
            } else {
                existing.translationLanguage ?: incoming.translationLanguage
            }
            songs[id] = toCached(
                song = enriched,
                source = source,
                now = now,
                agentSummary = nextSummary,
                translationTargetLanguage = nextTargetLang,
                translationLanguage = nextTransLang,
            )
            if (id == currentId) sendCurrent()
            return
        }
        if (rejectReason != null && existing != null) {
            if (id == currentId) {
                onDecision?.invoke(
                    "lyricon: drop song=$id incoming=[${snapshotSummary(incoming)}] " +
                        "kept=[${snapshotSummary(existing)}] reason=$rejectReason"
                )
            }
            return
        }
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
        songs[id] = toCached(
            song = existing.song.copy(lyrics = merged),
            source = existing.source,
            now = clock(),
            agentSummary = existing.agentSummary,
            translationTargetLanguage = existing.translationTargetLanguage,
            translationLanguage = existing.translationLanguage,
        )
        if (id == currentId) sendCurrent()
    }

    /** 返回拒收原因；返回 null 表示允许更新缓存。 */
    private fun evaluateAcceptance(existing: CachedLyrics?, incoming: CachedLyrics, now: Long): String? {
        if (existing == null) return null
        val existingNonEmpty = !existing.song.lyrics.isNullOrEmpty()
        val incomingEmpty = incoming.song.lyrics.isNullOrEmpty()
        if (existingNonEmpty && incomingEmpty) return "incoming_empty"
        // 翻译目标语言切换时允许同曲正常刷新，避免防降级规则误拦截。
        if (!sameTranslationTarget(existing, incoming)) return null

        val withinRaceWindow = (now - existing.updatedAtMs) in 0..RACE_WINDOW_MS
        val losesTranslation = existing.hasTranslation && !incoming.hasTranslation
        val losesRoma = existing.hasRoma && !incoming.hasRoma
        val losesWordTiming = existing.hasWordTiming && !incoming.hasWordTiming
        val isDowngrade = losesTranslation || losesWordTiming ||
            (losesRoma && incoming.translationRatio <= existing.translationRatio)
        val sameContent = sameLyricText(existing.song, incoming.song)
        // Same text with a lower translation ratio is always a downgrade,
        // whichever source it arrives from (partial -> fuller is the
        // upgrade path above; fuller -> partial must not churn back).
        if (sameContent && incoming.translationRatio < existing.translationRatio) {
            return "lower_translation_ratio"
        }

        return when (incoming.source) {
            LyriconLyricSource.REQUEST_MODEL -> {
                if (existing.source != LyriconLyricSource.REQUEST_MODEL) {
                    // A bounded translation retry re-requests through the request model
                    // after an installed/UI snapshot already landed without translation.
                    // Let that retry upgrade the same text with translation, but
                    // never replace different lyrics or lose existing word timing.
                    if (!sameContent) return "req_diff_text_over_${existing.source.tag}"
                    if (incoming.translationRatio <= existing.translationRatio) return "req_no_translation_upgrade"
                    if (losesWordTiming) return "req_loses_word_timing"
                    return null
                }
                if (losesTranslation) return "req_downgrade_translation"
                if (sameContent && isDowngrade) return "req_same_text_downgrade"
                if (withinRaceWindow && isDowngrade) return "req_race_downgrade"
                null
            }
            LyriconLyricSource.UI_BUILD -> {
                // AM++ 1.7.6 独立播放器下无 src=inst，带翻译快照可能来自 src=req；
                // 禁止无翻译或低覆盖率的 src=ui 覆写已缓存的 INSTALLED / REQUEST_MODEL 翻译。
                if (existing.source == LyriconLyricSource.INSTALLED ||
                    existing.source == LyriconLyricSource.REQUEST_MODEL) {
                    if (isDowngrade) return "ui_downgrade_over_${existing.source.tag}"
                    if (sameContent && incoming.translationRatio <= existing.translationRatio) {
                        return "ui_no_upgrade_over_${existing.source.tag}"
                    }
                    return null
                }
                if (sameContent && isDowngrade) return "ui_same_text_downgrade"
                if (withinRaceWindow && isDowngrade) return "ui_race_downgrade"
                null
            }
            LyriconLyricSource.INSTALLED -> {
                if (existing.source == LyriconLyricSource.INSTALLED) {
                    if (sameContent && isDowngrade) return "inst_same_text_downgrade"
                    if (withinRaceWindow && isDowngrade) return "inst_race_downgrade"
                    return null
                }
                if (sameContent && isDowngrade) return "inst_same_text_downgrade"
                if (withinRaceWindow && isDowngrade) return "inst_race_downgrade"
                null
            }
        }
    }

    private fun sameTranslationTarget(existing: CachedLyrics, incoming: CachedLyrics): Boolean {
        val a = existing.translationTargetLanguage
        val b = incoming.translationTargetLanguage
        if (a == null || b == null) return true
        return a == b
    }

    private fun snapshotSummary(cached: CachedLyrics): String =
        "src=${cached.source.tag} translated=${cached.translatedCount}/${cached.lineCount} " +
            "transLang=${cached.translationLanguage ?: "none"}"

    private fun mergeMissingRoma(target: Song, donor: Song): Song? {
        val targetLines = target.lyrics.orEmpty()
        val donorLines = donor.lyrics.orEmpty()
        if (targetLines.isEmpty() || targetLines.size != donorLines.size) return null
        var changed = false
        val merged = targetLines.mapIndexed { index, line ->
            val donorRoma = donorLines[index].roma?.takeIf { it.isNotBlank() }
            if (donorRoma != null && line.roma.isNullOrBlank()) {
                changed = true
                line.copy(roma = donorRoma)
            } else line
        }
        return if (changed) target.copy(lyrics = merged) else null
    }

    private fun mergeMissingAlignment(target: Song, donor: Song): Song? {
        val targetLines = target.lyrics.orEmpty()
        val donorLines = donor.lyrics.orEmpty()
        if (targetLines.isEmpty() || targetLines.size != donorLines.size) return null
        if (targetLines.any { it.isAlignedRight } || donorLines.none { it.isAlignedRight }) return null
        val merged = targetLines.mapIndexed { index, line ->
            if (donorLines[index].isAlignedRight) line.copy(isAlignedRight = true) else line
        }
        return target.copy(lyrics = merged)
    }

    private fun pickAgentSummary(preferred: String?, fallback: String?): String? =
        preferred?.takeIf { it.isNotBlank() && it != "none" }
            ?: fallback?.takeIf { it.isNotBlank() && it != "none" }
            ?: preferred?.takeIf { it.isNotBlank() }
            ?: fallback?.takeIf { it.isNotBlank() }

    private fun sameLyricText(a: Song, b: Song): Boolean {
        val la = a.lyrics.orEmpty()
        val lb = b.lyrics.orEmpty()
        if (la.size != lb.size) return false
        for (i in la.indices) {
            if (normalizeLyricLineText(la[i].text) != normalizeLyricLineText(lb[i].text)) return false
        }
        return true
    }

    private fun normalizeLyricLineText(text: String?): String =
        text?.trim()?.replace(MULTI_SPACE_REGEX, " ").orEmpty()

    private fun normalizeLangKey(lang: String?): String? =
        lang?.trim()?.replace('_', '-')?.lowercase()?.takeIf { it.isNotEmpty() }

    private fun toCached(
        song: Song,
        source: LyriconLyricSource,
        now: Long,
        agentSummary: String?,
        translationTargetLanguage: String?,
        translationLanguage: String?,
    ): CachedLyrics {
        val lines = song.lyrics.orEmpty()
        val translatedCount = lines.count { !it.translation.isNullOrBlank() }
        val hasTranslation = translatedCount > 0
        val hasRoma = lines.any { !it.roma.isNullOrBlank() }
        val hasRightAligned = lines.any { it.isAlignedRight }
        return CachedLyrics(
            song = song,
            source = source,
            updatedAtMs = now,
            hasTranslation = hasTranslation,
            hasRoma = hasRoma,
            hasRightAligned = hasRightAligned,
            agentSummary = agentSummary,
            translationTargetLanguage = translationTargetLanguage,
            translationLanguage = translationLanguage,
            translatedCount = translatedCount,
            lineCount = lines.size,
            translationRatio = if (lines.isEmpty()) 0f else translatedCount.toFloat() / lines.size,
            romaRatio = if (lines.isEmpty()) 0f else lines.count { !it.roma.isNullOrBlank() }.toFloat() / lines.size,
            subtitleRatio = if (lines.isEmpty()) 0f else lines.count {
                !it.translation.isNullOrBlank() || !it.roma.isNullOrBlank()
            }.toFloat() / lines.size,
            hasWordTiming = lines.any { !it.words.isNullOrEmpty() },
        )
    }

    private fun sendCurrent(force: Boolean = false) {
        val base = metadata
        val lyrics = base?.id?.let(songs::get)?.song
        val next = base?.copy(duration = base.duration.takeIf { it > 0 } ?: lyrics?.duration ?: 0L,
            lyrics = lyrics?.lyrics)?.let(auxiliary::apply)
        if (force || next != sent) { sent = next; publish(next) }
    }

    companion object {
        internal const val RACE_WINDOW_MS = 2_000L
        private val MULTI_SPACE_REGEX = Regex("\\s+")
    }
}
