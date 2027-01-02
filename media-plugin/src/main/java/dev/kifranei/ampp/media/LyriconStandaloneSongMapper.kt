package dev.kifranei.ampp.media

import io.github.proify.lyricon.lyric.model.LyricWord
import io.github.proify.lyricon.lyric.model.RichLyricLine
import io.github.proify.lyricon.lyric.model.Song
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/** 从独立播放器的 playbackId 提取正整数 Apple Music songId。 */
internal fun extractSongIdFromPlaybackId(playbackId: Any?): String? = when (playbackId) {
    is Long -> playbackId.takeIf { it > 0L }?.toString()
    is String -> {
        val trimmed = playbackId.trim()
        if (trimmed.isNotEmpty() && trimmed.all(Char::isDigit) && (trimmed.toLongOrNull() ?: 0L) > 0L) {
            trimmed
        } else {
            null
        }
    }
    else -> null
}

/**
 * 反射映射独立播放器 `LyricSong` / `PreparedSong` 模型至 Lyricon `Song`。
 *
 * 同时兼容 AM++ (`io.github.zennmn.lyrickt.*`) 与外挂歌词插件 (`com.tcrrry.lyrics.lyrickt.*`)。
 */
internal class LyriconStandaloneSongMapper {
    private class CachedMethod(val value: Method?)
    private class CachedField(val value: Field?)

    private val methodCache = ConcurrentHashMap<Pair<Class<*>, String>, CachedMethod>()
    private val fieldCache = ConcurrentHashMap<Pair<Class<*>, String>, CachedField>()

    private data class RawToken(
        val text: String,
        val begin: Long,
        val end: Long,
        val spaceAfter: Boolean,
    )

    private data class RawLine(
        val agentId: String?,
        val explicitRight: Boolean?,
        val line: RichLyricLine,
    )

    /** 解包 `PreparedSong` 或直接返回 `LyricSong` 文档对象。 */
    fun extractDocument(preparedOrSong: Any?): Any? {
        if (preparedOrSong == null) return null
        if (findMethod(preparedOrSong.javaClass, "getLines") != null) return preparedOrSong
        call(preparedOrSong, "getDocument\$lyrics")?.let { return it }
        return readField(preparedOrSong, "document")
    }

    fun parseWithMeta(songId: String, preparedOrSong: Any?): ParsedNativeSong? {
        val normalizedId = songId.trim()
        if (normalizedId.isEmpty()) return null
        val document = extractDocument(preparedOrSong) ?: return null
        val rawLineObjects = (call(document, "getLines") as? List<*>)?.filterNotNull().orEmpty()
        if (rawLineObjects.isEmpty()) return null

        val agents = parseAgents(call(document, "getAgents"))
        val rawLines = rawLineObjects.map { lineObj ->
            val begin = number(lineObj, "getBegin")
            val end = number(lineObj, "getEnd")
            val duration = (end - begin).coerceAtLeast(0L)
            val explicitRight = call(lineObj, "getDuetRightAligned") as? Boolean

            val mainVoice = call(lineObj, "getMain")
            val bgVoice = call(lineObj, "getBackground")
            val mainTokens = readTokens(mainVoice)
            val bgTokens = readTokens(bgVoice)

            val primary = stringOrNull(mainVoice, "getText") ?: synthesizeText(mainTokens)
            val secondary = stringOrNull(bgVoice, "getText") ?: synthesizeText(bgTokens)
            val mainTranslation = stringOrNull(mainVoice, "getTranslation")
            val bgTranslation = stringOrNull(bgVoice, "getTranslation")
            val translation = listOfNotNull(
                mainTranslation,
                bgTranslation?.let { "($it)" },
            ).joinToString(" ").ifBlank { null }
            val roma = stringOrNull(mainVoice, "getPronunciation")

            // 仅当主文本为空（独立背景人声行）时才回退到 background 的声部，避免嵌套 x-bg 抢占主行对齐。
            val lineAgent = stringOrNull(lineObj, "getAgent")
                ?: stringOrNull(mainVoice, "getAgent")
                ?: (if (primary.isNullOrBlank()) stringOrNull(bgVoice, "getAgent") else null)

            val words = toLyricWords(primary, mainTokens)
            val secondaryWords = toLyricWords(secondary, bgTokens)

            RawLine(
                agentId = lineAgent,
                explicitRight = explicitRight,
                line = RichLyricLine(
                    begin = begin,
                    end = end,
                    duration = duration,
                    text = primary,
                    words = words,
                    secondary = secondary,
                    secondaryWords = secondaryWords,
                    translation = translation,
                    roma = roma,
                ),
            )
        }.sortedBy { it.line.begin }

        val lineAgents = rawLines.map { it.agentId }
        val rightAlignedFallback = computeRightAlignedIndices(
            agents = agents,
            lineAgents = lineAgents,
            lineTexts = rawLines.map { it.line.text },
        )
        val lines = rawLines.mapIndexed { index, raw ->
            raw.line.copy(isAlignedRight = raw.explicitRight ?: (index in rightAlignedFallback))
        }
        val agentSummary = formatAgentSummary(agents, lineAgents)
        val duration = number(document, "getDuration").takeIf { it > 0L }
            ?: lines.maxOfOrNull { it.end }
            ?: 0L
        return ParsedNativeSong(
            song = Song(id = normalizedId, duration = duration, lyrics = lines),
            agentSummary = agentSummary,
        )
    }

