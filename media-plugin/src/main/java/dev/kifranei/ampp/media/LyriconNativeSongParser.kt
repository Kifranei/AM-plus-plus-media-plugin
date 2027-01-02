package dev.kifranei.ampp.media

import io.github.proify.lyricon.lyric.model.LyricWord
import io.github.proify.lyricon.lyric.model.RichLyricLine
import io.github.proify.lyricon.lyric.model.Song
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/** Apple Music 原生 `LyricsAgent.Type` 与 TTML `ttm:agent` 类型映射。 */
internal enum class NativeLyricsAgentKind {
    NONE,
    PERSON,
    GROUP,
    OTHER;

    fun defaultLabel(): String = when (this) {
        PERSON -> "person"
        GROUP -> "group"
        OTHER -> "other"
        NONE -> "unknown"
    }

    companion object {
        fun fromNativeType(type: Long): NativeLyricsAgentKind = when (type) {
            1L, 2L -> PERSON
            3L -> GROUP
            4L, 5L -> OTHER
            else -> NONE
        }

        fun fromTtmlType(type: String?): NativeLyricsAgentKind = when (type?.trim()?.lowercase()) {
            "person", "character" -> PERSON
            "group" -> GROUP
            "other", "organization" -> OTHER
            else -> NONE
        }
    }
}

internal data class NativeLyricsAgent(
    val id: String,
    val kind: NativeLyricsAgentKind,
    val rawType: Long? = null,
) {
    val diagnosticTypeLabel: String
        get() = when (rawType) {
            1L -> "person"
            2L -> "character"
            3L -> "group"
            4L -> "organization"
            5L -> "other"
            0L -> "none"
            null -> kind.defaultLabel()
            else -> "type$rawType"
        }
}

internal data class ParsedNativeSong(
    val song: Song,
    val agentSummary: String,
)

/** 计算多声部/对唱歌曲中应右对齐（`isAlignedRight = true`）的歌词行下标集合。 */
internal fun computeRightAlignedIndices(
    agents: List<NativeLyricsAgent>,
    lineAgents: List<String?>,
    lineTexts: List<String?> = emptyList(),
): Set<Int> {
    val declaredById = LinkedHashMap<String, NativeLyricsAgent>()
    for (agent in agents) {
        val id = agent.id.trim()
        if (id.isNotEmpty() && id !in declaredById) {
            declaredById[id] = agent.copy(id = id)
        }
    }
    val observedIds = lineAgents.asSequence()
        .filterNotNull()
        .map(String::trim)
        .filter { it.isNotEmpty() }
        .distinct()
        .toList()
    val allIds = LinkedHashSet<String>(declaredById.keys).apply {
        addAll(observedIds)
    }.toList()
    if (allIds.size <= 1) return emptySet()

    // 以 v1 为绝对主声部锚点，避免 head 中 v2000/v1000 排在前或 3+ 声部切换时翻转主声部。
    val primaryId = allIds.firstOrNull { it.equals("v1", ignoreCase = true) }
        ?: declaredById.values.firstOrNull { it.kind == NativeLyricsAgentKind.PERSON }?.id
        ?: observedIds.firstOrNull()
        ?: allIds.first()

    return lineAgents.indices.filterTo(LinkedHashSet()) { index ->
        val agentId = lineAgents[index]?.trim().orEmpty()
        agentId.isNotEmpty() && !agentId.equals(primaryId, ignoreCase = true)
    }
}

/** 生成诊断日志用的声部分布摘要，如 `v1(person):55,v2(person):1,v1000(other):18`。 */
internal fun formatAgentSummary(
    agents: List<NativeLyricsAgent>,
    lineAgents: List<String?>,
): String {
    val counts = LinkedHashMap<String, Int>()
    val labels = LinkedHashMap<String, String>()
    for (agent in agents) {
        val id = agent.id.trim()
        if (id.isNotEmpty() && id !in counts) {
            counts[id] = 0
            labels[id] = agent.diagnosticTypeLabel
        }
    }
    var unassignedCount = 0
    for (rawId in lineAgents) {
        val id = rawId?.trim().orEmpty()
        if (id.isEmpty()) {
            unassignedCount++
        } else {
            counts[id] = (counts[id] ?: 0) + 1
            if (id !in labels) labels[id] = "undeclared"
        }
    }
    val parts = counts.entries.mapTo(mutableListOf()) { (id, count) ->
        "$id(${labels[id] ?: "undeclared"}):$count"
    }
    if (unassignedCount > 0) {
        parts.add("none:$unassignedCount")
    }
    return if (parts.isEmpty()) "none" else parts.joinToString(",")
}

/** Snapshot native smart pointers while their owner is alive; retain only SDK values. */
internal class LyriconNativeSongParser(private val plainText: (String) -> String = { it }) {
    private val methods = ConcurrentHashMap<Triple<Class<*>, String, List<Class<*>>>, Method>()

    private data class RawLine(
        val agentId: String?,
        val line: RichLyricLine,
    )

    fun parse(pointer: Any): Song? = parseWithMeta(pointer)?.song

