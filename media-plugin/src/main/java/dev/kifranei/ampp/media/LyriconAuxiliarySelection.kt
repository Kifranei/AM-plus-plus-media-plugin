package dev.kifranei.ampp.media

import io.github.proify.lyricon.lyric.model.Song

/** 将 Apple Music 的翻译与发音（罗马音）严格分离并映射至 Lyricon 对应独立通道。 */
internal data class LyriconAuxiliarySelection(
    val translation: Boolean = false,
    val pronunciation: Boolean = false,
) {
    fun apply(song: Song): Song = song.copy(lyrics = song.lyrics?.map { line ->
        // 禁止将 roma 写入或覆盖 translation；两条辅助通道独立受开关控制。
        line.copy(
            translation = if (translation) line.translation?.takeIf { it.isNotBlank() } else null,
            translationWords = null,
            roma = if (pronunciation) line.roma?.takeIf { it.isNotBlank() } else null,
        )
    })
}