    private fun parseAgents(rawAgents: Any?): List<NativeLyricsAgent> {
        val map = rawAgents as? Map<*, *> ?: return emptyList()
        val result = ArrayList<NativeLyricsAgent>(map.size)
        val seen = HashSet<String>(map.size)
        for ((rawKey, rawValue) in map) {
            val id = (rawKey as? String)?.trim()?.takeIf(String::isNotEmpty) ?: continue
            if (!seen.add(id)) continue
            val typeName = rawValue?.let { stringOrNull(it, "getType") }
            val kind = NativeLyricsAgentKind.fromTtmlType(typeName)
            result += NativeLyricsAgent(id = id, kind = kind)
        }
        return result
    }

    private fun readTokens(voice: Any?): List<RawToken> {
        if (voice == null) return emptyList()
        val rawTokens = call(voice, "getTokens") as? List<*> ?: return emptyList()
        return rawTokens.mapNotNull { token ->
            if (token == null) return@mapNotNull null
            val text = (call(token, "getText") as? String)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            RawToken(
                text = text,
                begin = number(token, "getBegin"),
                end = number(token, "getEnd"),
                spaceAfter = (call(token, "getSpaceAfter") as? Boolean) == true,
            )
        }
    }

    private fun synthesizeText(tokens: List<RawToken>): String? {
        if (tokens.isEmpty()) return null
        val builder = StringBuilder()
        for (token in tokens) {
            builder.append(token.text)
            if (token.spaceAfter) builder.append(' ')
        }
        return builder.toString().trimEnd().takeIf { it.isNotEmpty() }
    }

    private fun toLyricWords(lineText: String?, tokens: List<RawToken>): List<LyricWord> {
        if (tokens.none { it.end > it.begin }) return emptyList()
        val words = tokens.map { token ->
            LyricWord(
                text = token.text,
                begin = token.begin,
                end = token.end,
                duration = (token.end - token.begin).coerceAtLeast(0L),
            )
        }
        return preserveLyriconWordSpacing(lineText, words)
    }

    private fun stringOrNull(target: Any?, name: String): String? =
        (call(target, name) as? String)?.trim()?.takeIf(String::isNotEmpty)

    private fun number(target: Any?, name: String): Long =
        (call(target, name) as? Number)?.toLong() ?: 0L

    private fun call(target: Any?, name: String): Any? {
        if (target == null) return null
        val method = findMethod(target.javaClass, name) ?: return null
        return runCatching { method.invoke(target) }.getOrNull()
    }

    private fun findMethod(type: Class<*>, name: String): Method? {
        val key = type to name
        return methodCache.getOrPut(key) {
            val found = generateSequence(type as Class<*>?) { it.superclass }.firstNotNullOfOrNull { cls ->
                runCatching { cls.getDeclaredMethod(name).apply { isAccessible = true } }.getOrNull()
            }
            CachedMethod(found)
        }.value
    }

    private fun readField(target: Any, name: String): Any? {
        val key = target.javaClass to name
        val field = fieldCache.getOrPut(key) {
            val found = generateSequence(target.javaClass as Class<*>?) { it.superclass }.firstNotNullOfOrNull { cls ->
                runCatching { cls.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
            }
            CachedField(found)
        }.value ?: return null
        return runCatching { field.get(target) }.getOrNull()
    }
}