    fun parseWithMeta(pointer: Any): ParsedNativeSong? {
        val native = call(pointer, "get") ?: return null
        val id = (call(native, "getAdamId") as? Number)?.toLong()?.takeIf { it > 0 } ?: return null
        val declaredAgents = runCatching {
            vector(call(native, "getAgents")).mapNotNull { agent ->
                val agentId = stringOrNull(agent, "getId") ?: return@mapNotNull null
                val rawType = runCatching { (call(agent, "getType_") as? Number)?.toLong() }.getOrNull()
                val kind = rawType?.let(NativeLyricsAgentKind::fromNativeType) ?: NativeLyricsAgentKind.NONE
                NativeLyricsAgent(agentId, kind, rawType)
            }.distinctBy { it.id }
        }.getOrDefault(emptyList())
        val rawLines = vector(call(native, "getSections")).flatMap { section ->
            val sectionAgent = stringOrNull(section, "getAgent")
            vector(call(section, "getLines")).map { line ->
                val primary = text(line, "getHtmlLineText")
                val secondary = text(line, "getHtmlBackgroundVocalsLineText")
                val translation = text(line, "getHtmlTranslationLineText")
                val backgroundTranslation = text(line, "getHtmlTranslatedBackgroundVocalsLineText")
                val wordObjects = vector(call(line, "getWords"))
                val bgWordObjects = vector(call(line, "getBackgroundWords", false))
                // 仅当主文本为空（独立 x-bg 背景人声行）时才回退读取 bgWord 的 agent，防止嵌套 x-bg 抢占主行声部。
                val lineAgent = stringOrNull(line, "getAgent")
                    ?: wordObjects.firstNotNullOfOrNull { stringOrNull(it, "getAgent") }
                    ?: (if (primary.isNullOrBlank()) bgWordObjects.firstNotNullOfOrNull { stringOrNull(it, "getAgent") } else null)
                    ?: sectionAgent
                RawLine(
                    agentId = lineAgent,
                    line = RichLyricLine(
                        begin = number(line, "getBegin"), end = number(line, "getEnd"),
                        duration = number(line, "getDuration"),
                        text = primary,
                        words = preserveLyriconWordSpacing(primary, toWords(wordObjects)),
                        secondary = secondary,
                        secondaryWords = preserveLyriconWordSpacing(secondary, toWords(bgWordObjects)),
                        translation = listOfNotNull(
                            translation?.takeIf { it.isNotBlank() },
                            backgroundTranslation?.takeIf { it.isNotBlank() }?.let { "($it)" },
                        ).joinToString(" ").ifBlank { null },
                        roma = text(line, "getHtmlPronunciationLineText")?.takeIf { it.isNotBlank() },
                    ),
                )
            }
        }.sortedBy { it.line.begin }
        val declaredIds = declaredAgents.mapTo(mutableSetOf()) { it.id }
        val missingIds = rawLines.mapNotNull { it.agentId }.distinct().filter { it !in declaredIds }
        val extraAgents = missingIds.mapNotNull { missingId ->
            runCatching {
                val agent = call(native, "getAgent", missingId)?.let { call(it, "get") } ?: return@runCatching null
                val rawType = runCatching { (call(agent, "getType_") as? Number)?.toLong() }.getOrNull()
                val kind = rawType?.let(NativeLyricsAgentKind::fromNativeType) ?: NativeLyricsAgentKind.NONE
                NativeLyricsAgent(missingId, kind, rawType)
            }.getOrNull()
        }
        val agents = if (extraAgents.isEmpty()) declaredAgents else declaredAgents + extraAgents
        val lineAgents = rawLines.map { it.agentId }
        val rightAligned = computeRightAlignedIndices(
            agents = agents,
            lineAgents = lineAgents,
            lineTexts = rawLines.map { it.line.text },
        )
        val lines = rawLines.mapIndexed { index, raw ->
            raw.line.copy(isAlignedRight = index in rightAligned)
        }
        val agentSummary = formatAgentSummary(agents, lineAgents)
        return ParsedNativeSong(
            song = Song(id = id.toString(), duration = number(native, "getDuration"), lyrics = lines),
            agentSummary = agentSummary,
        )
    }

    private fun toWords(objects: List<Any>): List<LyricWord> = objects.map { word ->
        LyricWord(text = text(word, "getHtmlLineText"), begin = number(word, "getBegin"),
            end = number(word, "getEnd"), duration = number(word, "getDuration"))
    }
    private fun stringOrNull(target: Any, name: String): String? = runCatching {
        (call(target, name) as? String)?.trim()?.takeIf(String::isNotEmpty)
    }.getOrNull()
    private fun text(native: Any, name: String): String? = (call(native, name) as? String)?.let {
        if ('<' !in it && '&' !in it) it else plainText(it)
    }
    private fun number(native: Any, name: String): Long = (call(native, name) as? Number)?.toLong() ?: 0L
    private fun vector(value: Any?): List<Any> {
        if (value == null) return emptyList()
        val size = (call(value, "size") as? Number)?.toLong() ?: return emptyList()
        require(size in 0..100_000) { "Invalid native vector size: $size" }
        return (0 until size.toInt()).mapNotNull { index ->
            call(value, "get", index.toLong())?.let { call(it, "get") }
        }
    }
    private fun call(value: Any, name: String, vararg args: Any): Any? {
        val types = args.map { when (it) {
            is Int -> Integer.TYPE
            is Long -> java.lang.Long.TYPE
            is Boolean -> java.lang.Boolean.TYPE
            else -> it.javaClass
        } }
        val key = Triple(value.javaClass, name, types)
        val member = methods.getOrPut(key) {
            generateSequence(value.javaClass as Class<*>?) { it.superclass }.firstNotNullOfOrNull {
                runCatching { it.getDeclaredMethod(name, *types.toTypedArray()).apply { isAccessible = true } }.getOrNull()
            } ?: throw NoSuchMethodException("${value.javaClass.name}#$name")
        }
        return member.invoke(value, *args)
    }
}
